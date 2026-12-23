package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.SquadWorklogSync;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.AcompanhamentoDto;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.repository.SquadWorklogSyncRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.ResponseEntity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("SquadHoursService - horas do Jira por dia (painel Acompanhamento)")
class SquadHoursServiceTest {

    // Quinta 10/12/2026: os 5 dias úteis anteriores são qui 03, sex 04, seg 07, ter 08 e qua 09.
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 9, 0);
    private static final LocalDate WIN_FROM = LocalDate.of(2026, 11, 26);
    private static final LocalDate WIN_TO = LocalDate.of(2026, 12, 9);

    @Mock SquadRepository squadRepository;
    @Mock SquadMemberRepository squadMemberRepository;
    @Mock SquadMemberExclusionRepository exclusionRepository;
    @Mock ProjectMemberRoleRepository projectMemberRoleRepository;
    @Mock UserJiraConfigRepository userJiraConfigRepository;
    @Mock JiraService jiraService;
    @Mock SquadWorklogStore store;
    @Mock SquadWorklogDayRepository dayRepository;
    @Mock SquadWorklogSyncRepository syncRepository;
    @Mock com.agilespace.backend.repository.SquadIssueSnapshotRepository snapshotRepository;
    @Mock com.agilespace.backend.repository.SprintPlanRepository planRepository;
    @Mock com.agilespace.backend.repository.SprintPlanHolidayRepository holidayRepository;
    @Mock com.agilespace.backend.repository.SprintPlanAbsenceRepository absenceRepository;

    SquadHoursService service;
    Squad squad;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new SquadHoursService(squadRepository, squadMemberRepository, exclusionRepository,
                projectMemberRoleRepository, userJiraConfigRepository, jiraService, store, dayRepository, syncRepository,
                new SquadWorkInsightsService(snapshotRepository),
                new SquadCalendarService(planRepository, holidayRepository, absenceRepository),
                new ObjectMapper(), "America/Sao_Paulo", 30);
        squad = Squad.builder().id("SQ1").name("Squad Um").jiraProjectKey("DDWMISSI").jiraDomain("jira.x").build();
        when(squadRepository.findAll()).thenReturn(List.of(squad));
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of());
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                member("zeca", "Zeca Souza", 6.0),
                member("ana", "Ana Lima", null),
                member("beto", "Álvaro Beto", 8.0)));
    }

    private static SquadMember member(String acc, String name, Double cap) {
        return SquadMember.builder().jiraAccountId(acc).displayName(name).capacityHoursPerDay(cap).build();
    }

    private static SquadWorklogDay row(String author, String day, int hours, String issue) {
        return SquadWorklogDay.builder().squadId("SQ1").workDay(LocalDate.parse(day)).authorId(author).authorName(author)
                .issueKey(issue).seconds(hours * 3600L).build();
    }

    private static SquadWorklogDay typed(SquadWorklogDay r, String type) {
        r.setIssueType(type);
        return r;
    }

    private static SquadWorklogSync freshSync() {
        return SquadWorklogSync.builder().squadId("SQ1").status(SquadWorklogSync.OK).syncedAt(NOW.minusMinutes(5))
                .windowFrom(WIN_FROM).windowTo(WIN_TO).lastAttemptAt(NOW.minusMinutes(5)).build();
    }

    // ---------- calendário e regras ----------

    @Test
    @DisplayName("Os dias úteis pulam fim de semana e deixam o dia de hoje de fora")
    void lastBusinessDays() {
        assertEquals(List.of(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 9),
                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 11)),
                SquadHoursService.lastBusinessDays(LocalDate.of(2026, 12, 14), 5)); // segunda: de seg a sex da semana anterior
        assertEquals(LocalDate.of(2026, 12, 9), SquadHoursService.lastBusinessDays(LocalDate.of(2026, 12, 10), 1).get(0));
    }

    @Test
    @DisplayName("Hábito descreve o padrão sem pontuar; lacuna conta 0h seguidos até o último dia")
    void habitAndStreak() {
        assertEquals("DAILY", SquadHoursService.habitOf(List.of(6.0, 7.0, 6.0, 8.0, 6.0)));
        assertEquals("DAILY", SquadHoursService.habitOf(List.of(6.0, 0.0, 6.0, 8.0, 6.0)));
        assertEquals("BATCH", SquadHoursService.habitOf(List.of(0.0, 0.0, 0.0, 0.0, 30.0)));
        assertEquals("IRREGULAR", SquadHoursService.habitOf(List.of(6.0, 0.0, 6.0, 0.0, 6.0)));
        assertEquals("NONE", SquadHoursService.habitOf(List.of(0.0, 0.0, 0.0, 0.0, 0.0)));
        assertEquals("UNKNOWN", SquadHoursService.habitOf(java.util.Arrays.asList(null, null)));
        assertEquals(2, SquadHoursService.zeroStreak(List.of(6.0, 0.0, 6.0, 0.0, 0.0)));
        assertEquals(0, SquadHoursService.zeroStreak(List.of(0.0, 6.0)));
    }

    // ---------- leitura do Jira ----------

    private static String wl(String account, String name, String started, int seconds) {
        return "{\"author\":{\"accountId\":\"" + account + "\",\"displayName\":\"" + name + "\"},\"started\":\"" + started
                + "\",\"timeSpentSeconds\":" + seconds + "}";
    }

    private static String issue(String key, String type, int total, String... worklogs) {
        return "{\"key\":\"" + key + "\",\"fields\":{\"issuetype\":{\"name\":\"" + type + "\"},\"worklog\":{\"total\":" + total
                + ",\"worklogs\":[" + String.join(",", worklogs) + "]}}}";
    }

    @Test
    @DisplayName("Soma por dia, pessoa e tarefa; ignora lançamento fora da janela; lê todos os lançamentos quando a busca trouxe só parte")
    void fetchRowsAggregatesAndReadsTruncatedWorklogs() throws Exception {
        String body = "{\"total\":2,\"issues\":["
                + issue("DDW-1", "Bug", 3,
                        wl("W1", "Wanderson", "2026-12-09T10:00:00.000-0300", 3600),
                        wl("w1", "Wanderson", "2026-12-09T15:00:00.000-0300", 7200),
                        wl("w1", "Wanderson", "2026-11-01T10:00:00.000-0300", 3600)) // fora da janela
                + "," + issue("DDW-2", "Story", 25, wl("h1", "Helen", "2026-12-08T10:00:00.000-0300", 3600))
                + "]}";
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok(body));
        var more = new ObjectMapper().readTree("[" + wl("h1", "Helen", "2026-12-08T10:00:00.000-0300", 3600) + ","
                + wl("h1", "Helen", "2026-12-08T16:00:00.000-0300", 3600) + "]");
        when(jiraService.listWorklogs("jira.x", "tok", "DDW-2")).thenReturn(List.of(more.get(0), more.get(1)));

        var rows = service.fetchRows(new SquadHoursService.Credentials("jira.x", "tok"), "DDWMISSI", WIN_FROM, WIN_TO);

        assertEquals(2, rows.size());
        var w = rows.stream().filter(r -> r.authorId().equals("w1")).findFirst().orElseThrow();
        assertEquals(LocalDate.of(2026, 12, 9), w.day());
        assertEquals(3 * 3600, w.seconds());
        assertEquals("Bug", w.issueType());
        var h = rows.stream().filter(r -> r.authorId().equals("h1")).findFirst().orElseThrow();
        assertEquals(2 * 3600, h.seconds()); // veio da leitura completa, não do trecho da busca
        verify(jiraService).listWorklogs("jira.x", "tok", "DDW-2");
        verify(jiraService, never()).listWorklogs(anyString(), anyString(), eq("DDW-1"));
    }

    private java.util.List<SquadHoursService.WorklogRow> authorRows(String authorJson, java.util.Set<String> rosterIds) throws Exception {
        var node = new ObjectMapper().readTree("{\"started\":\"2026-12-09T10:00:00.000-0300\",\"timeSpentSeconds\":3600,\"author\":" + authorJson + "}");
        java.util.Map<String, SquadHoursService.WorklogRow> acc = new java.util.LinkedHashMap<>();
        service.addWorklogs(List.of(node), "DDW-1", "Bug", WIN_FROM, WIN_TO, acc, rosterIds);
        return new java.util.ArrayList<>(acc.values());
    }

    @Test
    @DisplayName("Jira Server: o autor das horas é gravado com a conta que o roster já usa (usuário ou chave), nunca por nome")
    void authorIsStoredWithTheRosterIdentity() throws Exception {
        String author = "{\"name\":\"wanderson.santos\",\"key\":\"JIRAUSER12345\",\"displayName\":\"Wanderson Alves Santos\"}";
        // roster com o usuário
        assertEquals("wanderson.santos", authorRows(author, java.util.Set.of("wanderson.santos")).get(0).authorId());
        // roster com a chave (como ficou para quem veio sem usuário)
        assertEquals("jirauser12345", authorRows(author, java.util.Set.of("jirauser12345")).get(0).authorId());
        // sem roster: mesma ordem da leitura do time (conta, usuário, chave)
        assertEquals("wanderson.santos", authorRows(author, java.util.Set.of()).get(0).authorId());
        assertEquals("5f2a91c", authorRows("{\"accountId\":\"5f2a91c\",\"name\":\"x\",\"key\":\"JIRAUSER9\"}", java.util.Set.of()).get(0).authorId());
        // o nome de exibição igual ao de alguém do roster não casa nada
        assertEquals("wanderson.santos", authorRows(author, java.util.Set.of("wanderson alves santos")).get(0).authorId());
        // autor sem nenhuma identificação é ignorado
        assertEquals(0, authorRows("{\"displayName\":\"Sem id\"}", java.util.Set.of()).size());
    }

    @Test
    @DisplayName("Falha do Jira registra a falha, preserva o dado antigo e relança")
    void refreshFailureIsRecorded() {
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.status(401).body("{}"));
        assertThrows(IllegalStateException.class,
                () -> service.refreshSquad(squad, new SquadHoursService.Credentials("jira.x", "tok"), WIN_FROM, WIN_TO));
        verify(store).markFailure(eq("SQ1"), any(), anyString());
        verify(store, never()).replaceWindow(any(), any(), any(), any(), any());
    }

    // ---------- visão do gestor ----------

    @Test
    @DisplayName("Dado fresco: não chama o Jira; pessoas em ordem alfabética, 0h de verdade, capacidade e quem está fora do cadastro")
    void overviewFromFreshData() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(
                row("zeca", "2026-12-09", 6, "DDW-1"), row("zeca", "2026-12-08", 6, "DDW-1"),
                row("ana", "2026-12-09", 3, "DDW-2"), row("ana", "2026-12-09", 2, "DDW-3"),
                row("estranho", "2026-12-09", 4, "DDW-2"), // não está no cadastro
                row("ana", "2026-11-26", 9, "DDW-9")));    // fora dos 5 dias pedidos

        AcompanhamentoDto dto = service.overview(List.of("SQ1"), "lider", 5, NOW);

        verifyNoInteractions(jiraService);
        assertEquals(List.of("2026-12-03", "2026-12-04", "2026-12-07", "2026-12-08", "2026-12-09"), dto.days());
        var sq = dto.squads().get(0);
        assertEquals("OK", sq.status());
        assertEquals(List.of("Álvaro Beto", "Ana Lima", "Zeca Souza"), sq.people().stream().map(p -> p.name()).toList());
        var ana = sq.people().get(1);
        assertEquals(List.of(0.0, 0.0, 0.0, 0.0, 5.0), ana.hours());
        assertEquals(5.0, ana.total());
        assertNull(ana.capacityHoursPerDay());
        assertEquals("BATCH", ana.habit());
        var zeca = sq.people().get(2);
        assertEquals(6.0, zeca.capacityHoursPerDay());
        assertEquals(0, zeca.zeroStreak());
        var beto = sq.people().get(0);
        assertEquals(5, beto.zeroStreak());
        assertEquals("NONE", beto.habit());
        assertNull(sq.outsiders()); // quem não é do time não aparece, nem nas horas por tipo
        assertEquals(26.0, sq.byType().stream().mapToDouble(x -> x.hours()).sum());
    }

    @Test
    @DisplayName("PL, PO, SME e Agile Master não aparecem no painel (não lançam horas); os demais saem com o papel")
    void rolesThatDoNotLogHoursAreLeftOut() {
        SquadMember pl = member("pl1", "Paula PL", null); pl.setRole("People Lead");
        SquadMember po = member("po1", "Paulo PO", null); po.setRole("product owner");
        SquadMember sme = member("sme1", "Sonia SME", null); sme.setRole("SME");
        SquadMember am = member("am1", "Ari AM", null); am.setRole("Agile Master");
        SquadMember dev = member("dev1", "Davi Dev", null); dev.setRole("Desenvolvedor");
        SquadMember semPapel = member("sp1", "Sem Papel", null);
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(pl, po, sme, am, dev, semPapel));
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertEquals(List.of("Davi Dev", "Sem Papel"), sq.people().stream().map(p -> p.name()).toList());
        assertEquals(List.of("Developer", "Sem papel definido"), sq.people().stream().map(p -> p.role()).toList());
    }

    @Test
    @DisplayName("Atualizar força nova leitura do Jira só depois do intervalo mínimo; leitura de 5 min atrás é relida, a de 1 min não")
    void forcedRefreshRespectsCooldown() {
        SquadWorklogSync fiveMin = freshSync();
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(fiveMin));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());

        service.overview(List.of("SQ1"), "lider", 5, NOW, false);   // normal: 5 min < TTL, não consulta quem tem token
        verifyNoInteractions(userJiraConfigRepository);

        service.overview(List.of("SQ1"), "lider", 5, NOW, true);    // forçado: 5 min > 2 min, tenta ler o Jira
        verify(userJiraConfigRepository, atLeastOnce()).findById("lider");

        clearInvocations(userJiraConfigRepository);
        fiveMin.setSyncedAt(NOW.minusMinutes(1));
        service.overview(List.of("SQ1"), "lider", 5, NOW, true);    // forçado, mas leitura de 1 min atrás: reaproveita
        verifyNoInteractions(userJiraConfigRepository);
    }

    @Test
    @DisplayName("Quem foi excluído do time não conta nem como fora do cadastro")
    void excludedAreIgnored() {
        when(exclusionRepository.findBySquadId("SQ1")).thenReturn(List.of(SquadMemberExclusion.builder().jiraAccountId("saiu").build()));
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(row("saiu", "2026-12-09", 8, "DDW-1")));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertNull(sq.outsiders());
    }

    @Test
    @DisplayName("Sem token e sem dado: status NO_TOKEN e horas nulas, nunca 0h")
    void noTokenNoDataIsUnknownNotZero() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("lider").isLeadership(true).build()));
        when(userJiraConfigRepository.findById(anyString())).thenReturn(Optional.empty());

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertEquals("NO_TOKEN", sq.status());
        assertNull(sq.asOf());
        assertEquals(5, sq.people().get(0).hours().size());
        assertTrue(sq.people().stream().allMatch(p -> p.hours().stream().allMatch(java.util.Objects::isNull)));
        assertTrue(sq.people().stream().allMatch(p -> "UNKNOWN".equals(p.habit())));
        verifyNoInteractions(jiraService);
    }

    @Test
    @DisplayName("Jira falha com dado antigo: STALE, mostra o último dado e a hora dele")
    void staleKeepsOldData() {
        SquadWorklogSync old = SquadWorklogSync.builder().squadId("SQ1").status(SquadWorklogSync.OK)
                .syncedAt(NOW.minusHours(5)).windowFrom(WIN_FROM).windowTo(WIN_TO).build();
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(old));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of(
                ProjectMemberRole.builder().userId("lider").isLeadership(true).build()));
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setToken("tok");
        when(userJiraConfigRepository.findById("lider")).thenReturn(Optional.of(cfg));
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.status(500).body("{}"));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(row("zeca", "2026-12-09", 6, "DDW-1")));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertEquals("STALE", sq.status());
        assertNotNull(sq.asOf());
        assertNotNull(sq.message());
        assertEquals(6.0, sq.people().get(2).hours().get(4));
    }

    @Test
    @DisplayName("Dia fora da janela da última leitura fica nulo, não 0h")
    void daysOutsideCoverageAreUnknown() {
        SquadWorklogSync old = SquadWorklogSync.builder().squadId("SQ1").status(SquadWorklogSync.OK)
                .syncedAt(NOW.minusHours(30)).windowFrom(WIN_FROM.minusDays(1)).windowTo(LocalDate.of(2026, 12, 8)).build();
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(old));
        when(projectMemberRoleRepository.findByProjectId("DDWMISSI")).thenReturn(List.of());
        when(userJiraConfigRepository.findById(anyString())).thenReturn(Optional.empty());
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());

        var ana = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0).people().get(1);

        assertEquals(0.0, ana.hours().get(3));
        assertNull(ana.hours().get(4)); // 09/12 ainda não foi lido
    }

    @Test
    @DisplayName("Squad que o chamador não lidera não aparece; sem projeto do Jira avisa; id repetido não duplica")
    void onlyRequestedSquads() {
        Squad noJira = Squad.builder().id("SQ2").name("Sem Jira").build();
        when(squadRepository.findAll()).thenReturn(List.of(squad, noJira, Squad.builder().id("SQ3").name("Outra").jiraProjectKey("OUT").build()));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ2")).thenReturn(List.of());
        when(exclusionRepository.findBySquadId("SQ2")).thenReturn(List.of());
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());

        var dto = service.overview(List.of("SQ1", "sq2", "SQ1"), "lider", 5, NOW);

        assertEquals(List.of("SQ2", "SQ1"), dto.squads().stream().map(s -> s.squadId()).toList()); // Sem Jira < Squad Um
        assertEquals("NO_JIRA", dto.squads().get(0).status());
        verify(syncRepository, never()).findById("SQ3");
    }

    @Test
    @DisplayName("Lista vazia de squads: resposta vazia, sem consultar nada")
    void emptyWhenNoLeadership() {
        var dto = service.overview(Set.of(), "ninguem", 5, NOW);
        assertTrue(dto.squads().isEmpty());
        verifyNoInteractions(jiraService, dayRepository);
    }

    @Test
    @DisplayName("O token de quem abriu a tela vem primeiro; depois a liderança; quem sincroniza por último")
    void credentialsOrder() {
        Squad s = Squad.builder().id("SQ1").jiraProjectKey("K").syncOwnerUserId("owner").jiraDomain("jira.x").build();
        UserJiraConfig callerCfg = new UserJiraConfig();
        callerCfg.setToken("tok-caller");
        UserJiraConfig leaderCfg = new UserJiraConfig();
        leaderCfg.setToken("tok-lider");
        when(userJiraConfigRepository.findById("caller")).thenReturn(Optional.of(callerCfg));
        when(userJiraConfigRepository.findById("lider")).thenReturn(Optional.of(leaderCfg));

        assertEquals("tok-caller", service.credentialsFor(s, Set.of("lider"), "caller").token());
        assertEquals("tok-lider", service.credentialsFor(s, Set.of("lider"), null).token());
        verify(userJiraConfigRepository, never()).findById("owner");
        assertNull(service.credentialsFor(s, Set.of(), "ninguem"));
    }

    @Test
    @DisplayName("Esforço por tipo: soma por tipo, maior primeiro, tipo ausente vira 'Sem tipo' e cada pessoa vê o seu")
    void effortByType() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(
                typed(row("ana", "2026-12-08", 2, "DDW-1"), "Bug"),
                typed(row("ana", "2026-12-09", 3, "DDW-2"), "Subtarefa"),
                typed(row("ana", "2026-12-09", 1, "DDW-3"), null),
                typed(row("zeca", "2026-12-09", 4, "DDW-4"), "Bug")));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);
        var ana = sq.people().stream().filter(p -> "ana".equals(p.accountId())).findFirst().orElseThrow();

        assertEquals(List.of("Subtarefa", "Bug", "Sem tipo"), ana.byType().stream().map(t -> t.type()).toList());
        assertEquals(3.0, ana.byType().get(0).hours());
        assertEquals("Bug", sq.byType().get(0).type());
        assertEquals(6.0, sq.byType().get(0).hours());
    }

    @Test
    @DisplayName("Sprint, estimado x lançado e aviso de entrega com dono único chegam na resposta; sem sprint o bloco some")
    void sprintInsightsInOverview() {
        squad.setActiveSprintId("77");
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());
        when(snapshotRepository.findBySquadIdAndSprintId("SQ1", "77")).thenReturn(List.of(
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-1").parentKey("P-1").parentTitle("Entrega")
                        .assigneeId("Ana").assigneeName("Ana Lima").statusCategory("doing").remainingSec(6 * 3600L).sprintName("Sprint 5").build(),
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-2").parentKey("P-1").parentTitle("Entrega")
                        .assigneeId("ana").assigneeName("Ana Lima").statusCategory("todo").remainingSec(6 * 3600L).sprintName("Sprint 5").build()));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);
        var ana = sq.people().stream().filter(p -> "ana".equals(p.accountId())).findFirst().orElseThrow();

        assertEquals("Sprint 5", sq.sprint().name());
        assertEquals(2, ana.sprint().openIssues());
        assertEquals(12.0, ana.sprint().openRemainingHours());
        assertEquals(List.of("P-1"), ana.soleOwnerOf());
        assertEquals(1, sq.risks().size());
        var zeca = sq.people().stream().filter(p -> "zeca".equals(p.accountId())).findFirst().orElseThrow();
        assertNull(zeca.sprint());
        assertTrue(zeca.soleOwnerOf().isEmpty());

        squad.setActiveSprintId(null);
        assertNull(service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0).sprint());
    }

    // ---------- V3: feriados, ausências, tendência e andamento ----------

    private static com.agilespace.backend.domain.SprintPlan plan(String id, String start, String end, String sprintId) {
        return com.agilespace.backend.domain.SprintPlan.builder().id(id).squadId("SQ1").jiraSprintId(sprintId)
                .sprintName("Sprint 5").startDate(LocalDate.parse(start)).endDate(LocalDate.parse(end)).build();
    }

    @Test
    @DisplayName("Dia de feriado ou ausência com 0h não conta como falta de lançamento (sequência e hábito)")
    void habitAndStreakIgnoreOffDays() {
        var off = AcompanhamentoDto.DayMark.absence("Férias", "x");
        var marks = java.util.Arrays.asList(null, null, null, off, off);
        // 6h, 6h, 6h, ausente, ausente: sem as marcas teria 2 dias zerados seguidos
        assertEquals(2, SquadHoursService.zeroStreak(List.of(6.0, 6.0, 6.0, 0.0, 0.0)));
        assertEquals(0, SquadHoursService.zeroStreak(List.of(6.0, 6.0, 6.0, 0.0, 0.0), marks));
        assertEquals("DAILY", SquadHoursService.habitOf(List.of(6.0, 6.0, 6.0, 0.0, 0.0), marks));
        // ausente, mas lançou: o dia continua contando como lançamento
        assertEquals("DAILY", SquadHoursService.habitOf(List.of(6.0, 6.0, 6.0, 0.0, 2.0), marks));
        // dia sem marca com 0h continua sendo lacuna, mesmo depois de dias ausentes
        assertEquals(1, SquadHoursService.zeroStreak(List.of(6.0, 6.0, 0.0, 0.0, 0.0), java.util.Arrays.asList(null, null, null, off, off)));
        // período todo marcado
        assertEquals("AWAY", SquadHoursService.habitOf(List.of(0.0, 0.0), java.util.Arrays.asList(off, off)));
        // sem leitura continua UNKNOWN, mesmo com marcas
        assertEquals("UNKNOWN", SquadHoursService.habitOf(java.util.Arrays.asList(null, null), java.util.Arrays.asList(off, off)));
    }

    @Test
    @DisplayName("Ausência e feriado do Sprint Planner marcam os dias na resposta e tiram o falso zero")
    void absencesAndHolidaysInOverview() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(
                row("zeca", "2026-12-03", 6, "A-1"), row("zeca", "2026-12-04", 6, "A-1"), row("zeca", "2026-12-07", 6, "A-1"),
                row("zeca", "2026-12-08", 6, "A-1"), row("zeca", "2026-12-09", 6, "A-1"),
                row("ana", "2026-12-03", 6, "A-1"), row("ana", "2026-12-04", 6, "A-1")));
        var p = plan("PL1", "2026-11-23", "2026-12-11", "77");
        when(planRepository.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(eq("SQ1"), any(), any())).thenReturn(List.of(p));
        when(holidayRepository.findByPlanIdOrderByDayAsc("PL1")).thenReturn(List.of(
                com.agilespace.backend.domain.SprintPlanHoliday.builder().planId("PL1").day(LocalDate.of(2026, 12, 8)).label("Dia da Padroeira").build()));
        when(absenceRepository.findByPlanIdOrderByStartDateAsc("PL1")).thenReturn(List.of(
                com.agilespace.backend.domain.SprintPlanAbsence.builder().id("a1").planId("PL1").jiraAccountId("Ana")
                        .startDate(LocalDate.of(2026, 12, 7)).endDate(LocalDate.of(2026, 12, 9)).reason("Férias").build()));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);
        var ana = sq.people().stream().filter(x -> "ana".equals(x.accountId())).findFirst().orElseThrow();
        var zeca = sq.people().stream().filter(x -> "zeca".equals(x.accountId())).findFirst().orElseThrow();

        // dias: 03, 04, 07, 08, 09
        assertEquals(5, ana.marks().size());
        assertNull(ana.marks().get(0));
        assertEquals("ABSENCE", ana.marks().get(2).kind());
        assertEquals("Férias", ana.marks().get(2).label());
        assertEquals("HOLIDAY", ana.marks().get(3).kind()); // feriado vale para todos e vem antes da ausência
        assertEquals("ABSENCE", ana.marks().get(4).kind());
        assertEquals(0, ana.zeroStreak());
        assertEquals("DAILY", ana.habit());
        assertEquals("HOLIDAY", zeca.marks().get(3).kind());
        assertEquals(1, sq.holidays().size());
        assertEquals("2026-12-08", sq.holidays().get(0).day());
        assertEquals("Dia da Padroeira", sq.holidays().get(0).label());
    }

    @Test
    @DisplayName("Sem Sprint Planner na squad o calendário vem vazio e nada muda")
    void noCalendarMeansNoMarks() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(row("ana", "2026-12-03", 6, "A-1")));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertTrue(sq.holidays().isEmpty());
        assertTrue(sq.people().get(0).marks().isEmpty());
        assertNull(sq.progress());
    }

    @Test
    @DisplayName("Falha ao ler o calendário não derruba a tabela de horas")
    void calendarFailureKeepsTable() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());
        when(planRepository.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(any(), any(), any()))
                .thenThrow(new IllegalStateException("banco fora"));

        var sq = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0);

        assertEquals("OK", sq.status());
        assertEquals(3, sq.people().size());
    }

    @Test
    @DisplayName("Tendência compara os 5 dias úteis mais recentes com os 5 anteriores, só da squad, sem ausências no esperado")
    void trendCurrentVsPrevious() {
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        // atual (03,04,07,08,09): ana lança 2 dias (12h); zeca 5 dias (30h). anterior (26,27,30,01,02): ana 1 dia (4h).
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of(
                row("ana", "2026-12-03", 6, "A-1"), row("ana", "2026-12-04", 6, "A-1"),
                row("zeca", "2026-12-03", 6, "A-1"), row("zeca", "2026-12-04", 6, "A-1"), row("zeca", "2026-12-07", 6, "A-1"),
                row("zeca", "2026-12-08", 6, "A-1"), row("zeca", "2026-12-09", 6, "A-1"),
                row("ana", "2026-11-26", 4, "A-1"),
                row("outro", "2026-12-03", 9, "A-1"))); // fora do cadastro: não entra na tendência

        var t = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0).trend();

        assertEquals("2026-12-03", t.currentFrom());
        assertEquals("2026-12-09", t.currentTo());
        assertEquals("2026-11-26", t.previousFrom());
        assertEquals("2026-12-02", t.previousTo());
        assertEquals(42.0, t.currentHours());
        assertEquals(4.0, t.previousHours());
        // 3 pessoas x 5 dias = 15 dias esperados; atuais com lançamento: ana 2 + zeca 5 = 7; anteriores: 1
        assertEquals(47, t.currentLoggedDaysPercent());
        assertEquals(7, t.previousLoggedDaysPercent());
    }

    @Test
    @DisplayName("Tendência não conta dia de ausência como dia esperado e some se a leitura não cobre os 10 dias")
    void trendSkipsOffDaysAndNeedsCoverage() {
        var roster = List.of(member("ana", "Ana", null));
        var window = SquadHoursService.lastBusinessDays(LocalDate.of(2026, 12, 10), 10);
        var cal = new SquadCalendarService.Calendar(java.util.Map.of(),
                java.util.Map.of("ana", java.util.Map.of(LocalDate.of(2026, 12, 7), "", LocalDate.of(2026, 12, 8), "")));
        var rows = List.of(row("ana", "2026-12-03", 6, "A"), row("ana", "2026-12-04", 6, "A"), row("ana", "2026-12-09", 6, "A"));

        var t = SquadHoursService.trendOf(roster, rows, window, cal, WIN_FROM, WIN_TO);
        assertEquals(100, t.currentLoggedDaysPercent()); // 3 de 3 dias esperados (07 e 08 estão ausentes)
        assertEquals(0, t.previousLoggedDaysPercent()); // sem lançamento antes: 0% (havia dias esperados)

        assertNull(SquadHoursService.trendOf(roster, rows, window, cal, LocalDate.of(2026, 12, 1), WIN_TO)); // não cobre o período anterior
        assertNull(SquadHoursService.trendOf(roster, rows, window.subList(0, 7), cal, WIN_FROM, WIN_TO));
    }

    @Test
    @DisplayName("Andamento da sprint: dias úteis, trabalho entregue, capacidade restante e feriado fora da conta")
    void sprintProgressInOverview() {
        squad.setActiveSprintId("77");
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(List.of());
        when(snapshotRepository.findBySquadIdAndSprintId("SQ1", "77")).thenReturn(List.of(
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-1").assigneeId("ana").statusCategory("done")
                        .estimateSec(10 * 3600L).loggedSec(8 * 3600L).sprintName("Sprint 5").build(),
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-2").assigneeId("zeca").statusCategory("doing")
                        .estimateSec(10 * 3600L).remainingSec(10 * 3600L).sprintName("Sprint 5").build(),
                com.agilespace.backend.domain.SquadIssueSnapshot.builder().jiraKey("X-3").assigneeId(null).statusCategory("todo")
                        .estimateSec(5 * 3600L).remainingSec(5 * 3600L).sprintName("Sprint 5").build()));
        // sprint de 30/11 (seg) a 11/12 (sex): 10 dias úteis; feriado em 08/12 tira um.
        var p = plan("PL1", "2026-11-30", "2026-12-11", "77");
        when(planRepository.findFirstBySquadIdAndJiraSprintIdOrderByStartDateDesc("SQ1", "77")).thenReturn(Optional.of(p));
        when(planRepository.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(eq("SQ1"), any(), any())).thenReturn(List.of(p));
        when(holidayRepository.findByPlanIdOrderByDayAsc("PL1")).thenReturn(List.of(
                com.agilespace.backend.domain.SprintPlanHoliday.builder().planId("PL1").day(LocalDate.of(2026, 12, 8)).label("Feriado").build()));

        var pr = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0).progress();

        assertEquals("2026-11-30", pr.startDate());
        assertEquals(9, pr.businessDaysTotal());
        assertEquals(7, pr.businessDaysElapsed());   // 30/11, 01, 02, 03, 04, 07, 09 (08 é feriado; hoje 10 ainda não fechou)
        assertEquals(2, pr.businessDaysRemaining()); // 10 (hoje) e 11
        assertEquals(78, pr.timeElapsedPercent());
        assertEquals(40, pr.workDonePercent());      // 10 de (10 + 15 restantes)
        assertEquals(1, pr.work().doneIssues());
        assertEquals(2, pr.work().openIssues());     // inclui a tarefa sem responsável
        // capacidade de quem tem: zeca 6h + álvaro 8h, x 2 dias = 28; ana sem capacidade fica de fora
        assertEquals(28.0, pr.remainingCapacityHours());
    }

    @Test
    @DisplayName("Quem está com capacidade 0 (fora da sprint) não derruba a tendência nem aparece com dias sem lançar")
    void zeroCapacityIsNotMissingHours() {
        var roster = List.of(member("ana", "Ana", 6.0), member("fora", "Fora", 0.0));
        var window = SquadHoursService.lastBusinessDays(LocalDate.of(2026, 12, 10), 10);
        var rows = new java.util.ArrayList<SquadWorklogDay>();
        for (LocalDate d : window) rows.add(row("ana", d.toString(), 6, "A"));
        var t = SquadHoursService.trendOf(roster, rows, window, SquadCalendarService.Calendar.empty(), WIN_FROM, WIN_TO);
        assertEquals(100, t.currentLoggedDaysPercent());

        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(roster);
        when(syncRepository.findById("SQ1")).thenReturn(Optional.of(freshSync()));
        when(dayRepository.findBySquadIdAndWorkDayBetween(eq("SQ1"), any(), any())).thenReturn(rows);
        var fora = service.overview(List.of("SQ1"), "lider", 5, NOW).squads().get(0).people().stream().filter(p -> "Fora".equals(p.name())).findFirst().orElseThrow();
        assertEquals("AWAY", fora.habit());
        assertEquals(0, fora.zeroStreak());
    }
}
