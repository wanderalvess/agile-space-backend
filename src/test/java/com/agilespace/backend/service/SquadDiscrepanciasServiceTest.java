package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaNotificacao;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.DiscrepanciaNotificacaoRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.agilespace.backend.service.SquadCalendarService.Calendar;
import com.agilespace.backend.service.SquadCockpitStore.Transition;
import com.agilespace.backend.service.SquadDiscrepanciasService.Item;
import com.agilespace.backend.service.SquadDiscrepanciasService.NotificarRequest;
import com.agilespace.backend.service.SquadDiscrepanciasService.NotificarResposta;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SquadDiscrepanciasServiceTest {

    private static final LocalDate START = LocalDate.of(2026, 12, 7);
    private static final LocalDate END = LocalDate.of(2026, 12, 18);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    private SquadService squadService;
    private SquadCockpitService cockpit;
    private SquadAccessService access;
    private JiraService jira;
    private UserJiraConfigRepository cfgRepo;
    private DiscrepanciaNotificacaoRepository notifRepo;
    private SquadDiscrepanciasService service;

    @BeforeEach
    void setUp() {
        squadService = mock(SquadService.class);
        cockpit = mock(SquadCockpitService.class);
        access = mock(SquadAccessService.class);
        jira = mock(JiraService.class);
        cfgRepo = mock(UserJiraConfigRepository.class);
        notifRepo = mock(DiscrepanciaNotificacaoRepository.class);
        service = new SquadDiscrepanciasService(squadService, cockpit, access, jira, cfgRepo, notifRepo);
        Squad squad = new Squad();
        squad.setJiraDomain("empresa.atlassian.net");
        when(squadService.getSquad("SQ1")).thenReturn(Optional.of(squad));
        when(access.isSquadLeadership("SQ1", "lider", "USER")).thenReturn(true);
        when(access.isSquadLeadership("SQ1", "dev", "USER")).thenReturn(false);
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setUserId("lider");
        cfg.setToken("tok");
        cfg.setDomain("empresa.atlassian.net");
        when(cfgRepo.findById("lider")).thenReturn(Optional.of(cfg));
        when(notifRepo.findBySquadIdAndJiraKeyInAndCreatedAtAfter(anyString(), any(), any())).thenReturn(List.of());
    }

    // ---------------------------------------------------------------- dados

    private static SquadIssueSnapshot issue(String key, String cat, Integer estH, String assignee) {
        return SquadIssueSnapshot.builder().jiraKey(key).title("Título " + key).status(cat.equals("done") ? "Done" : cat.equals("new") ? "To Do" : "In Progress")
                .statusCategory(cat).estimateSec(estH == null ? null : estH * 3600L)
                .assigneeId(assignee).assigneeName(assignee == null ? null : assignee.toUpperCase()).build();
    }

    /** Cinco concluídos com 1 dia útil de ciclo: o limite da squad (p85) passa a ser 1 dia útil. */
    private static List<SquadIssueSnapshot> concluidos(List<Transition> tr) {
        List<SquadIssueSnapshot> out = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            SquadIssueSnapshot d = issue("D" + i, "done", 4, "ana");
            d.setResolutionDate("2026-12-02T13:00:00Z");
            out.add(d);
            tr.add(new Transition("D" + i, SquadCockpitStore.FIELD_STATUS, "To Do", "In Progress", "", "", Instant.parse("2026-12-01T13:00:00Z")));
        }
        return out;
    }

    private static SquadCockpitService.Inputs inputs(List<SquadIssueSnapshot> issues, List<Transition> tr) {
        List<SquadIssueSnapshot> all = new ArrayList<>(issues);
        return new SquadCockpitService.Inputs("SQ1", "42", "Sprint 42", TODAY, START, END, Calendar.empty(), issues, tr, true,
                List.of(), List.of(), 6.0, List.of(), List.of(), new HashMap<>(), all, true);
    }

    private static List<Item> tipo(List<Item> itens, String tipo) {
        return itens.stream().filter(i -> i.tipo().equals(tipo)).collect(Collectors.toList());
    }

    private void carregar(List<SquadIssueSnapshot> issues, List<Transition> tr) {
        when(cockpit.loadInputs(any(), eq("SQ1"), eq(true), any())).thenAnswer(a -> inputs(issues, tr));
    }

    // ---------------------------------------------------------------- tipos

    @Test
    void semEstimativaIgnoraConcluidosEPegaZeroENulo() {
        List<SquadIssueSnapshot> is = List.of(issue("A", "new", null, "ana"), issue("B", "indeterminate", 0, "ana"),
                issue("C", "done", null, "ana"), issue("D", "new", 5, "ana"));
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(is, List.of())), "SEM_ESTIMATIVA");
        assertEquals(List.of("A", "B"), r.stream().map(Item::chave).toList());
    }

    @Test
    void itensDeGestaoNaoEntramEmNenhumTipo() {
        SquadIssueSnapshot horas = issue("G1", "new", null, null);
        horas.setTitle("[SUSTENTAÇÃO] HORAS DE GESTÃO - 2026.12/1");
        SquadIssueSnapshot refino = issue("G2", "new", null, "ana");
        refino.setTitle("Refinamento DDWMISSI - Sprint 2026.12/1");
        SquadIssueSnapshot apoio = issue("G3", "indeterminate", null, "ana");
        apoio.setTitle("Apoio - Diversos (Sub-tarefa)");
        SquadIssueSnapshot normal = issue("N1", "new", null, "ana");
        List<Item> r = SquadDiscrepanciasService.detectar(inputs(List.of(horas, refino, apoio, normal), List.of()));
        assertEquals(List.of("N1"), r.stream().map(Item::chave).distinct().toList());
    }

    @Test
    void itemDeGestaoComparaSemAcentoESemMaiusculasEIgnoraTituloNulo() {
        assertEquals(true, SquadDiscrepanciasService.itemDeGestao("Horas de gestão"));
        assertEquals(true, SquadDiscrepanciasService.itemDeGestao("[INOVAÇÃO] HORAS DE GESTAO"));
        assertEquals(false, SquadDiscrepanciasService.itemDeGestao("Corrige lote inexistente"));
        assertEquals(false, SquadDiscrepanciasService.itemDeGestao(null));
    }

    @Test
    void paradoAlemDoNormalUsaARegraDoCockpit() {
        List<Transition> tr = new ArrayList<>();
        List<SquadIssueSnapshot> is = new ArrayList<>(concluidos(tr));
        is.add(issue("P", "indeterminate", 8, "bia"));
        is.add(issue("Q", "indeterminate", 8, "bia"));
        tr.add(new Transition("P", SquadCockpitStore.FIELD_STATUS, "To Do", "In Progress", "", "", Instant.parse("2026-12-07T13:00:00Z")));
        tr.add(new Transition("Q", SquadCockpitStore.FIELD_STATUS, "To Do", "In Progress", "", "", Instant.parse("2026-12-11T13:00:00Z")));
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(is, tr)), "PARADO_ALEM_DO_NORMAL");
        assertEquals(1, r.size());
        assertEquals("P", r.get(0).chave());
        assertEquals(4, r.get(0).diasParado());
    }

    @Test
    void atrasadoParaIniciarPelaDataPrevistaDeInicio() {
        SquadIssueSnapshot atrasada = issue("A", "new", 4, "ana");
        atrasada.setTargetStart("2026-12-09");
        atrasada.setDatesAreInferred(false);
        SquadIssueSnapshot futura = issue("B", "new", 4, "ana");
        futura.setTargetStart("2026-12-14");
        futura.setDatesAreInferred(false);
        SquadIssueSnapshot emAndamento = issue("C", "indeterminate", 4, "ana");
        emAndamento.setTargetStart("2026-12-08");
        emAndamento.setDatesAreInferred(false);
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(List.of(atrasada, futura, emAndamento), List.of())), "ATRASADO_PARA_INICIAR");
        assertEquals(1, r.size());
        assertEquals("A", r.get(0).chave());
        assertEquals(2, r.get(0).diasParado());
        assertTrue(r.get(0).detalhe().contains("data prevista de início"));
    }

    @Test
    void atrasadoParaIniciarSemDataUsaLimiteDaSquadDesdeInicioDaSprint() {
        List<Transition> tr = new ArrayList<>();
        List<SquadIssueSnapshot> is = new ArrayList<>(concluidos(tr));
        SquadIssueSnapshot semData = issue("A", "new", 4, "ana");
        SquadIssueSnapshot inferida = issue("B", "new", 4, "ana");
        inferida.setTargetStart("2026-12-30"); // data inferida (fallback do sync) não vale como prevista
        inferida.setDatesAreInferred(true);
        is.add(semData);
        is.add(inferida);
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(is, tr)), "ATRASADO_PARA_INICIAR");
        assertEquals(List.of("A", "B"), r.stream().map(Item::chave).toList());
        assertTrue(r.get(0).detalhe().contains("desde o início da sprint"));
    }

    @Test
    void atrasadoSemDataESemLimiteDaSquadNaoInventaNada() {
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(List.of(issue("A", "new", 4, "ana")), List.of())), "ATRASADO_PARA_INICIAR");
        assertTrue(r.isEmpty());
    }

    @Test
    void semResponsavelSoEmAndamento() {
        List<SquadIssueSnapshot> is = List.of(issue("A", "indeterminate", 4, null), issue("B", "new", 4, null),
                issue("C", "done", 4, null), issue("D", "indeterminate", 4, "ana"));
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(is, List.of())), "SEM_RESPONSAVEL");
        assertEquals(List.of("A"), r.stream().map(Item::chave).toList());
    }

    @Test
    void horasAcimaDoEstimado() {
        SquadIssueSnapshot estourou = issue("A", "indeterminate", 4, "ana");
        estourou.setLoggedSec(5 * 3600L);
        SquadIssueSnapshot dentro = issue("B", "indeterminate", 4, "ana");
        dentro.setLoggedSec(4 * 3600L);
        SquadIssueSnapshot concluida = issue("C", "done", 4, "ana");
        concluida.setLoggedSec(9 * 3600L);
        List<Item> r = tipo(SquadDiscrepanciasService.detectar(inputs(List.of(estourou, dentro, concluida), List.of())), "HORAS_ACIMA_DO_ESTIMADO");
        assertEquals(1, r.size());
        assertEquals("A", r.get(0).chave());
        assertEquals(4.0, r.get(0).estimativaHoras());
        assertEquals(5.0, r.get(0).lancadoHoras());
    }

    @Test
    void concluidosNuncaEntramEmNenhumTipo() {
        SquadIssueSnapshot d = issue("A", "done", null, null);
        d.setLoggedSec(99 * 3600L);
        assertTrue(SquadDiscrepanciasService.detectar(inputs(List.of(d), List.of())).isEmpty());
    }

    // ---------------------------------------------------------------- listar, filtros, autorização

    @Test
    void filtrosCombinaveisEResumoCompleto() {
        List<SquadIssueSnapshot> is = List.of(issue("A", "indeterminate", null, "ana"), issue("B", "new", null, "ana"),
                issue("C", "indeterminate", null, "bia"), issue("D", "indeterminate", 4, null));
        carregar(is, List.of());
        var todos = service.listar("SQ1", "lider", "USER", null, null, null, TODAY);
        assertEquals(5, todos.resumo().size());
        assertEquals(3, todos.resumo().get(0).quantidade());
        assertEquals(1, todos.resumo().stream().filter(s -> s.tipo().equals("SEM_RESPONSAVEL")).findFirst().get().quantidade());

        var ana = service.listar("SQ1", "lider", "USER", "SEM_ESTIMATIVA", "ANA", "in progress", TODAY);
        assertEquals(List.of("A"), ana.itens().stream().map(Item::chave).toList());
        // o resumo respeita pessoa+status, mas não some por causa do tipo
        assertEquals(1, ana.resumo().get(0).quantidade());

        var porId = service.listar("SQ1", "lider", "USER", "sem_estimativa", "bia", null, TODAY);
        assertEquals(List.of("C"), porId.itens().stream().map(Item::chave).toList());
    }

    @Test
    void tipoInvalidoDa400() {
        carregar(List.of(), List.of());
        var e = assertThrows(ResponseStatusException.class, () -> service.listar("SQ1", "lider", "USER", "XPTO", null, null, TODAY));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void naoLiderancaRecebe403NaListagemENaNotificacao() {
        carregar(List.of(), List.of());
        var e1 = assertThrows(ResponseStatusException.class, () -> service.listar("SQ1", "dev", "USER", null, null, null, TODAY));
        assertEquals(403, e1.getStatusCode().value());
        var e2 = assertThrows(ResponseStatusException.class,
                () -> service.notificar("SQ1", "dev", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", true)));
        assertEquals(403, e2.getStatusCode().value());
        verifyNoInteractions(jira);
    }

    @Test
    void jaNotificadoEmApareceNoItem() {
        carregar(List.of(issue("A", "new", null, "ana")), List.of());
        DiscrepanciaNotificacao n = DiscrepanciaNotificacao.builder().jiraKey("A").tipo("SEM_ESTIMATIVA").createdAt(LocalDateTime.now().minusDays(2)).build();
        when(notifRepo.findBySquadIdAndJiraKeyInAndCreatedAtAfter(anyString(), any(), any())).thenReturn(List.of(n));
        var r = service.listar("SQ1", "lider", "USER", null, null, null, TODAY);
        assertNotNull(r.itens().get(0).jaNotificadoEm());
    }

    // ---------------------------------------------------------------- notificar

    private void umaSemEstimativa(String... chaves) {
        List<SquadIssueSnapshot> is = new ArrayList<>();
        for (String c : chaves) is.add(issue(c, "new", null, "ana"));
        carregar(is, List.of());
    }

    @Test
    void previaNaoEscreveNemLeNoJira() {
        umaSemEstimativa("A");
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", false));
        assertFalse(r.confirmado());
        assertEquals(1, r.previa().size());
        assertFalse(r.previa().get(0).seraPulada());
        assertTrue(r.previa().get(0).texto().contains("sem estimativa"));
        assertTrue(r.resultados().isEmpty());
        verifyNoInteractions(jira);
        verify(notifRepo, never()).save(any());
    }

    @Test
    void confirmacaoOmitidaTrataComoPrevia() {
        umaSemEstimativa("A");
        service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", null));
        verifyNoInteractions(jira);
    }

    @Test
    void confirmarPostaUmaVezComMencaoERegistra() {
        umaSemEstimativa("A");
        when(jira.listComments(any(), any(), eq("A"))).thenReturn(List.of());
        when(jira.addComment(any(), eq("tok"), eq("A"), anyString())).thenReturn("777");
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A", "A"), "SEM_ESTIMATIVA", true));
        assertEquals("NOTIFICADA", r.resultados().get(0).resultado());
        assertEquals(1, r.resultados().size());
        var texto = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jira, times(1)).addComment(any(), any(), eq("A"), texto.capture());
        assertTrue(texto.getValue().contains("[~accountid:ana]"));
        var saved = org.mockito.ArgumentCaptor.forClass(DiscrepanciaNotificacao.class);
        verify(notifRepo, times(1)).save(saved.capture());
        assertEquals("lider", saved.getValue().getSolicitante());
        assertEquals("777", saved.getValue().getCommentId());
    }

    @Test
    void puladaSeNotificadaNasUltimas24h() {
        umaSemEstimativa("A");
        DiscrepanciaNotificacao n = DiscrepanciaNotificacao.builder().jiraKey("A").tipo("SEM_ESTIMATIVA").createdAt(LocalDateTime.now().minusHours(3)).build();
        when(notifRepo.findBySquadIdAndJiraKeyInAndCreatedAtAfter(anyString(), any(), any())).thenReturn(List.of(n));
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", true));
        assertEquals("PULADA", r.resultados().get(0).resultado());
        assertTrue(r.previa().get(0).seraPulada());
        verify(jira, never()).addComment(any(), any(), any(), any());
    }

    @Test
    void notificadaHaMaisDe24hPodeNotificarDeNovo() {
        umaSemEstimativa("A");
        DiscrepanciaNotificacao n = DiscrepanciaNotificacao.builder().jiraKey("A").tipo("SEM_ESTIMATIVA").createdAt(LocalDateTime.now().minusHours(30)).build();
        when(notifRepo.findBySquadIdAndJiraKeyInAndCreatedAtAfter(anyString(), any(), any())).thenReturn(List.of(n));
        when(jira.listComments(any(), any(), any())).thenReturn(List.of());
        when(jira.addComment(any(), any(), any(), any())).thenReturn("1");
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", true));
        assertEquals("NOTIFICADA", r.resultados().get(0).resultado());
    }

    @Test
    void puladaSeOMesmoTextoJaEstaNoJira() throws Exception {
        umaSemEstimativa("A");
        NotificarResposta previa = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", false));
        String texto = previa.previa().get(0).texto();
        var comment = new ObjectMapper().createObjectNode().put("id", "9").put("body", texto);
        when(jira.listComments(any(), any(), eq("A"))).thenReturn(List.of(comment));
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", true));
        assertEquals("PULADA", r.resultados().get(0).resultado());
        verify(jira, never()).addComment(any(), any(), any(), any());
        verify(notifRepo, never()).save(any());
    }

    @Test
    void chaveSemADiscrepanciaAtualEPulada() {
        umaSemEstimativa("A");
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("ZZ-1"), "SEM_ESTIMATIVA", true));
        assertEquals("PULADA", r.resultados().get(0).resultado());
        verify(jira, never()).addComment(any(), any(), any(), any());
    }

    @Test
    void maisDe25ChavesDa400() {
        List<String> chaves = new ArrayList<>();
        for (int i = 1; i <= 26; i++) chaves.add("K-" + i);
        var e = assertThrows(ResponseStatusException.class,
                () -> service.notificar("SQ1", "lider", "USER", new NotificarRequest(chaves, "SEM_ESTIMATIVA", true)));
        assertEquals(400, e.getStatusCode().value());
        verifyNoInteractions(jira);
    }

    @Test
    void exatamente25ChavesPassa() {
        List<String> chaves = new ArrayList<>();
        for (int i = 1; i <= 25; i++) chaves.add("K-" + i);
        umaSemEstimativa(chaves.toArray(new String[0]));
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(chaves, "SEM_ESTIMATIVA", false));
        assertEquals(25, r.previa().size());
    }

    @Test
    void erroDeUmaChaveNaoDerrubaAsOutras() {
        umaSemEstimativa("A", "B", "C");
        when(jira.listComments(any(), any(), any())).thenReturn(List.of());
        when(jira.addComment(any(), any(), eq("A"), any())).thenReturn("1");
        when(jira.addComment(any(), any(), eq("B"), any())).thenThrow(new JiraService.JiraWriteException(403, "forbidden"));
        when(jira.addComment(any(), any(), eq("C"), any())).thenReturn("3");
        NotificarResposta r = service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A", "B", "C"), "SEM_ESTIMATIVA", true));
        assertEquals(List.of("NOTIFICADA", "ERRO", "NOTIFICADA"), r.resultados().stream().map(x -> x.resultado()).toList());
        assertTrue(r.resultados().get(1).mensagem().contains("token"));
        verify(notifRepo, times(2)).save(any());
    }

    @Test
    void semTokenDoJiraDa400SemEscreverNada() {
        umaSemEstimativa("A");
        when(cfgRepo.findById("lider")).thenReturn(Optional.empty());
        var e = assertThrows(ResponseStatusException.class,
                () -> service.notificar("SQ1", "lider", "USER", new NotificarRequest(List.of("A"), "SEM_ESTIMATIVA", true)));
        assertEquals(400, e.getStatusCode().value());
        verify(jira, never()).addComment(any(), any(), any(), any());
    }

    @Test
    void semAccountIdOuEmServerNaoMenciona() {
        SquadIssueSnapshot manual = issue("A", "new", null, "manual-123");
        SquadIssueSnapshot dc = issue("B", "new", null, "JIRAUSER97280");
        assertNull(SquadDiscrepanciasService.mencao(manual, true));
        assertNull(SquadDiscrepanciasService.mencao(dc, false));
        assertEquals("[~accountid:JIRAUSER97280]", SquadDiscrepanciasService.mencao(dc, true));
        assertEquals("[~bruna.balves]", SquadDiscrepanciasService.mencao(issue("C", "new", null, "bruna.balves"), false));
    }
}
