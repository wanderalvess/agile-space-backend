package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.service.SquadCalendarService.Calendar;
import com.agilespace.backend.service.SquadCockpitService.Cockpit;
import com.agilespace.backend.service.SquadCockpitService.Criterio;
import com.agilespace.backend.service.SquadCockpitStore.CloseItem;
import com.agilespace.backend.service.SquadCockpitStore.Transition;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Conta do cockpit da sprint: horas, limites do semáforo, "sem dado" no lugar de zero e o que só a liderança vê. */
class SquadCockpitServiceTest {

    // Sprint de 10 dias úteis: 07/12 a 18/12/2026. "Hoje" = 11/12 (dia útil 5 de 10).
    private static final LocalDate START = LocalDate.of(2026, 12, 7);
    private static final LocalDate END = LocalDate.of(2026, 12, 18);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    private static long h(int hours) {
        return hours * 3600L;
    }

    private static SquadIssueSnapshot issue(String key, String cat, int estH, String assignee) {
        return SquadIssueSnapshot.builder().jiraKey(key).title("Título " + key).status(cat.equals("done") ? "Done" : "In Progress")
                .statusCategory(cat).estimateSec(h(estH)).remainingSec(cat.equals("done") ? 0L : h(estH))
                .assigneeId(assignee).assigneeName(assignee == null ? null : assignee.toUpperCase()).build();
    }

    private static Instant at(String iso) {
        return Instant.parse(iso);
    }

    private Cockpit run(List<SquadIssueSnapshot> issues, List<Transition> tr, boolean hist, List<SquadDailySnapshot> daily,
                        List<SquadMember> roster, List<SquadWorklogDay> logs, List<CloseItem> close, boolean lead) {
        Map<String, SquadIssueSnapshot> by = new HashMap<>();
        issues.forEach(i -> by.put(i.getJiraKey(), i));
        return SquadCockpitService.compute(new SquadCockpitService.Inputs("SQ1", "42", "Sprint 42", TODAY, START, END,
                Calendar.empty(), issues, tr, hist, daily, roster, 6.0, logs, close, by, issues, lead));
    }

    private Criterio crit(Cockpit c, String id) {
        return c.criterios().stream().filter(x -> id.equals(x.id())).findFirst().orElseThrow();
    }

    @Test
    void previsaoSobraNoRitmoDeHojeELimites() {
        // 100 h de escopo, 20 h entregues em 5 dias: ritmo 4 h/dia, +5 dias = 40 h entregues, sobram 60 h (60%).
        Cockpit c = run(List.of(issue("A", "done", 20, "ana"), issue("B", "indeterminate", 80, "ana")),
                List.of(), false, List.of(), List.of(), List.of(), List.of(), false);
        Criterio p = crit(c, "previsao");
        assertEquals(60.0, p.valor());
        assertEquals(SquadCockpitService.CRITICO, p.estado());
        assertEquals(5, c.diaUtilAtual());
        assertEquals(10, c.diasUteisTotal());
    }

    @Test
    void previsaoNosPrimeirosDiasNuncaPassaDeAtencao() {
        Map<String, SquadIssueSnapshot> by = new HashMap<>();
        List<SquadIssueSnapshot> issues = List.of(issue("A", "indeterminate", 100, "ana"));
        Cockpit c = SquadCockpitService.compute(new SquadCockpitService.Inputs("SQ1", "42", "S", LocalDate.of(2026, 12, 8), START, END,
                Calendar.empty(), issues, List.of(), false, List.of(), List.of(), 6.0, List.of(), List.of(), by, issues, false));
        // 2 de 10 dias úteis (20%): sem nada entregue seria crítico, mas a fase é cedo.
        assertEquals(SquadCockpitService.ATENCAO, crit(c, "previsao").estado());
    }

    @Test
    void semEstimativaOuSemDatasVoltaSemDadoENuncaZero() {
        Cockpit c = run(List.of(issue("A", "new", 0, "ana")), List.of(), false, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.SEM_DADO, crit(c, "previsao").estado());
        assertNull(crit(c, "previsao").valor());
    }

