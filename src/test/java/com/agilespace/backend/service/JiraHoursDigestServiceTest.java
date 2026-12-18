package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("JiraHoursDigestService - aviso diário de horas do Jira")
class JiraHoursDigestServiceTest {

    private static final ZoneId SP = ZoneId.of("America/Sao_Paulo");

    @Mock SquadRepository squadRepository;
    @Mock SquadMemberRepository squadMemberRepository;
    @Mock SquadMemberExclusionRepository exclusionRepository;
    @Mock ProjectMemberRoleRepository projectMemberRoleRepository;
    @Mock UserJiraConfigRepository userJiraConfigRepository;
    @Mock JiraService jiraService;
    @Mock NotificationService notificationService;
    @Mock SquadChatService chatService;
    @Mock AcompanhamentoPrefService prefService;

    @Mock SquadWorklogStore store;
    @Mock com.agilespace.backend.repository.SquadWorklogDayRepository dayRepository;
    @Mock com.agilespace.backend.repository.SquadWorklogSyncRepository syncRepository;
    @Mock com.agilespace.backend.repository.SquadIssueSnapshotRepository snapshotRepository;
    @Mock com.agilespace.backend.repository.SprintPlanRepository planRepository;
    @Mock com.agilespace.backend.repository.SprintPlanHolidayRepository holidayRepository;
    @Mock com.agilespace.backend.repository.SprintPlanAbsenceRepository absenceRepository;

