package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class SquadJiraReportsServiceTest {

    private SquadService squadService;
    private UserJiraConfigRepository configs;
    private JiraService jira;
    private SquadJiraReportsService service;

    @BeforeEach
    void setup() {
        squadService = mock(SquadService.class);
        configs = mock(UserJiraConfigRepository.class);
        jira = mock(JiraService.class);
        service = new SquadJiraReportsService(squadService, configs, jira);
        when(squadService.getSquad("s1")).thenReturn(Optional.of(
                Squad.builder().id("s1").rapidViewId("11360").jiraDomain("jira.squad.com").syncOwnerUserId("owner").build()));
        when(configs.findById("u1")).thenReturn(Optional.of(
                UserJiraConfig.builder().userId("u1").token(" tok ").domain("jira.empresa.com.br").build()));
    }

    private void jiraAnswers(String pathPart, String body) {
        when(jira.exchangeGet(argThat(u -> u != null && u.toString().contains(pathPart)), any()))
                .thenReturn(ResponseEntity.ok(body.replace('\'', '"')));
    }

    @Test
    void velocidadeVemDaMaisAntigaParaAMaisNovaComUnidadeDoQuadro() {
        jiraAnswers("rapid/charts/velocity.json", "{'sprints':[{'id':2,'name':'S2','state':'CLOSED'},{'id':1,'name':'S1','state':'CLOSED'}],"
                + "'velocityStatEntries':{'1':{'estimated':{'value':100},'completed':{'value':50}},'2':{'estimated':{'value':10},'completed':{'value':30}}}}");
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'Estimativa de Tempo Original','renderer':'duration'}}");

        Map<String, Object> out = service.velocity("s1", "u1", false);

        assertEquals("seconds", out.get("unit"));
        List<?> sprints = (List<?>) out.get("sprints");
        assertEquals("S1", ((Map<?, ?>) sprints.get(0)).get("name"));
        assertEquals(30.0, ((Map<?, ?>) sprints.get(1)).get("completed"));
        assertEquals(40.0, out.get("averageCompleted"));

        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<HttpEntity<Void>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(jira, times(2)).exchangeGet(uri.capture(), entity.capture());
        assertTrue(uri.getAllValues().get(0).toString().startsWith(
                "https://jira.empresa.com.br/rest/greenhopper/1.0/rapid/charts/velocity.json?rapidViewId=11360"),
                "usa o domínio da conta de quem tem o token, não o da squad");
        assertEquals("Bearer tok", entity.getValue().getHeaders().getFirst("Authorization"));
    }

    private static String report(long id, String name, String completed, String notCompleted, String punted, String added) {
        return "{'sprint':{'id':" + id + ",'name':'" + name + "','state':'CLOSED'},'contents':{"
                + "'completedIssues':[" + completed + "],'completedIssuesEstimateSum':{'value':" + sum(completed) + "},"
                + "'issuesNotCompletedInCurrentSprint':[" + notCompleted + "],'issuesNotCompletedEstimateSum':{'value':" + sum(notCompleted) + "},"
                + "'puntedIssues':[" + punted + "],'puntedIssuesEstimateSum':{'value':" + sum(punted) + "},"
                + "'issuesCompletedInAnotherSprint':[],'issuesCompletedInAnotherSprintEstimateSum':{'value':0},"
                + "'issueKeysAddedDuringSprint':{" + added + "},'entityData':{'types':{},'statuses':{}}}}";
    }

    private static String issue(String key, int est) {
        return "{'key':'" + key + "','summary':'x','estimateStatistic':{'statFieldId':'timeoriginalestimate','statFieldValue':{'value':" + est + "}}}";
    }

    private static int sum(String issuesJson) {
        int t = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("'value':(\\d+)\\}\\}\\}").matcher(issuesJson);
        while (m.find()) t += Integer.parseInt(m.group(1));
        return t;
    }

    @Test
    void velocidadeVaziaNoJiraSaiDosRelatoriosDeSprintEncerradas() {
        jiraAnswers("rapid/charts/velocity.json", "{'sprints':[],'velocityStatEntries':{}}");
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'Estimativa de Tempo Original','renderer':'duration'}}");
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':9,'name':'Ativa','state':'ACTIVE'},"
                + "{'id':5,'name':'S5','state':'CLOSED'},{'id':7,'name':'S7','state':'CLOSED'},{'id':6,'name':'S6','state':'CLOSED'}]}");
        // S7 (a mais nova): comprometeu 100 + 50 (50 ficou) + 20 (saiu) = 170 sem o que entrou (30); concluiu 100 + 30 = 130.
        jiraAnswers("sprintId=7", report(7, "S7", issue("A-1", 100) + "," + issue("N-1", 30), issue("A-2", 50), issue("A-3", 20), "'N-1':true"));
        jiraAnswers("sprintId=6", report(6, "S6", issue("B-1", 40), "", "", ""));
        jiraAnswers("sprintId=5", report(5, "S5", issue("C-1", 10), issue("C-2", 10), "", ""));

        Map<String, Object> out = service.velocity("s1", "u1", false);

        assertEquals("relatorios-de-sprint", out.get("source"));
        assertEquals("seconds", out.get("unit"));
        List<?> sprints = (List<?>) out.get("sprints");
        assertEquals(3, sprints.size());
        assertEquals("S5", ((Map<?, ?>) sprints.get(0)).get("name"), "da mais antiga para a mais nova");
        Map<?, ?> s7 = (Map<?, ?>) sprints.get(2);
        assertEquals(170.0, s7.get("estimated"));
        assertEquals(130.0, s7.get("completed"));
        assertEquals((10.0 + 40.0 + 130.0) / 3, (Double) out.get("averageCompleted"), 0.001);
        assertNull(out.get("reason"));
    }

    @Test
    void semNenhumaSprintEncerradaDizOMotivoCerto() {
        jiraAnswers("rapid/charts/velocity.json", "{'sprints':[],'velocityStatEntries':{}}");
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'x'}}");
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':9,'name':'Ativa','state':'ACTIVE'}]}");

        Map<String, Object> out = service.velocity("s1", "u1", false);

        assertEquals("sem-encerradas", out.get("reason"));
        assertTrue(((List<?>) out.get("sprints")).isEmpty());
    }

    @Test
    void jiraSemVelocidadeEComRelatoriosQuebradosDizQueOJiraNaoDevolveu() {
        jiraAnswers("rapid/charts/velocity.json", "{'sprints':[],'velocityStatEntries':{}}");
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'x'}}");
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':5,'name':'S5','state':'CLOSED'}]}");
        when(jira.exchangeGet(argThat(u -> u != null && u.toString().contains("sprintreport")), any()))
                .thenThrow(new RuntimeException("jira fora"));

        Map<String, Object> out = service.velocity("s1", "u1", false);

        assertEquals("jira-sem-velocidade", out.get("reason"));
        assertTrue(((List<?>) out.get("sprints")).isEmpty());
    }

    @Test
    void velocidadeDoJiraContinuaSendoAFonteQuandoTemSprints() {
        jiraAnswers("rapid/charts/velocity.json", "{'sprints':[{'id':1,'name':'S1','state':'CLOSED'}],"
                + "'velocityStatEntries':{'1':{'estimated':{'value':10},'completed':{'value':8}}}}");
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'x'}}");

        Map<String, Object> out = service.velocity("s1", "u1", false);

        assertEquals("jira", out.get("source"));
        verify(jira, never()).exchangeGet(argThat(u -> u != null && u.toString().contains("sprintquery")), any());
    }

    @Test
    void resultadoFicaGuardadoERefreshBuscaDeNovo() {
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':1,'name':'S1','state':'CLOSED'},{'id':2,'name':'S2','state':'ACTIVE'}]}");
        Map<String, Object> first = service.sprints("s1", "u1", false);
        service.sprints("s1", "u1", false);
        verify(jira, times(1)).exchangeGet(any(), any());
        assertEquals("S2", ((Map<?, ?>) ((List<?>) first.get("sprints")).get(0)).get("name"), "a sprint mais nova vem primeiro");
        service.sprints("s1", "u1", true);
        verify(jira, times(2)).exchangeGet(any(), any());
    }

    @Test
    void semTokenProprioUsaODeQuemSincronizaASquad() {
        when(configs.findById("u2")).thenReturn(Optional.empty());
        when(configs.findById("owner")).thenReturn(Optional.of(
                UserJiraConfig.builder().userId("owner").token("tok-owner").domain("").build()));
        SquadJiraReportsService.Board b = service.board("s1", "u2");
        assertEquals("tok-owner", b.token());
        assertEquals("jira.squad.com", b.domain());
    }

    @Test
    void semTokenNenhumAvisaParaConfigurar() {
        when(configs.findById(any())).thenReturn(Optional.empty());
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.velocity("s1", "u9", false));
        assertEquals(HttpStatus.FAILED_DEPENDENCY, e.getStatusCode());
        verifyNoInteractions(jira);
    }

    @Test
    void squadSemQuadroNaoChamaOJira() {
        when(squadService.getSquad("s2")).thenReturn(Optional.of(Squad.builder().id("s2").rapidViewId(" ").build()));
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.sprints("s2", "u1", false));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        verifyNoInteractions(jira);
    }

    @Test
    void tokenRecusadoPeloJiraVira424ENao401() {
        when(jira.exchangeGet(any(), any())).thenThrow(HttpClientErrorException.create(
                HttpStatus.UNAUTHORIZED, "Unauthorized", new org.springframework.http.HttpHeaders(), new byte[0], null));
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.sprints("s1", "u1", false));
        assertEquals(HttpStatus.FAILED_DEPENDENCY, e.getStatusCode());
        assertEquals(JiraService.MSG_TOKEN_RECUSADO, e.getReason());
    }

    @Test
    void progressoDaSprintTrazPontosLinhaIdealEDiasSemExpediente() {
        // Em milissegundos reais: início 10.000.000, fim previsto 50.000.000, agora 30.000.000.
        jiraAnswers("scopechangeburndownchart", "{'startTime':10000000,'activatedTime':10060000,'endTime':50000000,'now':30000000,"
                + "'statisticField':{'fieldId':'timeestimate','name':'Estimativa de Tempo Restante','renderer':'duration'},"
                + "'workRateData':{'timezone':'Etc/GMT+3','rates':[{'start':10000000,'end':20000000,'rate':1},{'start':20000000,'end':30000000,'rate':0},{'start':30000000,'end':50000000,'rate':1}]},"
                + "'changes':{'5000000':[{'key':'A','timeC':{'newEstimate':3000}}],'10030000':[{'key':'A','added':true}],"
                + "'25000000':[{'key':'A','timeC':{'newEstimate':1000,'timeSpent':2000}}]}}");
        Map<String, Object> out = service.sprintProgress("s1", "u1", 7, false);
        assertEquals("seconds", out.get("unit"));
        assertEquals(true, out.get("timeTracking"));
        assertNull(out.get("completeTime"));
        List<?> points = (List<?>) out.get("points");
        JiraReportMath.Point first = (JiraReportMath.Point) points.get(0);
        assertEquals(3000, first.remaining(), "item gravado 30s após o início já está no escopo inicial");
        JiraReportMath.Point last = (JiraReportMath.Point) points.get(points.size() - 1);
        assertEquals(30000000, last.t(), "sprint aberta vai até agora");
        assertEquals(1000, last.remaining());
        assertEquals(2000, last.completed());
        List<?> guide = (List<?>) out.get("guideline");
        assertEquals(new JiraReportMath.Guide(10000000, 3000), guide.get(0));
        assertEquals(new JiraReportMath.Guide(50000000, 0), guide.get(guide.size() - 1));
        assertEquals(List.of(new JiraReportMath.Interval(20000000, 30000000)), out.get("nonWorking"));
    }

    @Test
    void relatorioDeSprintAgrupaItensEMarcaOsQueEntraramDepois() {
        jiraAnswers("rapid/charts/sprintreport", "{'sprint':{'id':7,'name':'S7','state':'CLOSED','goal':'meta'},'contents':{"
                + "'completedIssues':[{'key':'A-1','summary':'um','typeId':'1','statusId':'6','assigneeName':'Ana',"
                + "'estimateStatistic':{'statFieldId':'timeoriginalestimate','statFieldValue':{'value':3600}}}],"
                + "'issuesNotCompletedInCurrentSprint':[{'key':'A-2','summary':'dois','typeId':'1','statusId':'3',"
                + "'estimateStatistic':{'statFieldId':'timeoriginalestimate','statFieldValue':{}}}],"
                + "'puntedIssues':[],'issuesCompletedInAnotherSprint':[],"
                + "'completedIssuesEstimateSum':{'value':3600},'issuesNotCompletedEstimateSum':{'text':'null'},"
                + "'issueKeysAddedDuringSprint':{'A-2':true},"
                + "'entityData':{'types':{'1':{'typeName':'História'}},'statuses':{'6':{'statusName':'Fechado'},'3':{'statusName':'Em Andamento'}}}}}");
        Map<String, Object> out = service.sprintReport("s1", "u1", 7, false);
        assertEquals("seconds", out.get("unit"));
        assertEquals(1, out.get("addedDuringSprint"));
        Map<?, ?> groups = (Map<?, ?>) out.get("groups");
        assertEquals(3600.0, ((Map<?, ?>) groups.get("completed")).get("estimate"));
        assertEquals(1, ((Map<?, ?>) groups.get("notCompleted")).get("count"));
        List<?> issues = (List<?>) out.get("issues");
        Map<?, ?> second = (Map<?, ?>) issues.get(1);
        assertEquals("Em Andamento", second.get("status"));
        assertEquals(true, second.get("addedDuringSprint"));
        assertNull(second.get("estimate"));
        assertEquals("História", ((Map<?, ?>) issues.get(0)).get("type"));
    }

    @Test
    void fluxoCumulativoPedeColunasERaiasDoQuadro() {
        jiraAnswers("xboard/config.json", "{'currentViewConfig':{'columns':[{'id':10},{'id':11}],'swimlanes':[{'id':5}]}}");
        jiraAnswers("cumulativeflowdiagram", "{'columns':[{'name':'A Fazer'},{'name':'Feito '}],'firstChangeTime':0,'now':172800000,"
                + "'columnChanges':{'1000':[{'key':'A','columnTo':0}]}}");
        Map<String, Object> out = service.cumulativeFlow("s1", "u1", 5, false);
        assertEquals(List.of("A Fazer", "Feito"), out.get("columns"));
        assertEquals(7, out.get("windowDays"), "janela mínima de 7 dias");
        verify(jira).exchangeGet(argThat(u -> u.toString().contains("swimlaneId=5&columnId=10&columnId=11")), any());
    }

    @Test
    void epicoTrazTotaisEBarrasPorSprint() {
        jiraAnswers("epicprogresschart", "{'now':1000,'epicSummary':'Meu épico','statisticField':{'renderer':'duration','name':'Estimativa'},"
                + "'changes':{'100':[{'key':'A','statC':{'newValue':10}},{'key':'A','added':true}],"
                + "'200':[{'key':'B','statC':{}},{'key':'B','added':true}],'600':[{'key':'A','column':{'done':true}}]}}");
        jiraAnswers("epicburndownchart", "{'now':1000,'sprints':[{'id':1,'name':'S1','state':'CLOSED','startTime':50,'endTime':400},"
                + "{'id':2,'name':'S2','state':'ACTIVE','startTime':500,'endTime':5000},{'id':3,'name':'antiga','state':'CLOSED','startTime':1,'endTime':40}],"
                + "'changes':{'100':[{'key':'A','statC':{'newValue':10}},{'key':'A','added':true}],"
                + "'200':[{'key':'B','statC':{}},{'key':'B','added':true}],'600':[{'key':'A','column':{'done':true}}]}}");
        Map<String, Object> out = service.epicReport("s1", "u1", "ddwmissi-6128", false);
        assertEquals("DDWMISSI-6128", out.get("key"));
        assertEquals("Meu épico", out.get("name"));
        Map<?, ?> totals = (Map<?, ?>) out.get("totals");
        assertEquals(2, totals.get("issues"));
        assertEquals(1, totals.get("issuesDone"));
        assertEquals(1, totals.get("issuesUnestimated"));
        assertEquals(10.0, totals.get("completed"));
        List<?> bars = (List<?>) out.get("sprints");
        assertEquals(2, bars.size(), "sprint anterior ao épico fica de fora");
        assertEquals(10.0, ((Map<?, ?>) bars.get(0)).get("scopeChange"));
        assertEquals(10.0, ((Map<?, ?>) bars.get(1)).get("completed"));
        assertEquals(10.0, ((Map<?, ?>) bars.get(1)).get("remainingStart"));
    }

    @Test
    void chaveDeEpicoInvalidaERecusadaAntesDeChamarOJira() {
        assertThrows(ResponseStatusException.class, () -> service.epicReport("s1", "u1", "A-1&x=1", false));
        verifyNoInteractions(jira);
    }

    @Test
    void comparacaoDeSprintsSomaComprometidoEntradasSaidasEConcluidos() {
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'x','renderer':'duration'}}");
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':9,'name':'Ativa','state':'ACTIVE'},{'id':6,'name':'S6','state':'CLOSED'},{'id':7,'name':'S7','state':'CLOSED'}]}");
        jiraAnswers("sprintId=7", report(7, "S7", issue("A-1", 100) + "," + issue("N-1", 30), issue("A-2", 50), issue("A-3", 20), "'N-1':true"));
        jiraAnswers("sprintId=6", report(6, "S6", issue("B-1", 40), "", "", ""));

        Map<String, Object> out = service.sprintComparison("s1", "u1", false);

        assertEquals("seconds", out.get("unit"));
        List<?> sprints = (List<?>) out.get("sprints");
        assertEquals(2, sprints.size());
        assertEquals("S6", ((Map<?, ?>) sprints.get(0)).get("name"), "da mais antiga para a mais nova");
        Map<?, ?> s7 = (Map<?, ?>) sprints.get(1);
        assertEquals(170.0, s7.get("committed"));   // 100 + 50 + 20, sem o que entrou
        assertEquals(30.0, s7.get("added"));
        assertEquals(130.0, s7.get("completed"));   // 100 + 30
        assertEquals(50.0, s7.get("carried"));
        assertEquals(20.0, s7.get("removed"));
        assertEquals(76.5, s7.get("completionPct"));
        assertEquals(2, s7.get("itemsDone"));
        assertEquals(1, s7.get("itemsAdded"));
        assertEquals(3, s7.get("itemsCommitted"));
    }

    @Test
    void comparacaoSemSprintEncerradaVoltaListaVaziaENaoZero() {
        jiraAnswers("rapidviewconfig/estimation.json", "{'currentEstimationStatistic':{'name':'x'}}");
        jiraAnswers("sprintquery/11360", "{'sprints':[{'id':9,'name':'Ativa','state':'ACTIVE'}]}");

        Map<String, Object> out = service.sprintComparison("s1", "u1", false);

        assertTrue(((List<?>) out.get("sprints")).isEmpty());
    }

    @Test
    void comparacaoContaBugsConcluidosEItensSemEstimativa() {
        Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("sprint", Map.of("name", "S1"));
        report.put("unit", "number");
        report.put("groups", Map.of("completed", Map.of("count", 2, "estimate", 5.0), "notCompleted", Map.of("count", 0, "estimate", 0.0)));
        report.put("issues", List.of(
                Map.of("key", "A", "type", "Bug", "group", "completed", "estimate", 3.0, "addedDuringSprint", false),
                new java.util.HashMap<String, Object>(Map.of("key", "B", "type", "Story", "group", "completed", "addedDuringSprint", false))));
        Map<String, Object> item = SquadJiraReportsService.comparisonItem(1, report);
        assertEquals(1, item.get("bugsDone"));
        assertEquals(1, item.get("itemsUnestimated"));
        assertEquals(3.0, item.get("committed"));
    }

    @Test
    void sprintSemRelatorioNaoFazPercorrerTodasAsEncerradas() {
        List<Long> cem = java.util.stream.LongStream.rangeClosed(1, 100).boxed().toList();
        assertEquals(12, SquadJiraReportsService.tentar(cem, 6).size());
        assertEquals(1L, SquadJiraReportsService.tentar(cem, 6).get(0));
        assertEquals(List.of(3L), SquadJiraReportsService.tentar(List.of(3L), 6));
    }
}
