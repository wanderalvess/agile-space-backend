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

    @Mock SquadWorklogStore store;
    @Mock com.agilespace.backend.repository.SquadWorklogDayRepository dayRepository;
    @Mock com.agilespace.backend.repository.SquadWorklogSyncRepository syncRepository;
    @Mock com.agilespace.backend.repository.SquadIssueSnapshotRepository snapshotRepository;

    JiraHoursDigestService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        SquadHoursService hours = new SquadHoursService(squadRepository, squadMemberRepository, exclusionRepository,
                projectMemberRoleRepository, userJiraConfigRepository, jiraService, store, dayRepository, syncRepository,
                new SquadWorkInsightsService(snapshotRepository), new ObjectMapper(), "America/Sao_Paulo", 30);
        service = new JiraHoursDigestService(squadRepository, squadMemberRepository, exclusionRepository,
                notificationService, hours);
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
                SquadMember.builder().jiraAccountId("w1").displayName("Wanderson Alves").build(),
                SquadMember.builder().jiraAccountId("h1").displayName("Helen Souza").build(),
                SquadMember.builder().jiraAccountId("z1").displayName("Zé Silva").build(),
                SquadMember.builder().jiraAccountId("x1").displayName("Saiu Da Squad").build()));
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
        assertEquals(0.0, result.people().get(2).hours()); // Zé lançou em outro dia
        assertEquals(1, result.recipients());

        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider1")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Helen 6h · Wanderson 3h · Zé 0h"), draft.getValue().text());
        assertEquals("/acompanhamento", draft.getValue().link());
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
                SquadMember.builder().jiraAccountId("anderson").displayName("Anderson Lima").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(issues(
                wl("anderson", "2026-12-14T09:00:00.000-0300", 5 * 3600)))); // segunda 14/12
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));

        var result = service.runForAllSquads(LocalDate.of(2026, 12, 15), SP); // terça 15/12

        assertEquals(1, result.size());
        assertEquals(LocalDate.of(2026, 12, 14), result.get(0).day());
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("guilherme")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Anderson 5h"), draft.getValue().text());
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
                SquadMember.builder().jiraAccountId("a1").displayName("Ana").build()));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok("{\"total\":0,\"issues\":[]}"));
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf(i.getArgument(0)));

        service.digestForSquad(squad, LocalDate.of(2026, 12, 9), SP);

        ArgumentCaptor<com.agilespace.backend.dto.JiraSearchRequest> req = ArgumentCaptor.forClass(com.agilespace.backend.dto.JiraSearchRequest.class);
        verify(jiraService).searchIssues(req.capture());
        assertEquals("tok-lider", req.getValue().getToken());
        verify(userJiraConfigRepository, never()).findById("owner");
    }
}
