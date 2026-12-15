package com.agilespace.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JiraReportMathTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s.replace('\'', '"'));
    }

    @Test
    void replayPorHorasSomaRestanteELancado() throws Exception {
        // A entra antes da sprint com 10h; B entra no meio com 2h; A recebe 3h de lançamento e depois é concluída.
        JsonNode changes = json("{"
                + "'50':[{'key':'A','timeC':{'oldEstimate':0,'newEstimate':36000}}],"
                + "'60':[{'key':'A','added':true,'column':{'notDone':true,'newStatus':'1'}}],"
                + "'70':[{'key':'A','timeC':{'newEstimate':36000,'timeSpent':999}}],"
                + "'150':[{'key':'B','timeC':{'newEstimate':7200}},{'key':'B','added':true}],"
                + "'200':[{'key':'A','timeC':{'oldEstimate':36000,'newEstimate':25200,'timeSpent':10800}}],"
                + "'300':[{'key':'A','column':{'notDone':false,'done':true,'newStatus':'6'}}],"
                + "'900':[{'key':'B','added':false}]}");
        List<JiraReportMath.Point> p = JiraReportMath.replay(changes, 100, 400, true);

        assertEquals(100, p.get(0).t());
        assertEquals(36000, p.get(0).remaining());
        assertEquals(0, p.get(0).completed(), "lançamento anterior ao início não conta");
        assertEquals(43200, p.get(1).remaining());
        assertEquals(2, p.get(1).issues());
        assertEquals(32400, p.get(2).remaining());
        assertEquals(10800, p.get(2).completed());
        assertEquals(7200, p.get(3).remaining(), "item concluído não tem restante");
        assertEquals(1, p.get(3).issuesDone());
        JiraReportMath.Point last = p.get(p.size() - 1);
        assertEquals(400, last.t());
        assertEquals(2, last.issues(), "mudança depois do fim é ignorada");
        assertEquals(last.remaining() + last.completed(), last.scope());
    }

    @Test
    void itensGravadosLogoAposOInicioContamNoEscopoInicial() throws Exception {
        JsonNode changes = json("{"
                + "'90':[{'key':'A','timeC':{'newEstimate':3600}},{'key':'A','added':true}],"
                + "'130':[{'key':'B','timeC':{'newEstimate':7200}},{'key':'B','added':true}],"
                + "'500':[{'key':'C','timeC':{'newEstimate':1800}},{'key':'C','added':true}]}");
        List<JiraReportMath.Point> p = JiraReportMath.replay(changes, 100, 600, true, 160);
        assertEquals(10800, p.get(0).remaining(), "A e B (até 60 depois do início) formam o escopo inicial");
        assertEquals(2, p.get(0).issues());
        assertEquals(12600, p.get(1).remaining(), "C entrou de verdade durante a sprint");
        assertEquals(3, p.get(1).issues());
        assertEquals(500, p.get(1).t());
    }

    @Test
    void replayPorEstimativaContaConcluidoESemEstimativa() throws Exception {
        JsonNode changes = json("{"
                + "'10':[{'key':'A','statC':{'newValue':5}},{'key':'A','added':true}],"
                + "'20':[{'key':'B','statC':{}},{'key':'B','added':true,'column':{'notDone':true}}],"
                + "'30':[{'key':'A','column':{'done':true,'newStatus':'6'}}],"
                + "'40':[{'key':'A','column':{'notDone':false}}]}");
        List<JiraReportMath.Point> p = JiraReportMath.replay(changes, 5, 50, false);
        assertEquals(0, p.get(0).issues());
        JiraReportMath.Point done = JiraReportMath.at(p, 35);
        assertEquals(5, done.completed());
        assertEquals(0, done.remaining());
        assertEquals(1, done.issuesUnestimated());
        JiraReportMath.Point reopened = JiraReportMath.at(p, 45);
        assertEquals(0, reopened.completed(), "coluna sem done reabre o item");
        assertEquals(5, reopened.remaining());
    }

    @Test
    void replaySemMudancasDevolveInicioEFim() throws Exception {
        List<JiraReportMath.Point> p = JiraReportMath.replay(json("{}"), 10, 20, true);
        assertEquals(2, p.size());
        assertEquals(0, p.get(1).scope());
    }

    @Test
    void linhaIdealNaoDesceNoFimDeSemana() throws Exception {
        JsonNode rates = json("{'rates':[{'start':0,'end':40,'rate':1},{'start':40,'end':60,'rate':0},{'start':60,'end':100,'rate':1}]}");
        List<JiraReportMath.Interval> off = JiraReportMath.nonWorking(rates, 0, 100);
        assertEquals(List.of(new JiraReportMath.Interval(40, 60)), off);
        List<JiraReportMath.Guide> g = JiraReportMath.guideline(80, 0, 100, off);
        assertEquals(new JiraReportMath.Guide(0, 80), g.get(0));
        assertEquals(new JiraReportMath.Guide(40, 40), g.get(1));
        assertEquals(new JiraReportMath.Guide(60, 40), g.get(2));
        assertEquals(new JiraReportMath.Guide(100, 0), g.get(3));
    }

    @Test
    void fluxoCumulativoContaItensPorColunaNoFimDoDia() throws Exception {
        ZoneId utc = ZoneId.of("UTC");
        long day = 86_400_000L;
        JsonNode changes = json("{"
                + "'1000':[{'key':'A','columnTo':0}],"
                + "'" + (day + 5) + "':[{'key':'A','columnFrom':0,'columnTo':1},{'key':'B','columnTo':0}],"
                + "'" + (2 * day + 5) + "':[{'key':'B','columnFrom':0}]}");
        List<JiraReportMath.FlowDay> days = JiraReportMath.cumulativeFlow(changes, 2, day, 3 * day - 1, utc);
        assertEquals(2, days.size());
        assertEquals("1970-01-02", days.get(0).date());
        assertArrayEquals(new int[]{1, 1}, days.get(0).counts());
        assertArrayEquals(new int[]{0, 1}, days.get(1).counts(), "item que saiu do quadro deixa de contar");
    }

    @Test
    void controleUsaColunasDoMeioESoItensConcluidosNaJanela() throws Exception {
        long d = 86_400_000L;
        JsonNode issues = json("["
                + "{'key':'A','summary':'a','totalTime':[" + d + "," + (2 * d) + "," + d + ",500],'leaveTimes':[100,200,5000,9999]},"
                + "{'key':'B','summary':'b','totalTime':[" + d + "," + d + ",0,0],'leaveTimes':[100,-1,-1,-1]},"
                + "{'key':'C','summary':'c','totalTime':[1,1,1,1],'leaveTimes':[1,2,3,9999]}]");
        List<JiraReportMath.ControlPoint> points = JiraReportMath.controlPoints(issues, 4, 1000, 9000, 10);
        assertEquals(1, points.size(), "B não concluiu e C concluiu antes da janela");
        assertEquals("A", points.get(0).key());
        assertEquals(5000, points.get(0).doneAt());
        assertEquals(3.0, points.get(0).cycleDays());
        assertEquals(3.0, JiraReportMath.average(points));
        assertEquals(3.0, JiraReportMath.median(points));
        assertEquals(0, JiraReportMath.median(List.of()));
    }

    @Test
    void serieGrandeViraUmPontoPorDia() throws Exception {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 1; i <= 1000; i++) {
            sb.append("'").append(i * 3_600_000L).append("':[{'key':'K").append(i).append("','added':true}],");
        }
        sb.setLength(sb.length() - 1);
        sb.append("}");
        List<JiraReportMath.Point> all = JiraReportMath.replay(json(sb.toString()), 0, 1001 * 3_600_000L, false);
        List<JiraReportMath.Point> daily = JiraReportMath.downsampleDaily(all, ZoneId.of("UTC"));
        assertTrue(daily.size() < 50);
        assertEquals(1000, daily.get(daily.size() - 1).issues());
        assertEquals(0, daily.get(0).issues());
    }
}