    JiraHoursDigestService service;
    SquadCalendarService calendar;
    SquadWorkInsightsService insights;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        calendar = new SquadCalendarService(planRepository, holidayRepository, absenceRepository);
        insights = new SquadWorkInsightsService(snapshotRepository);
        SquadHoursService hours = new SquadHoursService(squadRepository, squadMemberRepository, exclusionRepository,
                projectMemberRoleRepository, userJiraConfigRepository, jiraService, store, dayRepository, syncRepository,
                insights, calendar, new ObjectMapper(), "America/Sao_Paulo", 30);
        service = new JiraHoursDigestService(squadRepository, squadMemberRepository, exclusionRepository,
                notificationService, hours, calendar, insights, chatService, prefService);
        // Sem escolha da pessoa, tudo ligado e um aviso por squad (o comportamento de antes).
        when(prefService.wantingHours(any(), any())).thenAnswer(i -> new java.util.LinkedHashSet<String>(i.<java.util.Collection<String>>getArgument(1)));
        when(prefService.wantingRisk(any(), any())).thenAnswer(i -> new java.util.LinkedHashSet<String>(i.<java.util.Collection<String>>getArgument(1)));
        when(prefService.consolidating(any())).thenReturn(Set.of());
    }

    @Test
    @DisplayName("Segunda-feira olha a sexta; terça olha a segunda")
    void previousBusinessDay() {
        assertEquals(LocalDate.of(2026, 12, 4), JiraHoursDigestService.previousBusinessDay(LocalDate.of(2026, 12, 7))); // seg -> sex
        assertEquals(LocalDate.of(2026, 12, 7), JiraHoursDigestService.previousBusinessDay(LocalDate.of(2026, 12, 8))); // ter -> seg
        assertEquals(LocalDate.of(2026, 12, 4), JiraHoursDigestService.previousBusinessDay(LocalDate.of(2026, 12, 6))); // dom -> sex
    }

    @Test
    @DisplayName("Formata horas: inteiro sem casa, fração com vírgula")
    void formatHours() {
        assertEquals("3h", JiraHoursDigestService.formatHours(3.0));
        assertEquals("0h", JiraHoursDigestService.formatHours(0));
        assertEquals("1,5h", JiraHoursDigestService.formatHours(1.5));
    }

    @Test
    @DisplayName("Lançamento perto da meia-noite conta no dia local, não no UTC")
    void startedDayUsesLocalZone() {
        assertEquals(LocalDate.of(2026, 12, 9), JiraHoursDigestService.startedDay("2026-12-09T22:30:00.000-0300", SP));
        assertEquals(LocalDate.of(2026, 12, 9), JiraHoursDigestService.startedDay("2026-12-10T01:30:00.000+0000", SP));
        assertNull(JiraHoursDigestService.startedDay("lixo", SP));
    }

    @Test
    @DisplayName("Texto longo é cortado com 'e mais N' e cabe no limite da notificação")
    void composeTextTruncates() {
        List<JiraHoursDigestService.PersonHours> many = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) many.add(new JiraHoursDigestService.PersonHours("Fulano" + i + " Sobrenome", 1));
        String text = JiraHoursDigestService.composeText(LocalDate.of(2026, 12, 9), many);
        assertTrue(text.length() <= 500, "tamanho " + text.length());
        assertTrue(text.contains("e mais"));
    }

    @Test
    @DisplayName("o aviso de horas lista só DEV e QA, com nome e sobrenome")
    void soDevEQaComSobrenome() {
        assertTrue(JiraHoursDigestService.entraNoAviso("Developer"));
        assertTrue(JiraHoursDigestService.entraNoAviso("Desenvolvedor(a)"));
        assertTrue(JiraHoursDigestService.entraNoAviso("QA"));
        assertTrue(JiraHoursDigestService.entraNoAviso("Analista de QA"));
        assertFalse(JiraHoursDigestService.entraNoAviso("Product Owner"));
        assertFalse(JiraHoursDigestService.entraNoAviso("Agile Master"));
        assertFalse(JiraHoursDigestService.entraNoAviso("Tech Lead"));
        assertFalse(JiraHoursDigestService.entraNoAviso(null));
        assertEquals("Wanderson Santos", JiraHoursDigestService.shortName("Wanderson Alves Santos"));
        assertEquals("Ana Lima", JiraHoursDigestService.shortName(" Ana   Lima "));
        assertEquals("Zé", JiraHoursDigestService.shortName("Zé"));
        assertEquals("", JiraHoursDigestService.shortName(null));
    }

    @Test
    @DisplayName("Texto do Google Chat: lista inteira em ordem, negrito no título, 'ausente' e link só se houver endereço")
    void composeChatText() {
        var people = List.of(
                new JiraHoursDigestService.PersonHours("Ana Lima", 6),
                new JiraHoursDigestService.PersonHours("Bruno Dias", 0, true),
                new JiraHoursDigestService.PersonHours("Carla Reis", 0));
        String text = JiraHoursDigestService.composeChatText("SQ1", "DDWMISSI", LocalDate.of(2026, 12, 9), people, "https://app.x.com.br/");
        assertEquals("*Horas no Jira — DDWMISSI* · qua. 09/12\n• Ana Lima — 6h\n• Bruno Dias — ausente\n• Carla Reis — 0h\nAbrir o painel: https://app.x.com.br/acompanhamento?squadId=SQ1", text);
        assertFalse(JiraHoursDigestService.composeChatText("SQ1", "DDWMISSI", LocalDate.of(2026, 12, 9), people, "").contains("Abrir o painel"));
        assertFalse(JiraHoursDigestService.composeChatText("SQ1", "DDWMISSI", LocalDate.of(2026, 12, 9), people, null).contains("Abrir o painel"));
    }

    @Test
    @DisplayName("Texto do Google Chat com muita gente cabe no teto e diz quantos ficaram de fora")
    void composeChatTextTruncates() {
        List<JiraHoursDigestService.PersonHours> many = new java.util.ArrayList<>();
        for (int i = 0; i < 400; i++) many.add(new JiraHoursDigestService.PersonHours("Fulano" + i + " Sobrenome", 1));
        String text = JiraHoursDigestService.composeChatText("SQ1", "K", LocalDate.of(2026, 12, 9), many, "https://app.x.com.br");
        assertTrue(text.length() <= JiraHoursDigestService.CHAT_TEXT_BUDGET, "tamanho " + text.length());
        assertTrue(text.contains("… e mais"));
        assertTrue(text.endsWith("/acompanhamento?squadId=SQ1"));
    }

    @Test
    @DisplayName("Aviso de entregas no Google Chat leva o título em negrito e o texto do sino")
    void composeChatRiskText() {
        assertEquals("*Entregas que dependem de uma pessoa só — K*\nSprint 5: K-1 (Ana).", JiraHoursDigestService.composeChatRiskText("SQ1", "K", "Sprint 5: K-1 (Ana).", null));
        assertEquals("*Entregas que dependem de uma pessoa só — K*\nSprint 5: K-1 (Ana).\nAbrir o painel: https://app.x.com.br/acompanhamento?squadId=SQ1",
                JiraHoursDigestService.composeChatRiskText("SQ1", "K", "Sprint 5: K-1 (Ana).", "https://app.x.com.br"));
    }

    @Test
    @DisplayName("Links dos avisos levam a squad (codificada); sem squad, o painel geral")
    void linkCarriesSquad() {
        assertEquals("/acompanhamento?squadId=SQ1", JiraHoursDigestService.link("SQ1"));
        assertEquals("/acompanhamento?squadId=A%26B+C", JiraHoursDigestService.link("A&B C"));
        assertEquals("/acompanhamento", JiraHoursDigestService.link(null));
        assertEquals("/acompanhamento", JiraHoursDigestService.link(" "));
    }

    private static String issues(String... worklogs) {
        return "{\"total\":1,\"issues\":[{\"key\":\"DDW-1\",\"fields\":{\"worklog\":{\"worklogs\":[" + String.join(",", worklogs) + "]}}}]}";
    }

    private static String wl(String account, String started, int seconds) {
        return "{\"author\":{\"accountId\":\"" + account + "\"},\"started\":\"" + started + "\",\"timeSpentSeconds\":" + seconds + "}";
    }

    @Test
    @DisplayName("Avisa a liderança com horas por pessoa, 0h para quem não lançou, ignora outro dia e excluídos")
    void digestForSquad() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").syncOwnerUserId("owner").jiraDomain("jira.x").build();
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(userJiraConfigRepository.findById("owner")).thenReturn(Optional.of(cfg));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("lider1").isLeadership(true).build(),
                ProjectMemberRole.builder().userId("dev1").isLeadership(false).build()));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                SquadMember.builder().role("Developer").jiraAccountId("w1").displayName("Wanderson Alves").build(),
                SquadMember.builder().role("Developer").jiraAccountId("h1").displayName("Helen Souza").build(),
                SquadMember.builder().role("Developer").jiraAccountId("z1").displayName("Zé Silva").build(),
                SquadMember.builder().role("Developer").jiraAccountId("x1").displayName("Saiu Da Squad").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of(
                SquadMemberExclusion.builder().jiraAccountId("x1").build()));
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(issues(
                wl("W1", "2026-12-09T10:00:00.000-0300", 3 * 3600),
                wl("h1", "2026-12-09T15:00:00.000-0300", 6 * 3600),
                wl("z1", "2026-12-08T10:00:00.000-0300", 8 * 3600))));
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));

        var result = service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP);

        assertNotNull(result);
        assertEquals(3, result.people().size());
        // ordem alfabética, sem ranking por horas
        assertEquals("Helen Souza", result.people().get(0).name());
        assertEquals(6.0, result.people().get(0).hours());
        assertEquals("Wanderson Alves", result.people().get(1).name());
        assertEquals(3.0, result.people().get(1).hours());
        assertEquals("Zé Silva", result.people().get(2).name());
        // o mesmo aviso também vai ao Google Chat da squad (se houver webhook), com a lista em ordem alfabética
        ArgumentCaptor<String> chat = ArgumentCaptor.forClass(String.class);
        verify(chatService).postDigest(eq("SQ1"), eq(LocalDate.of(2026, 12, 9)), chat.capture());
        assertTrue(chat.getValue().startsWith("*Horas no Jira — DDWMISSI*"), chat.getValue());
        assertTrue(chat.getValue().indexOf("Helen Souza — 6h") < chat.getValue().indexOf("Wanderson Alves — 3h"), chat.getValue());
        assertEquals(0.0, result.people().get(2).hours()); // Zé lançou em outro dia
        assertEquals(1, result.recipients());

        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Helen Souza 6h · Wanderson Alves 3h · Zé Silva 0h"), draft.getValue().text());
        assertEquals("/acompanhamento?squadId=SQ1", draft.getValue().link());
        assertEquals("JIRA_HOURS:SQ1:2026-12-09", draft.getValue().dedupeKey());
    }

    @Test
    @DisplayName("Squad sem liderança cadastrada não chama o Jira nem notifica")
    void noLeadershipSkips() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").syncOwnerUserId("owner").jiraDomain("jira.x").build();
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(userJiraConfigRepository.findById("owner")).thenReturn(Optional.of(cfg));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of());

        assertNull(service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP));
        verifyNoInteractions(jiraService);
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("Cenário: Anderson lança 5h na segunda; na terça o Guilherme (liderança) é avisado")
    void mondayHoursNotifiedOnTuesday() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").jiraDomain("jira.x").build();
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(squadRepository.findAll()).thenReturn(List.of(squad));
        when(userJiraConfigRepository.findById("guilherme")).thenReturn(Optional.of(cfg));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("guilherme").isLeadership(true).build()));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                SquadMember.builder().role("Developer").jiraAccountId("anderson").displayName("Anderson Lima").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(issues(
                wl("anderson", "2026-12-14T09:00:00.000-0300", 5 * 3600)))); // segunda 14/12
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));

        var result = service.runForAllSquads(LocalDate.of(2026, 12, 15), SP); // terça 15/12

        assertEquals(1, result.size());
        assertEquals(LocalDate.of(2026, 12, 14), result.get(0).day());
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("guilherme")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Anderson Lima 5h"), draft.getValue().text());
    }

    @Test
    @DisplayName("Usa o token da liderança; quem sincroniza só entra se nenhum líder tiver token")
    void leaderTokenPreferredOverSyncOwner() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").syncOwnerUserId("owner").jiraDomain("jira.x").build();
        UserJiraConfig leaderCfg = new UserJiraConfig();
        leaderCfg.setToken("tok-lider");
        when(userJiraConfigRepository.findById("lider1")).thenReturn(Optional.of(leaderCfg));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("lider1").isLeadership(true).build()));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                SquadMember.builder().role("Developer").jiraAccountId("a1").displayName("Ana").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok("{\"total\":0,\"issues\":[]}"));
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));

        service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP);

        ArgumentCaptor<com.agilespace.backend.dto.JiraSearchRequest> req = ArgumentCaptor.forClass(com.agilespace.backend.dto.JiraSearchRequest.class);
        verify(jiraService).searchIssues(req.capture());
        assertEquals("tok-lider", req.getValue().getToken());
        verify(userJiraConfigRepository, never()).findById("owner");
    }

    // ---------- V3: feriado, ausência e aviso de risco ----------

    private void leaderSetup(Squad squad) {
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(userJiraConfigRepository.findById("lider1")).thenReturn(Optional.of(cfg));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("lider1").isLeadership(true).build()));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                SquadMember.builder().role("Developer").jiraAccountId("ana").displayName("Ana Lima").build(),
                SquadMember.builder().role("Developer").jiraAccountId("beto").displayName("Beto Souza").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));
    }

    private void planWith(java.time.LocalDate holiday, String absentAccount) {
        var p = com.agilespace.backend.domain.SprintPlan.builder().id("PL1").squadId("SQ1").jiraSprintId("77").sprintName("S")
                .startDate(LocalDate.of(2026, 12, 1)).endDate(LocalDate.of(2026, 12, 15)).build();
        when(planRepository.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(eq("SQ1"), any(), any())).thenReturn(List.of(p));
        when(holidayRepository.findByPlanIdOrderByDayAsc("PL1")).thenReturn(holiday == null ? List.of() : List.of(
                com.agilespace.backend.domain.SprintPlanHoliday.builder().planId("PL1").day(holiday).label("Feriado").build()));
        when(absenceRepository.findByPlanIdOrderByStartDateAsc("PL1")).thenReturn(absentAccount == null ? List.of() : List.of(
                com.agilespace.backend.domain.SprintPlanAbsence.builder().id("a1").planId("PL1").jiraAccountId(absentAccount)
                        .startDate(LocalDate.of(2026, 12, 9)).endDate(LocalDate.of(2026, 12, 9)).reason("Atestado").build()));
    }

    @Test
    @DisplayName("Quem estava ausente no dia aparece como 'ausente', não como 0h; quem lançou continua com as horas")
    void absentPersonShownAsAway() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").jiraDomain("jira.x").build();
        leaderSetup(squad);
        planWith(null, "Ana");
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(issues(wl("beto", "2026-12-09T10:00:00.000-0300", 4 * 3600))));

        var result = service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP);

        assertTrue(result.people().get(0).away()); // Ana
        assertFalse(result.people().get(1).away());
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(any(), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Ana Lima ausente · Beto Souza 4h"), draft.getValue().text());
    }

    @Test
    @DisplayName("Em feriado da squad o aviso de horas não sai e o Jira nem é consultado")
    void holidaySkipsDigest() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").jiraDomain("jira.x").build();
        leaderSetup(squad);
        planWith(LocalDate.of(2026, 12, 9), null);

        assertNull(service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP));
        verifyNoInteractions(jiraService);
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verifyNoInteractions(chatService); // feriado da squad: nada vai ao Google Chat também
    }

    @Test
    @DisplayName("Entrega que depende de uma pessoa só avisa a liderança, com chave de repetição pelo conjunto de entregas")
    void riskAlertNotifiesLeadership() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").activeSprintId("77").build();
        leaderSetup(squad);
        when(snapshotRepository.findBySquadIdAndSprintId("SQ1", "77")).thenReturn(List.of(
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-1").parentKey("P-1").assigneeId("ana")
                        .assigneeName("Ana Lima").statusCategory("doing").remainingSec(6 * 3600L).sprintName("Sprint 5").build(),
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-2").parentKey("P-1").assigneeId("ana")
                        .assigneeName("Ana Lima").statusCategory("todo").remainingSec(6 * 3600L).sprintName("Sprint 5").build()));

        var notified = service.riskAlertForSquad(squad);

        assertEquals(Set.of("lider1"), notified);
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Sprint 5: P-1 (Ana Lima)"), draft.getValue().text());
        assertTrue(draft.getValue().dedupeKey().startsWith("SPRINT_RISK:SQ1:77:"));
        assertEquals("/acompanhamento?squadId=SQ1", draft.getValue().link());
        assertTrue(draft.getValue().text().length() <= 500);
        // e o Google Chat da squad recebe o mesmo aviso, com a mesma chave de repetição
        ArgumentCaptor<String> chat = ArgumentCaptor.forClass(String.class);
        verify(chatService).postRisk(eq("SQ1"), eq(draft.getValue().dedupeKey()), chat.capture());
        assertTrue(chat.getValue().contains("Sprint 5: P-1 (Ana Lima)"), chat.getValue());
    }

    @Test
    @DisplayName("Sem entrega de risco, sem liderança ou sem sprint ativa não há aviso de risco")
    void riskAlertSilentWhenNothingToSay() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").build(); // sem sprint ativa
        assertTrue(service.riskAlertForSquad(squad).isEmpty());
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verifyNoInteractions(chatService);
    }

    @Test
    @DisplayName("A assinatura do aviso muda quando muda o conjunto de entregas ou o responsável")
    void riskSignatureChanges() {
        var a = new com.agilespace.backend.dto.AcompanhamentoDto.RiskView("P-1", "t", "ana", "Ana", 12, 2, 100);
        var b = new com.agilespace.backend.dto.AcompanhamentoDto.RiskView("P-2", "t", "ana", "Ana", 12, 2, 100);
        var a2 = new com.agilespace.backend.dto.AcompanhamentoDto.RiskView("P-1", "t", "beto", "Beto", 12, 2, 100);
        assertEquals(JiraHoursDigestService.riskSignature(List.of(a)), JiraHoursDigestService.riskSignature(List.of(a)));
        assertNotEquals(JiraHoursDigestService.riskSignature(List.of(a)), JiraHoursDigestService.riskSignature(List.of(a, b)));
        assertNotEquals(JiraHoursDigestService.riskSignature(List.of(a)), JiraHoursDigestService.riskSignature(List.of(a2)));
    }

    // ---------- preferências do gestor (V109) e "Enviar agora" ----------

    private Squad squadWithJira() {
        return Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").syncOwnerUserId("owner").jiraDomain("jira.x").build();
    }

    private void jiraReturnsHours() {
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(issues(
                wl("ana", "2026-12-09T10:00:00.000-0300", 6 * 3600))));
    }

    @Test
    @DisplayName("Quem desligou o aviso de horas não recebe no sino, mas o Google Chat da squad continua")
    void hoursOptOutKeepsChat() {
        Squad squad = squadWithJira();
        leaderSetup(squad);
        jiraReturnsHours();
        doReturn(Set.of()).when(prefService).wantingHours(eq("SQ1"), any());

        var result = service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP);

        assertNotNull(result);
        assertEquals(0, result.recipients());
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verify(chatService).postDigest(eq("SQ1"), eq(LocalDate.of(2026, 12, 9)), any());
    }

    @Test
    @DisplayName("Quem desligou o aviso de entregas com dono único não recebe no sino, mas o Chat da squad continua")
    void riskOptOutKeepsChat() {
        Squad squad = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").activeSprintId("77").build();
        leaderSetup(squad);
        when(snapshotRepository.findBySquadIdAndSprintId("SQ1", "77")).thenReturn(List.of(
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-1").parentKey("P-1").assigneeId("ana")
                        .assigneeName("Ana Lima").statusCategory("doing").remainingSec(6 * 3600L).sprintName("Sprint 5").build(),
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-2").parentKey("P-1").assigneeId("ana")
                        .assigneeName("Ana Lima").statusCategory("todo").remainingSec(6 * 3600L).sprintName("Sprint 5").build()));
        doReturn(Set.of()).when(prefService).wantingRisk(eq("SQ1"), any());

        assertTrue(service.riskAlertForSquad(squad).isEmpty());

        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verify(chatService).postRisk(eq("SQ1"), any(), any());
    }

    @Test
    @DisplayName("Quem pediu um aviso só por dia não recebe o da squad: ela vai para a lista do aviso único")
    void consolidatingUserIsHeldBack() {
        Squad squad = squadWithJira();
        leaderSetup(squad);
        jiraReturnsHours();
        doReturn(Set.of("lider1")).when(prefService).consolidating(any());
        java.util.Map<String, List<JiraHoursDigestService.SquadDay>> held = new java.util.LinkedHashMap<>();

        var result = service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP, held);

        assertEquals(0, result.recipients());
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        assertEquals(1, held.get("lider1").size());
        assertEquals("SQ1", held.get("lider1").get(0).squad().getId());
    }

    @Test
    @DisplayName("Aviso único: uma notificação com todas as squads, quem não lançou por squad e chave por pessoa e dia")
    void consolidatedNotice() {
        Squad a = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").build();
        Squad b = Squad.builder().id("SQ2").jiraProjectKey("DDWPRIME").build();
        LocalDate day = LocalDate.of(2026, 12, 9);
        java.util.Map<String, List<JiraHoursDigestService.SquadDay>> held = new java.util.LinkedHashMap<>();
        held.put("lider1", List.of(
                new JiraHoursDigestService.SquadDay(a, day, List.of(new JiraHoursDigestService.PersonHours("Ana Lima", 6))),
                new JiraHoursDigestService.SquadDay(b, day, List.of(
                        new JiraHoursDigestService.PersonHours("Beto Souza", 0),
                        new JiraHoursDigestService.PersonHours("Caio Reis", 0, true),
                        new JiraHoursDigestService.PersonHours("Duda Alves", 3)))));

        service.flushConsolidated(held, day);

        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertEquals("Horas no Jira — 2 squads", draft.getValue().title());
        assertEquals("qua. 09/12 — DDWMISSI: todos lançaram · DDWPRIME: 1 com 0h (Beto Souza)", draft.getValue().text());
        assertEquals("JIRA_HOURS_ALL:lider1:2026-12-09", draft.getValue().dedupeKey());
        assertEquals("/acompanhamento", draft.getValue().link()); // o consolidado cobre várias squads: painel geral
        assertNull(draft.getValue().squadId());
    }

    @Test
    @DisplayName("Aviso único de quem lidera só uma squad sai como o aviso normal dela")
    void consolidatedWithOneSquadIsTheNormalNotice() {
        Squad a = Squad.builder().id("SQ1").jiraProjectKey("DDWMISSI").build();
        LocalDate day = LocalDate.of(2026, 12, 9);
        java.util.Map<String, List<JiraHoursDigestService.SquadDay>> held = new java.util.LinkedHashMap<>();
        held.put("lider1", List.of(new JiraHoursDigestService.SquadDay(a, day,
                List.of(new JiraHoursDigestService.PersonHours("Ana Lima", 6)))));

        service.flushConsolidated(held, day);

        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertEquals("Horas no Jira — DDWMISSI", draft.getValue().title());
        assertEquals("JIRA_HOURS:SQ1:2026-12-09", draft.getValue().dedupeKey());
    }

    @Test
    @DisplayName("Enviar agora: relê o Jira, avisa só quem pediu no sino e manda ao Chat com a hora da atualização")
    void sendNowReadsJiraAndSends() {
        Squad squad = squadWithJira();
        leaderSetup(squad);
        jiraReturnsHours();
        when(chatService.postNow(eq("SQ1"), any())).thenReturn(SquadChatService.Delivery.SENT);

        var r = service.sendNow(squad, "lider1", LocalDate.of(2026, 12, 10), SP);

        assertEquals(JiraHoursDigestService.SendOutcome.SENT, r.outcome());
        assertEquals(LocalDate.of(2026, 12, 9), r.day());
        assertEquals(2, r.people());
        assertEquals(SquadChatService.Delivery.SENT, r.chat());
        assertTrue(r.at().matches("\\d{2}:\\d{2}"), r.at());
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertTrue(draft.getValue().title().startsWith("Horas no Jira — DDWMISSI · atualizado às "), draft.getValue().title());
        assertTrue(draft.getValue().dedupeKey().startsWith("JIRA_HOURS_NOW:SQ1:2026-12-09:"));
        assertEquals("/acompanhamento?squadId=SQ1", draft.getValue().link());
        assertTrue(draft.getValue().text().contains("Ana Lima 6h"), draft.getValue().text());
        ArgumentCaptor<String> chat = ArgumentCaptor.forClass(String.class);
        verify(chatService).postNow(eq("SQ1"), chat.capture());
        assertTrue(chat.getValue().contains(" · atualizado às " + r.at()), chat.getValue());
        verify(chatService, never()).postDigest(any(), any(), any()); // não gasta o controle de "uma vez por dia"
    }

    @Test
    @DisplayName("Enviar agora: feriado da squad, sem token e sem pessoas não enviam nada")
    void sendNowRefusals() {
        Squad squad = squadWithJira();
        leaderSetup(squad);
        planWith(LocalDate.of(2026, 12, 9), null);
        assertEquals(JiraHoursDigestService.SendOutcome.HOLIDAY,
                service.sendNow(squad, "lider1", LocalDate.of(2026, 12, 10), SP).outcome());

        planWith(null, null);
        when(userJiraConfigRepository.findById("lider1")).thenReturn(Optional.empty());
        assertEquals(JiraHoursDigestService.SendOutcome.NO_TOKEN,
                service.sendNow(squad, "lider1", LocalDate.of(2026, 12, 10), SP).outcome());

        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(userJiraConfigRepository.findById("lider1")).thenReturn(Optional.of(cfg));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of());
        jiraReturnsHours();
        assertEquals(JiraHoursDigestService.SendOutcome.NO_PEOPLE,
                service.sendNow(squad, "lider1", LocalDate.of(2026, 12, 10), SP).outcome());

        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verify(chatService, never()).postNow(any(), any());
    }
}
