package com.agilespace.backend.service;

import com.agilespace.backend.domain.*;
import com.agilespace.backend.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("MeuEspacoService - o que é da própria pessoa")
class MeuEspacoServiceTest {

    static final LocalDate HOJE = LocalDate.of(2026, 12, 22);
    static final Instant AGORA = Instant.parse("2026-12-22T15:00:00Z");

    final SquadAudienceService audience = mock(SquadAudienceService.class);
    final RitualSessionService sessoes = mock(RitualSessionService.class);
    final ActionPlanTaskRepository tasks = mock(ActionPlanTaskRepository.class);
    final RetroCardRepository cards = mock(RetroCardRepository.class);
    final HealthCheckBoardRepository radares = mock(HealthCheckBoardRepository.class);
    final HealthCheckVoteRepository votos = mock(HealthCheckVoteRepository.class);
    final JiraIdentityService identity = mock(JiraIdentityService.class);
    final SquadService squads = mock(SquadService.class);
    final SquadCalendarService calendar = mock(SquadCalendarService.class);
    final UserJiraConfigRepository jira = mock(UserJiraConfigRepository.class);
    final MeuEspacoService service = new MeuEspacoService(audience, sessoes, tasks, cards, radares, votos, identity, squads, calendar, jira);

    @BeforeEach
    void setUp() {
        User u = new User();
        u.setId("u1");
        u.setName("Ana Souza");
        when(audience.contextFor("u1", "MEMBER")).thenReturn(Optional.of(
                new SquadAudienceService.UserContext(u, "TESTE", List.of("teste"), Set.of(), false)));
    }

    static Object[] acao(String what, String who, LocalDate prazo, boolean publico) {
        ActionPlan p = ActionPlan.builder().id(UUID.randomUUID()).title("Plano").creatorId("outro").squadId("TESTE").isPublic(publico).build();
        return new Object[] {ActionPlanTask.builder().what(what).who(who).dueDate(prazo).build(), p};
    }

    static Object[] cartao(String boardId, String content, String quem) {
        RetroCard c = new RetroCard();
        c.setContent(content);
        c.setAssignee(quem);
        RetroBoard b = new RetroBoard();
        b.setId(boardId);
        b.setTitle("Retro " + boardId);
        b.setSquadId("TESTE");
        return new Object[] {c, b};
    }

    @Test
    @DisplayName("só as ações da pessoa, visíveis e até 7 dias; a atrasada vem primeiro")
    void acoes() {
        when(tasks.findAbertasComResponsavel(eq(Set.of("TESTE")), any())).thenReturn(List.of(
                acao("Longe", "Ana Souza", HOJE.plusDays(8), true),
                acao("Amanhã", "ana souza", HOJE.plusDays(1), true),
                acao("Atrasada", "Beto e Ana Souza", HOJE.minusDays(2), true),
                acao("De outra", "Ana Lima", HOJE, true),
                acao("Privada", "Ana Souza", HOJE, false)));
        var r = service.hoje("u1", "MEMBER", HOJE, AGORA);
        assertEquals(List.of("Atrasada", "Amanhã"), r.pendencias().stream().map(MeuEspacoService.Pendencia::titulo).toList());
        assertEquals(-2, r.pendencias().get(0).dias());
    }

    @Test
    @DisplayName("primeiro nome não basta para ser o responsável; acento e caixa não importam")
    void responsavel() {
        assertTrue(MeuEspacoService.ehResponsavel("JOSÉ da Silva; Ana", "Jose da Silva"));
        assertFalse(MeuEspacoService.ehResponsavel("Ana", "Ana Souza"));
        assertFalse(MeuEspacoService.ehResponsavel("Ana Souza", null));
    }

    @Test
    @DisplayName("ação trazida de retro em retro conta uma vez; a de retro que já virou plano, não")
    void retros() {
        Object[] plano = acao("X", "Beto", null, true);
        ((ActionPlan) plano[1]).setSourceType("RETRO");
        ((ActionPlan) plano[1]).setSourceId("r-plano");
        when(tasks.findAbertasComResponsavel(any(), any())).thenReturn(List.<Object[]>of(plano));
        when(cards.findAcoesAbertas(any(), any())).thenReturn(List.of(
                cartao("r2", "Revisar pronto", "Ana Souza"), cartao("r1", "revisar  pronto", "Ana Souza"), cartao("r-plano", "Outra", "Ana Souza")));
        var r = service.hoje("u1", "MEMBER", HOJE, AGORA);
        assertEquals(1, r.total());
        assertEquals("/retro/r2", r.pendencias().get(0).link());
    }

