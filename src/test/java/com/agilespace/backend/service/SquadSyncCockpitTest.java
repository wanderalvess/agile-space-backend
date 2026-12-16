package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Cockpit da sprint (V114): Flag, "bloqueado por", transições do changelog, foto diária em horas e fechamento. */
class SquadSyncCockpitTest {

    @Mock private SquadService squadService;
    @Mock private JiraService jiraService;
    @Mock private SquadCapacityService squadCapacityService;
    @Mock private UserJiraConfigRepository userJiraConfigRepository;
    @Mock private SquadCockpitStore cockpitStore;

    private final ObjectMapper mapper = new ObjectMapper();
    private SquadSyncService sync;

    private static final String FIELDS = "[{\"id\":\"summary\",\"name\":\"Summary\",\"custom\":false},"
            + "{\"id\":\"customfield_10021\",\"name\":\"Flagged\",\"custom\":true}]";

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        sync = new SquadSyncService(squadService, jiraService, squadCapacityService, userJiraConfigRepository, mapper, null);
        sync.setCockpitStore(cockpitStore);
    }

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void flagSoContaComListaPreenchidaESemIdFicaDesconhecida() throws Exception {
        assertTrue(SquadSyncService.isFlagged(json("{\"customfield_10021\":[{\"value\":\"Impediment\"}]}"), "customfield_10021"));
        assertFalse(SquadSyncService.isFlagged(json("{\"customfield_10021\":[]}"), "customfield_10021"));
        assertFalse(SquadSyncService.isFlagged(json("{\"customfield_10021\":null}"), "customfield_10021"));
        assertFalse(SquadSyncService.isFlagged(json("{}"), "customfield_10021"));
        assertNull(SquadSyncService.isFlagged(json("{\"customfield_10021\":[{\"value\":\"Impediment\"}]}"), null));
    }

    @Test
    void bloqueadoPorPegaSoBloqueadoresAbertos() throws Exception {
        JsonNode fields = json("{\"issuelinks\":["
                + "{\"type\":{\"name\":\"Blocks\",\"inward\":\"is blocked by\",\"outward\":\"blocks\"},"
                + " \"inwardIssue\":{\"key\":\"FISC-88\",\"fields\":{\"status\":{\"statusCategory\":{\"key\":\"indeterminate\"}}}}},"
                + "{\"type\":{\"name\":\"Blocks\",\"inward\":\"is blocked by\",\"outward\":\"blocks\"},"
                + " \"inwardIssue\":{\"key\":\"FISC-70\",\"fields\":{\"status\":{\"statusCategory\":{\"key\":\"done\"}}}}},"
                + "{\"type\":{\"name\":\"Blocks\",\"inward\":\"is blocked by\",\"outward\":\"blocks\"},"
                + " \"outwardIssue\":{\"key\":\"X-1\",\"fields\":{\"status\":{\"statusCategory\":{\"key\":\"new\"}}}}},"
                + "{\"type\":{\"name\":\"Relates\",\"inward\":\"relates to\",\"outward\":\"relates to\"},"
                + " \"inwardIssue\":{\"key\":\"R-1\",\"fields\":{\"status\":{\"statusCategory\":{\"key\":\"new\"}}}}}]}");
        // Só quem bloqueia ESTE item (inwardIssue de um link de bloqueio) e ainda está aberto.
        assertEquals("FISC-88", SquadSyncService.openBlockers(fields));
        assertNull(SquadSyncService.openBlockers(json("{}")));
    }

    @Test
    void descobreOCampoFlaggedPeloNome() throws Exception {
        assertEquals("customfield_10021", SquadSyncService.findFlaggedFieldId(json(FIELDS)));
        assertEquals("customfield_300", SquadSyncService.findFlaggedFieldId(json("[{\"id\":\"customfield_300\",\"name\":\"Sinalizado\",\"custom\":true}]")));
        assertNull(SquadSyncService.findFlaggedFieldId(json("[{\"id\":\"summary\",\"name\":\"Summary\"}]")));
    }

    @Test
    void campoDoChangelogViraOTipoGuardado() {
        assertEquals("STATUS", SquadCockpitStore.normalizeField("status"));
        assertEquals("SPRINT", SquadCockpitStore.normalizeField("Sprint"));
        assertEquals("FLAGGED", SquadCockpitStore.normalizeField("Flagged"));
        assertNull(SquadCockpitStore.normalizeField("assignee"));
        assertNull(SquadCockpitStore.normalizeField(null));
    }

    @Test
    void contasDaFotoDiaria() {
        List<SquadIssueSnapshot> rows = List.of(
                SquadIssueSnapshot.builder().jiraKey("A").statusCategory("done").estimateSec(3600L).build(),
                SquadIssueSnapshot.builder().jiraKey("B").statusCategory("indeterminate").estimateSec(7200L).flagged(true).build(),
                SquadIssueSnapshot.builder().jiraKey("C").statusCategory("new").estimateSec(1800L).blockedBy("X-1").build(),
                SquadIssueSnapshot.builder().jiraKey("D").statusCategory("done").flagged(true).build());
        assertEquals(3600L, SquadSyncService.doneEstimateSec(rows));
        // D está concluído: flag velha num item fechado não conta como impedimento.
        assertEquals(2, SquadSyncService.impededCount(rows));
    }

    @Test
    void syncCompletoGravaTransicoesFlagEFotoEmHoras() {
        Squad squad = Squad.builder().id("SQ1").name("SQ1").jiraProjectKey("PROJ").syncJql("project = PROJ")
                .defaultDailyCapacityHours(6.0).rankingEnabled(false).build();
        when(squadService.getSquad("SQ1")).thenReturn(Optional.of(squad));
        when(userJiraConfigRepository.findById("u1")).thenReturn(Optional.of(
                UserJiraConfig.builder().userId("u1").domain("jira-cockpit.empresa.com.br").token("tok").build()));
        when(jiraService.getFields(anyString(), anyString())).thenReturn(ResponseEntity.ok(FIELDS));
        String issue = "{\"key\":\"A-1\",\"fields\":{"
                + "\"summary\":\"Homologar PIX\",\"issuetype\":{\"name\":\"Story\"},"
                + "\"status\":{\"name\":\"In Progress\",\"statusCategory\":{\"key\":\"indeterminate\"}},"
                + "\"created\":\"2026-12-01T10:00:00.000-0300\",\"updated\":\"2026-12-10T10:00:00.000-0300\","
                + "\"timeoriginalestimate\":36000,\"timeestimate\":18000,"
                + "\"customfield_10021\":[{\"value\":\"Impediment\"}],"
                + "\"issuelinks\":[{\"type\":{\"name\":\"Blocks\",\"inward\":\"is blocked by\"},"
                + "\"inwardIssue\":{\"key\":\"FISC-88\",\"fields\":{\"status\":{\"statusCategory\":{\"key\":\"new\"}}}}}]},"
                + "\"changelog\":{\"histories\":["
                + "{\"created\":\"2026-12-03T10:00:00.000-0300\",\"items\":[{\"field\":\"status\",\"from\":\"1\",\"fromString\":\"To Do\",\"to\":\"3\",\"toString\":\"In Progress\"}]},"
                + "{\"created\":\"2026-12-10T16:00:00.000-0300\",\"items\":[{\"field\":\"Flagged\",\"fromString\":null,\"toString\":\"Impediment\"},"
                + "{\"field\":\"assignee\",\"fromString\":\"Ana\",\"toString\":\"Rafa\"}]}]}}";
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok("{\"total\":1,\"issues\":[" + issue + "]}"));
        when(squadService.getIssues(eq("SQ1"), any())).thenReturn(List.of());
        when(squadService.getMembers("SQ1")).thenReturn(List.of());
        when(squadService.batchUpsertIssues(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(squadService.saveRollup(any())).thenAnswer(inv -> inv.getArgument(0));
        when(squadService.saveSquad(any())).thenAnswer(inv -> inv.getArgument(0));

        sync.syncSquad("SQ1", "u1", true);

        // Pediu o campo da Flag e os links ao Jira.
        ArgumentCaptor<com.agilespace.backend.dto.JiraSearchRequest> req = ArgumentCaptor.forClass(com.agilespace.backend.dto.JiraSearchRequest.class);
        verify(jiraService, atLeastOnce()).searchIssues(req.capture());
        assertTrue(req.getValue().getFields().contains("customfield_10021"));
        assertTrue(req.getValue().getFields().contains("issuelinks"));

        // Transições: status e Flagged entram; assignee não.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SquadCockpitStore.Transition>> tr = ArgumentCaptor.forClass(List.class);
        verify(cockpitStore).saveTransitions(eq("SQ1"), tr.capture());
        List<SquadCockpitStore.Transition> got = tr.getValue();
        assertEquals(2, got.size());
        assertEquals("STATUS", got.get(0).field());
        assertEquals("In Progress", got.get(0).toDisplay());
        assertEquals(Instant.parse("2026-12-03T13:00:00Z"), got.get(0).changedAt());
        assertEquals("FLAGGED", got.get(1).field());

        // O item foi gravado com a Flag e o bloqueador aberto.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SquadIssueSnapshot>> snaps = ArgumentCaptor.forClass(List.class);
        verify(squadService, atLeastOnce()).batchUpsertIssues(eq("SQ1"), snaps.capture());
        SquadIssueSnapshot a1 = snaps.getAllValues().stream().flatMap(List::stream)
                .filter(s -> "A-1".equals(s.getJiraKey())).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, a1.getFlagged());
        assertEquals("FISC-88", a1.getBlockedBy());

        // A foto do dia tem as horas e conta o impedimento.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SquadDailySnapshot>> daily = ArgumentCaptor.forClass(List.class);
        verify(squadService).batchUpsertDailySnapshots(eq("SQ1"), daily.capture());
        SquadDailySnapshot d = daily.getValue().get(0);
        assertEquals(36000L, d.getScopeEstimateSec());
        assertEquals(0L, d.getDoneEstimateSec());
        assertEquals(18000L, d.getRemainingSec());
        assertEquals(1, d.getFlaggedIssues());
        assertNotNull(d.getSprintId());

        // Sem sprint anterior ativa, não há fechamento a guardar.
        verify(cockpitStore, never()).saveCloseItems(anyString(), anyString(), any(), any());
    }

    @Test
    void falhaAoGravarTransicoesNaoDerrubaOSync() {
        Squad squad = Squad.builder().id("SQ1").name("SQ1").jiraProjectKey("PROJ").syncJql("project = PROJ")
                .defaultDailyCapacityHours(6.0).rankingEnabled(false).build();
        when(squadService.getSquad("SQ1")).thenReturn(Optional.of(squad));
        when(userJiraConfigRepository.findById("u1")).thenReturn(Optional.of(
                UserJiraConfig.builder().userId("u1").domain("jira-falha.empresa.com.br").token("tok").build()));
        when(jiraService.getFields(anyString(), anyString())).thenReturn(ResponseEntity.ok("[]"));
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok("{\"total\":1,\"issues\":[{\"key\":\"A-1\",\"fields\":{"
                + "\"issuetype\":{\"name\":\"Story\"},\"status\":{\"name\":\"To Do\",\"statusCategory\":{\"key\":\"new\"}},"
                + "\"created\":\"2026-12-01T10:00:00.000-0300\",\"updated\":\"2026-12-01T10:00:00.000-0300\"}}]}"));
        when(squadService.getIssues(eq("SQ1"), any())).thenReturn(List.of());
        when(squadService.getMembers("SQ1")).thenReturn(List.of());
        when(squadService.batchUpsertIssues(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(squadService.saveRollup(any())).thenAnswer(inv -> inv.getArgument(0));
        when(squadService.saveSquad(any())).thenAnswer(inv -> inv.getArgument(0));
        when(cockpitStore.saveTransitions(anyString(), any())).thenThrow(new RuntimeException("banco fora"));

        assertDoesNotThrow(() -> sync.syncSquad("SQ1", "u1", true));
        // Sem o campo Flagged na instância, o item fica com a flag desconhecida (null), não "sem flag".
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SquadIssueSnapshot>> snaps = ArgumentCaptor.forClass(List.class);
        verify(squadService, atLeastOnce()).batchUpsertIssues(eq("SQ1"), snaps.capture());
        assertNull(snaps.getAllValues().stream().flatMap(List::stream).findFirst().orElseThrow().getFlagged());
    }

    @Test
    void viradaDeSprintGuardaOQueFicouAberto() {
        Squad squad = Squad.builder().id("SQ1").name("SQ1").jiraProjectKey("PROJ").syncJql("project = PROJ")
                .defaultDailyCapacityHours(6.0).rankingEnabled(false).sprintFieldId("customfield_10020")
                .activeSprintId("41").lastSyncAt("2026-12-14T10:00:00Z").lastFullReconcileAt("2026-12-14T10:00:00Z")
                .schemaVersion(2).build();
        when(squadService.getSquad("SQ1")).thenReturn(Optional.of(squad));
        when(userJiraConfigRepository.findById("u1")).thenReturn(Optional.of(
                UserJiraConfig.builder().userId("u1").domain("jira-virada.empresa.com.br").token("tok").build()));
        when(jiraService.getFields(anyString(), anyString())).thenReturn(ResponseEntity.ok("[]"));
        when(jiraService.searchIssues(any())).thenReturn(ResponseEntity.ok("{\"total\":1,\"issues\":[{\"key\":\"A-1\",\"fields\":{"
                + "\"issuetype\":{\"name\":\"Story\"},\"status\":{\"name\":\"To Do\",\"statusCategory\":{\"key\":\"new\"}},"
                + "\"created\":\"2026-12-01T10:00:00.000-0300\",\"updated\":\"2026-12-15T10:00:00.000-0300\","
                + "\"customfield_10020\":[{\"id\":42,\"name\":\"Sprint 42\",\"state\":\"active\","
                + "\"startDate\":\"2026-12-15T09:00:00.000-0300\",\"endDate\":\"2026-12-26T18:00:00.000-0300\"}]}}]}"));
        List<SquadIssueSnapshot> previous = List.of(
                SquadIssueSnapshot.builder().jiraKey("A-1").sprintId("41").statusCategory("indeterminate").status("In Progress").build());
        when(squadService.getIssues("SQ1", "41")).thenReturn(previous);
        when(squadService.getIssues(eq("SQ1"), argThat(s -> s == null || !"41".equals(s)))).thenReturn(List.of());
        when(squadService.getMembers("SQ1")).thenReturn(List.of());
        when(squadService.batchUpsertIssues(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(squadService.saveRollup(any())).thenAnswer(inv -> inv.getArgument(0));
        when(squadService.saveSquad(any())).thenAnswer(inv -> inv.getArgument(0));
        when(jiraService.getSprint(anyString(), anyString(), anyString())).thenReturn(ResponseEntity.ok(
                "{\"id\":42,\"name\":\"Sprint 42\",\"state\":\"active\",\"startDate\":\"2026-12-15T12:00:00.000Z\",\"endDate\":\"2026-12-26T21:00:00.000Z\"}"));

        sync.syncSquad("SQ1", "u1", true);

        verify(cockpitStore).saveCloseItems(eq("SQ1"), eq("41"), any(), eq(previous));
    }

    @Test
    void syncIncrementalSemNenhumaIssueMudadaMantemASprintAtivaEmVezDeCairEmUnmapped() {
        SquadIssueSnapshot x = SquadIssueSnapshot.builder().jiraKey("A-1").sprintId("42").build();
        assertEquals("53693", SquadSyncService.keepActiveSprintOnEmptyDelta(false, "UNMAPPED", "53693", List.of()));
        // sync completo, ou delta com issues, ou sem sprint gravada: nada muda
        assertEquals("UNMAPPED", SquadSyncService.keepActiveSprintOnEmptyDelta(true, "UNMAPPED", "53693", List.of()));
        assertEquals("UNMAPPED", SquadSyncService.keepActiveSprintOnEmptyDelta(false, "UNMAPPED", "53693", List.of(x)));
        assertEquals("UNMAPPED", SquadSyncService.keepActiveSprintOnEmptyDelta(false, "UNMAPPED", null, List.of()));
        assertEquals("54000", SquadSyncService.keepActiveSprintOnEmptyDelta(false, "54000", "53693", List.of()));
    }

    @Test
    void squadEmUnmappedPedeSyncCompletoMasNaoACadaRodada() {
        Instant now = Instant.parse("2026-12-16T15:00:00Z");
        assertTrue(SquadSyncService.unmappedNeedsFull("UNMAPPED", now.minusSeconds(3600), now));
        assertTrue(SquadSyncService.unmappedNeedsFull("UNMAPPED", null, now));
        assertFalse(SquadSyncService.unmappedNeedsFull("UNMAPPED", now.minusSeconds(120), now));
        assertFalse(SquadSyncService.unmappedNeedsFull("53693", now.minusSeconds(3600), now));
    }
}