    @Test
    void impedimentoPelaFlagEPeloBloqueadorComIdadeEmDiasUteis() {
        SquadIssueSnapshot flagged = issue("A", "indeterminate", 34, "rafa");
        flagged.setFlagged(true);
        SquadIssueSnapshot blocked = issue("B", "new", 12, "carla");
        blocked.setFlagged(false);
        blocked.setBlockedBy("FISC-88");
        SquadIssueSnapshot done = issue("C", "done", 5, "ana");
        done.setFlagged(true); // flag esquecida em item concluído: não conta
        // Flag ligada na terça 08/12 às 10h (local); hoje 11/12: 3 dias úteis.
        List<Transition> tr = List.of(new Transition("A", "FLAGGED", null, "x", null, "Impediment", at("2026-12-08T13:00:00Z")));
        Cockpit c = run(List.of(flagged, blocked, done), tr, true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(2, c.impedimentos().size());
        assertEquals("A", c.impedimentos().get(0).chave());
        assertEquals(3, c.impedimentos().get(0).diasUteis());
        assertEquals(SquadCockpitService.ATENCAO, crit(c, "impedimentos").estado());
    }

    @Test
    void semAFlagNoJiraImpedimentoFicaSemDadoEmVezDeVerde() {
        SquadIssueSnapshot s = issue("A", "indeterminate", 10, "ana"); // flagged == null: o sync ainda não trouxe o campo
        Cockpit c = run(List.of(s), List.of(), true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.SEM_DADO, crit(c, "impedimentos").estado());
    }

    @Test
    void mudancaDeEscopoSoDepoisDoInicioEComHistorico() {
        SquadIssueSnapshot added = issue("N", "indeterminate", 18, "ana");
        SquadIssueSnapshot base = issue("B", "indeterminate", 82, "ana");
        List<Transition> tr = List.of(
                new Transition("N", "SPRINT", "", "42", "", "Sprint 42", at("2026-12-09T13:00:00Z")),
                new Transition("OLD", "SPRINT", "42", "", "Sprint 42", "", at("2026-12-10T13:00:00Z")),
                new Transition("X", "SPRINT", "", "42", "", "Sprint 42", at("2026-12-01T13:00:00Z"))); // antes do início: planejado
        Cockpit c = run(List.of(added, base), tr, true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(2, c.mudancas().size());
        assertEquals("entrou", c.mudancas().get(0).movimento());
        assertEquals(18.0, c.mudancas().get(0).horas());
        // escopo atual 100, entraram 18, saiu 0 (OLD não está nos snapshots: 0 h): comprometido 82; 18/82 = 22% -> crítico.
        assertEquals(SquadCockpitService.CRITICO, crit(c, "escopo").estado());
    }

    @Test
    void escopoSemHistoricoAindaNaoComecouVoltaSemDado() {
        Cockpit c = run(List.of(issue("A", "indeterminate", 10, "ana")), List.of(), false, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.SEM_DADO, crit(c, "escopo").estado());
        assertTrue(crit(c, "escopo").detalhe().contains("primeiro sync completo"));
    }

    private SquadMember member(String id, String name, String role) {
        return SquadMember.builder().jiraAccountId(id).displayName(name).role(role).capacityHoursPerDay(6.0).build();
    }

    private SquadWorklogDay log(String id, String day, int hours) {
        SquadWorklogDay w = new SquadWorklogDay();
        w.setSquadId("SQ1");
        w.setAuthorId(id);
        w.setWorkDay(LocalDate.parse(day));
        w.setIssueKey("A");
        w.setSeconds(h(hours));
        return w;
    }

    @Test
    void horasESoPessoasSoParaLiderancaEForaDeQuemNaoLanca() {
        List<SquadMember> roster = List.of(member("ana", "Ana", "Developer"), member("rafa", "Rafa", "Developer"));
        // 5 dias úteis até hoje × 6 h × 2 pessoas = 60 h esperadas. Ana lançou 30 h, Rafa 12 h: 42 h = 70%.
        java.util.ArrayList<SquadWorklogDay> logs = new java.util.ArrayList<>();
        for (String d : List.of("2026-12-07", "2026-12-08", "2026-12-09", "2026-12-10", "2026-12-11")) logs.add(log("ana", d, 6));
        logs.add(log("rafa", "2026-12-07", 6));
        logs.add(log("rafa", "2026-12-08", 6));
        logs.add(log("fora", "2026-12-07", 8)); // quem não é do time não entra
        List<SquadIssueSnapshot> issues = List.of(issue("A", "done", 10, "ana"), issue("B", "indeterminate", 40, "rafa"));

        Cockpit lead = run(issues, List.of(), true, List.of(), roster, logs, List.of(), true);
        assertEquals(70.0, crit(lead, "horas").valor());
        assertEquals(SquadCockpitService.ATENCAO, crit(lead, "horas").estado());
        assertEquals(2, lead.pessoas().size());
        var ana = lead.pessoas().stream().filter(p -> "ana".equals(p.contaId())).findFirst().orElseThrow();
        assertEquals(1, ana.itensConcluidos());
        assertEquals(10.0, ana.horasEstimadas());
        var rafa = lead.pessoas().stream().filter(p -> "rafa".equals(p.contaId())).findFirst().orElseThrow();
        assertEquals(1, rafa.emAndamento());
        assertEquals(40.0, rafa.horasRestantes());
        assertEquals(0, rafa.itensAFazer());

        Cockpit member = run(issues, List.of(), true, List.of(), roster, logs, List.of(), false);
        assertTrue(member.criterios().stream().noneMatch(x -> "horas".equals(x.id())));
        assertTrue(member.pessoas().isEmpty());
    }

    @Test
    void metricasPorPapelSomamHorasItensECargaESoParaLideranca() {
        List<SquadMember> roster = List.of(member("ana", "Ana", "Developer"), member("rafa", "Rafa", "Developer"), member("caio", "Caio", "QA"));
        java.util.ArrayList<SquadWorklogDay> logs = new java.util.ArrayList<>();
        for (String d : List.of("2026-12-07", "2026-12-08", "2026-12-09", "2026-12-10", "2026-12-11")) logs.add(log("ana", d, 6));
        logs.add(log("caio", "2026-12-07", 6));
        List<SquadIssueSnapshot> issues = List.of(issue("A", "done", 10, "ana"), issue("B", "indeterminate", 40, "rafa"), issue("C", "new", 8, "caio"));

        Cockpit lead = run(issues, List.of(), true, List.of(), roster, logs, List.of(), true);
        String dev = RoleNames.canonical("Developer");
        String qa = RoleNames.canonical("QA");
        assertEquals(2, lead.papeis().size());
        SquadCockpitService.PapelResumo d = lead.papeis().stream().filter(p -> dev.equals(p.papel())).findFirst().orElseThrow();
        assertEquals(2, d.pessoas());
        assertEquals(30.0, d.horasLancadas());
        assertEquals(60.0, d.horasEsperadas());
        assertEquals(50.0, d.aderenciaPct());
        assertEquals(1, d.itensConcluidos());
        assertEquals(1, d.itensEmAndamento());
        assertEquals(50.0, d.horasEstimadas());
        assertEquals(40.0, d.horasRestantes());
        SquadCockpitService.PapelResumo q = lead.papeis().stream().filter(p -> qa.equals(p.papel())).findFirst().orElseThrow();
        assertEquals(1, q.pessoas());
        assertEquals(1, q.itensAFazer());
        assertEquals(0, q.itensConcluidos());
        assertEquals(8.0, q.horasRestantes());

        assertTrue(run(issues, List.of(), true, List.of(), roster, logs, List.of(), false).papeis().isEmpty());
    }

    @Test
    void cargaPorPessoaMarcaSobrecarga() {
        List<SquadMember> roster = List.of(member("rafa", "Rafa", "Developer"));
        // 5 dias úteis restantes × 6 h = 30 h de capacidade; 60 h restantes = 200% -> sobrecarga.
        Cockpit c = run(List.of(issue("B", "indeterminate", 60, "rafa")), List.of(), true, List.of(), roster, List.of(), List.of(), true);
        assertEquals("sobrecarga", c.pessoas().get(0).sinal());
        assertTrue(c.saude().acoes().stream().anyMatch(a -> a.texto().contains("Rafa")));
    }

    @Test
    void itensAcimaDoNormalUsamOP85DosConcluidos() {
        // 5 itens concluídos com ciclo de 2 a 6 dias úteis; p85 = 6. Um item em andamento há 8 dias úteis passa do limite.
        java.util.ArrayList<SquadIssueSnapshot> all = new java.util.ArrayList<>();
        java.util.ArrayList<Transition> tr = new java.util.ArrayList<>();
        String[] ends = {"2026-11-12", "2026-11-13", "2026-11-16", "2026-11-17", "2026-11-18"};
        String[] starts = {"2026-11-10", "2026-11-09", "2026-11-09", "2026-11-09", "2026-11-09"};
        for (int i = 0; i < 5; i++) {
            SquadIssueSnapshot d = issue("D" + i, "done", 5, "ana");
            d.setResolutionDate(ends[i] + "T12:00:00.000-0300");
            all.add(d);
            tr.add(new Transition("D" + i, "STATUS", null, null, "To Do", "In Progress", at(starts[i] + "T12:00:00Z")));
        }
        SquadIssueSnapshot slow = issue("S", "indeterminate", 8, "rafa");
        all.add(slow);
        tr.add(new Transition("S", "STATUS", null, null, "To Do", "In Progress", at("2026-11-27T12:00:00Z")));
        Map<String, SquadIssueSnapshot> by = new HashMap<>();
        all.forEach(i -> by.put(i.getJiraKey(), i));
        Cockpit c = SquadCockpitService.compute(new SquadCockpitService.Inputs("SQ1", "42", "S", TODAY, START, END, Calendar.empty(),
                List.of(slow), tr, true, List.of(), List.of(), 6.0, List.of(), List.of(), by, all, false));
        Criterio p = crit(c, "parados");
        assertEquals(1.0, p.valor());
        assertEquals(SquadCockpitService.ATENCAO, p.estado());
    }

    @Test
    void poucosConcluidosNaoInventamLimiteDaSquad() {
        Cockpit c = run(List.of(issue("A", "indeterminate", 10, "ana")), List.of(), true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.SEM_DADO, crit(c, "parados").estado());
    }

    @Test
    void saudeCriticaQuandoPrevisaoCriticaEAcoesPriorizadas() {
        SquadIssueSnapshot flagged = issue("A", "indeterminate", 50, "rafa");
        flagged.setFlagged(true);
        Cockpit c = run(List.of(flagged, issue("B", "indeterminate", 50, "ana")), List.of(), true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.CRITICO, c.saude().estado());
        assertEquals("Agile Master", c.saude().acoes().get(0).quem());       // impedimento primeiro
        assertEquals("Product Owner", c.saude().acoes().get(1).quem());      // depois negociar escopo
        assertTrue(c.saude().acoes().size() <= SquadCockpitService.MAX_ACOES);
        assertEquals("impedimento:A", c.saude().acoes().get(0).id());
        assertEquals("previsao", c.saude().acoes().get(1).id());
    }

    @Test
    void cadaImpedimentoViraAcaoEOExcessoViraContagem() {
        java.util.ArrayList<SquadIssueSnapshot> issues = new java.util.ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            SquadIssueSnapshot s = issue("I" + i, "indeterminate", 10, "ana");
            s.setFlagged(true);
            issues.add(s);
        }
        Cockpit c = run(issues, List.of(), true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.MAX_ACOES, c.saude().acoes().size());
        assertTrue(c.saude().acoesOcultas() >= 2, "7 impedimentos + previsão: sobram pelo menos 2");
        assertTrue(c.saude().acoes().stream().allMatch(a -> a.id().startsWith("impedimento:")));
    }

    @Test
    void liderancaGanhaAcoesDeSemDonoSemEstimativaEEscopo() {
        SquadIssueSnapshot semDono = issue("SD", "indeterminate", 10, null);
        SquadIssueSnapshot semEst = issue("SE", "new", 0, "ana");
        SquadIssueSnapshot added = issue("N", "indeterminate", 18, "ana");
        SquadIssueSnapshot base = issue("B", "done", 82, "ana");
        List<Transition> tr = List.of(new Transition("N", "SPRINT", "", "42", "", "Sprint 42", at("2026-12-09T13:00:00Z")));
        List<SquadIssueSnapshot> issues = List.of(semDono, semEst, added, base);

        Cockpit lead = run(issues, tr, true, List.of(), List.of(), List.of(), List.of(), true);
        List<String> ids = lead.saude().acoes().stream().map(SquadCockpitService.Acao::id).toList();
        assertTrue(ids.contains("escopo"), ids.toString());
        assertTrue(ids.contains("sem-responsavel"), ids.toString());
        assertTrue(ids.contains("sem-estimativa"), ids.toString());
        var dono = lead.saude().acoes().stream().filter(a -> "sem-responsavel".equals(a.id())).findFirst().orElseThrow();
        assertEquals("Definir quem cuida do SD", dono.texto());
        assertTrue(dono.link().contains("tipo=SEM_RESPONSAVEL"));

        Cockpit membro = run(issues, tr, true, List.of(), List.of(), List.of(), List.of(), false);
        List<String> idsMembro = membro.saude().acoes().stream().map(SquadCockpitService.Acao::id).toList();
        assertTrue(idsMembro.contains("escopo"));
        assertFalse(idsMembro.contains("sem-responsavel"), "a lista de discrepâncias é da liderança");
    }

    @Test
    void diasUteisNoSingularENoPlural() {
        assertEquals("1 dia útil", SquadCockpitService.diasUteis(1));
        assertEquals("7 dias úteis", SquadCockpitService.diasUteis(7));
        assertEquals("A, B, C e mais 2", SquadCockpitService.chaves(List.of("A", "B", "C", "D", "E")));
    }

    @Test
    void semNenhumDadoOVereditoNaoFingeVerde() {
        Cockpit c = SquadCockpitService.compute(new SquadCockpitService.Inputs("SQ1", null, null, TODAY, null, null, Calendar.empty(),
                List.of(), List.of(), false, List.of(), List.of(), 6.0, List.of(), List.of(), Map.of(), List.of(), false));
        assertEquals(SquadCockpitService.SEM_DADO, c.saude().estado());
    }

    @Test
    void variacaoDesdeOntemDaPrevisaoEDosImpedimentos() {
        SquadIssueSnapshot f = issue("A", "indeterminate", 80, "ana");
        f.setFlagged(true);
        SquadDailySnapshot ontem = SquadDailySnapshot.builder().snapshotDate("2026-12-10").sprintId("42")
                .scopeEstimateSec(h(100)).doneEstimateSec(h(16)).flaggedIssues(0).build();
        Cockpit c = run(List.of(issue("D", "done", 20, "ana"), f), List.of(), true, List.of(ontem), List.of(), List.of(), List.of(), false);
        assertEquals(1.0, crit(c, "impedimentos").variacaoOntem());
        assertNotNull(crit(c, "previsao").variacaoOntem());
    }

    @Test
    void fechamentoAnteriorTrazOStatusDoFechamentoEOStatusDeHoje() {
        SquadIssueSnapshot hoje = issue("OLD1", "done", 5, "carla");
        CloseItem ci = new CloseItem("41", "OLD1", "Corrigir extrato", "In Progress", "Carla", h(5), at("2026-12-04T20:00:00Z"));
        Cockpit c = run(List.of(hoje), List.of(), true, List.of(), List.of(), List.of(), List.of(ci), false);
        assertEquals("41", c.fechamentoAnterior().sprintId());
        assertEquals("In Progress", c.fechamentoAnterior().itens().get(0).statusNoFechamento());
        assertEquals("Concluído", c.fechamentoAnterior().itens().get(0).hoje());
    }

    @Test
    void planejamentoUsaAsSprintsFechadasDaFotoEmHoras() {
        java.util.ArrayList<SquadDailySnapshot> daily = new java.util.ArrayList<>();
        // Sprint 40: comprometeu 100 h, entregou 90 h. Sprint 41: comprometeu 120 h, entregou 60 h.
        daily.add(SquadDailySnapshot.builder().snapshotDate("2026-11-10").sprintId("40").scopeEstimateSec(h(100)).doneEstimateSec(h(10)).build());
        daily.add(SquadDailySnapshot.builder().snapshotDate("2026-11-20").sprintId("40").scopeEstimateSec(h(100)).doneEstimateSec(h(90)).build());
        daily.add(SquadDailySnapshot.builder().snapshotDate("2026-11-24").sprintId("41").scopeEstimateSec(h(120)).doneEstimateSec(h(5)).build());
        daily.add(SquadDailySnapshot.builder().snapshotDate("2026-12-04").sprintId("41").scopeEstimateSec(h(120)).doneEstimateSec(h(60)).build());
        Cockpit c = run(List.of(issue("A", "indeterminate", 150, "ana")), List.of(), true, daily, List.of(), List.of(), List.of(), false);
        assertEquals(2, c.planejamento().sprintsConsideradas());
        assertEquals(75.0, c.planejamento().entregaMediaH());
        assertEquals(200.0, c.planejamento().comprometidoSobreMediaPercentual());
        assertEquals(70.0, c.planejamento().previsibilidadePercentual()); // média de 90% e 50%
    }

    @Test
    void planejamentoSemSprintFechadaVoltaSemDado() {
        Cockpit c = run(List.of(issue("A", "indeterminate", 10, "ana")), List.of(), true, List.of(), List.of(), List.of(), List.of(), false);
        assertEquals(SquadCockpitService.SEM_DADO, c.planejamento().estado());
    }

    private Cockpit comLeitura(LocalDate today, List<SquadMember> roster, List<SquadWorklogDay> logs, SquadCockpitService.HorasLidas lidas) {
        List<SquadIssueSnapshot> issues = List.of(issue("A", "indeterminate", 10, "ana"));
        return SquadCockpitService.compute(new SquadCockpitService.Inputs("SQ1", "42", "Sprint 42", today, START, END, Calendar.empty(),
                issues, List.of(), true, List.of(), roster, 6.0, logs, List.of(), Map.of(), issues, true, lidas));
    }

    private static com.agilespace.backend.domain.SquadWorklogSync sync(String de, String ate) {
        return com.agilespace.backend.domain.SquadWorklogSync.builder().squadId("SQ1").syncedAt(java.time.LocalDateTime.of(2026, 12, 11, 8, 0))
                .windowFrom(LocalDate.parse(de)).windowTo(LocalDate.parse(ate)).status("OK").build();
    }

    @Test
    void horasNaoCobramODiaDeHojeNemDiaAindaNaoLido() {
        List<SquadMember> roster = List.of(member("ana", "Ana", "Developer"));
        // Lançou 6 h em cada um dos 4 dias já lidos (07 a 10/12); hoje, 11/12, ainda não foi lido.
        List<SquadWorklogDay> logs = List.of(log("ana", "2026-12-07", 6), log("ana", "2026-12-08", 6), log("ana", "2026-12-09", 6), log("ana", "2026-12-10", 6));
        var lidas = SquadCockpitService.HorasLidas.de(sync("2026-11-26", "2026-12-10"), START, END, TODAY);
        assertEquals(new SquadCockpitService.HorasLidas(START, LocalDate.of(2026, 12, 10)), lidas);
        Cockpit c = comLeitura(TODAY, roster, logs, lidas);
        assertEquals(100.0, crit(c, "horas").valor());
        assertEquals(SquadCockpitService.OK, crit(c, "horas").estado());
        assertTrue(crit(c, "horas").detalhe().contains("esperadas até 10/12"), crit(c, "horas").detalhe());
        assertEquals(24.0, c.pessoas().get(0).horasEsperadas());
        assertEquals(24.0, c.papeis().get(0).horasEsperadas());
    }

    @Test
    void horasNoPrimeiroDiaOuNuncaLidasFicamSemDadoEmVezDeZeroPorCento() {
        List<SquadMember> roster = List.of(member("ana", "Ana", "Developer"));
        assertNull(SquadCockpitService.HorasLidas.de(null, START, END, TODAY));
        assertNull(SquadCockpitService.HorasLidas.de(sync("2026-11-23", "2026-12-04"), START, END, START)); // 1º dia: só há leitura de antes
        Cockpit c = comLeitura(START, roster, List.of(), null);
        assertEquals(SquadCockpitService.SEM_DADO, crit(c, "horas").estado());
        assertNull(crit(c, "horas").valor());
        assertNull(c.pessoas().get(0).horasLancadas());
        assertNull(c.pessoas().get(0).horasEsperadas());
        assertNull(c.papeis().get(0).aderenciaPct());
    }

    @Test
    void leituraQueNaoAlcancaOComecoDaSprintDizOPeriodoECobraSoEle() {
        var lidas = SquadCockpitService.HorasLidas.de(sync("2026-12-09", "2026-12-10"), START, END, TODAY);
        Cockpit c = comLeitura(TODAY, List.of(member("ana", "Ana", "Developer")),
                List.of(log("ana", "2026-12-07", 6), log("ana", "2026-12-09", 6)), lidas);
        assertEquals(50.0, crit(c, "horas").valor()); // 6 de 12 h: o dia 07 está fora da leitura atual
        assertTrue(crit(c, "horas").detalhe().contains("de 09/12 a 10/12"));
    }

    @Test
    void diasParadosNaoContamAmanha() {
        var in = new SquadCockpitService.Inputs("SQ1", "42", "S", LocalDate.of(2026, 12, 9), START, END, Calendar.empty(),
                List.of(), List.of(), true, List.of(), List.of(), 6.0, List.of(), List.of(), Map.of(), List.of(), false);
        assertEquals(1, SquadCockpitService.workingDaysSince(in, at("2026-12-08T13:00:00Z")));
        assertEquals(0, SquadCockpitService.workingDaysSince(in, at("2026-12-09T13:00:00Z")));
    }

    @Test
    void papelDaPessoaSaiComOMesmoNomeDoResumoPorPapel() {
        Cockpit c = comLeitura(TODAY, List.of(member("ana", "Ana", "Desenvolvedor")), List.of(), null);
        assertEquals(c.papeis().get(0).papel(), c.pessoas().get(0).papel());
    }
}