    @Test
    @DisplayName("radar aberto aparece só enquanto a pessoa não respondeu")
    void radar() {
        HealthCheckBoard a = new HealthCheckBoard(), b = new HealthCheckBoard();
        a.setId("a"); a.setSprintName("Clima 42"); b.setId("b");
        when(radares.findCollectingByTeams(any(), any(), any())).thenReturn(List.of(a, b));
        when(votos.findByBoardIdAndParticipantId("b", "u1")).thenReturn(List.of(new HealthCheckVote()));
        var r = service.hoje("u1", "MEMBER", HOJE, AGORA);
        assertEquals(List.of("/health-check/a"), r.pendencias().stream().map(MeuEspacoService.Pendencia::link).toList());
    }

    @Test
    @DisplayName("item parado: só o atribuído à pessoa, aberto e há 3 dias ou mais")
    void parados() {
        SquadMember m = new SquadMember();
        m.setSquadId("TESTE"); m.setJiraAccountId("ACC-1");
        when(identity.linhasDaPessoa("u1")).thenReturn(List.of(m));
        Squad s = new Squad();
        s.setId("TESTE"); s.setActiveSprintId("42");
        when(squads.getSquad("TESTE")).thenReturn(Optional.of(s));
        when(squads.getIssues("TESTE", "42")).thenReturn(List.of(
                issue("A-1", "acc-1", "indeterminate", 4), issue("A-2", "acc-1", "done", 9), issue("A-3", "acc-1", "new", 2), issue("A-4", "acc-2", "new", 9)));
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setDomain("jira.exemplo.com");
        when(jira.findById("u1")).thenReturn(Optional.of(cfg));
        var r = service.hoje("u1", "MEMBER", HOJE, AGORA);
        assertEquals(1, r.total());
        assertEquals("https://jira.exemplo.com/browse/A-1", r.pendencias().get(0).link());
    }

    static SquadIssueSnapshot issue(String key, String conta, String cat, int parado) {
        SquadIssueSnapshot i = new SquadIssueSnapshot();
        i.setJiraKey(key); i.setAssigneeId(conta); i.setStatusCategory(cat); i.setStaleSinceDays(parado); i.setTitle("T");
        return i;
    }

    @Test
    @DisplayName("calendário: feriado e ausência em dia útil, com a capacidade da pessoa; período inválido recusa")
    void calendario() {
        SquadMember m = new SquadMember();
        m.setSquadId("TESTE"); m.setJiraAccountId("ACC-1"); m.setCapacityHoursPerDay(6.0);
        when(identity.linhasDaPessoa("u1")).thenReturn(List.of(m));
        when(calendar.forSquad(any(), any(), any())).thenReturn(new SquadCalendarService.Calendar(
                Map.of(LocalDate.of(2026, 12, 25), "Natal", LocalDate.of(2026, 12, 26), "Sábado"),
                Map.of("acc-1", Map.of(LocalDate.of(2026, 12, 24), ""))));
        var c = service.calendario("u1", "MEMBER", LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 31));
        assertEquals(Map.of("2026-12-24", "Ausência", "2026-12-25", "Natal"), c.folgas());
        assertEquals(6, c.horasPorDia());
        assertNull(c.sprint());
        var rollup = new SquadMetricsRollup();
        rollup.setSprintName("Sprint 42");
        rollup.setExtraMetrics(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("activeSprintStart", "2026-12-07T13:00:00.000-0300").put("activeSprintEnd", "2026-12-24"));
        when(squads.getRollup("TESTE")).thenReturn(Optional.of(rollup));
        var sprint = service.calendario("u1", "MEMBER", HOJE, HOJE).sprint();
        assertEquals(LocalDate.of(2026, 12, 7), sprint.de());
        assertEquals(LocalDate.of(2026, 12, 24), sprint.ate());
        assertThrows(ResponseStatusException.class, () -> service.calendario("u1", "MEMBER", HOJE, HOJE.minusDays(1)));
        assertThrows(ResponseStatusException.class, () -> service.calendario("u1", "MEMBER", HOJE.minusDays(400), HOJE));
    }

    @Test
    @DisplayName("histórico conta as ações abertas da pessoa nascidas em cada sessão")
    void historico() {
        when(cards.findAcoesAbertas(any(), any())).thenReturn(List.<Object[]>of(cartao("r2", "Revisar", "Ana Souza")));
        when(sessoes.minhas(eq("u1"), any(), any())).thenReturn(List.of(
                new RitualSessionService.Minha("RETRO", "r2", "Retro", "TESTE", "Teste", AGORA, 3, "FINISHED", null, null, "/retro/r2", true, null)));
        assertEquals(1, service.historico("u1", "MEMBER").get(0).minhasAcoes());
    }
}
