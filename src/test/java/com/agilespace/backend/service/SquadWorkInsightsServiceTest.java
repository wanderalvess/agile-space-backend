package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.dto.AcompanhamentoDto.RiskView;
import com.agilespace.backend.repository.SquadIssueSnapshotRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class SquadWorkInsightsServiceTest {

    private static SquadIssueSnapshot issue(String key, String parent, String assignee, String status, int estH, int loggedH, int remainingH) {
        return SquadIssueSnapshot.builder().jiraKey(key).parentKey(parent).parentTitle(parent == null ? null : "Entrega " + parent)
                .assigneeId(assignee).assigneeName(assignee == null ? null : assignee.toUpperCase()).statusCategory(status)
                .estimateSec(estH * 3600L).loggedSec(loggedH * 3600L).remainingSec(remainingH * 3600L)
                .sprintName("Sprint 9").syncedAt("2026-12-10T08:00:00Z").build();
    }

    @Test
    @DisplayName("Entregues: soma estimado e lançado só de quem tem estimativa; sem estimativa é contado à parte")
    void doneEstimateVsLogged() {
        var rows = List.of(
                issue("A-1", "P-1", "ana", "done", 4, 6, 0),
                issue("A-2", "P-1", "ana", "done", 4, 3, 0),
                issue("A-3", "P-1", "ana", "done", 0, 5, 0),
                issue("A-4", "P-1", "ana", "doing", 8, 2, 6));
        var ana = SquadWorkInsightsService.compute(rows, null).byAccount().get("ana");

        assertEquals(3, ana.doneIssues());
        assertEquals(8.0, ana.doneEstimateHours());
        assertEquals(9.0, ana.doneLoggedHours());
        assertEquals(1, ana.doneOverEstimate());
        assertEquals(1, ana.doneWithoutEstimate());
        assertEquals(1, ana.openIssues());
        assertEquals(6.0, ana.openRemainingHours());
    }

    @Test
    @DisplayName("A tarefa-pai não entra na conta (já carrega a soma das filhas)")
    void parentsAreNotCountedTwice() {
        var rows = List.of(
                issue("P-1", null, "ana", "done", 12, 12, 0),
                issue("A-1", "P-1", "ana", "done", 6, 6, 0),
                issue("A-2", "P-1", "ana", "done", 6, 6, 0));
        var ana = SquadWorkInsightsService.compute(rows, null).byAccount().get("ana");

        assertEquals(2, ana.doneIssues());
        assertEquals(12.0, ana.doneEstimateHours());
    }

    @Test
    @DisplayName("Entrega com quase todo o trabalho que falta numa pessoa vira aviso; dividida não")
    void soleOwnerRisk() {
        var rows = List.of(
                issue("A-1", "P-1", "ana", "doing", 8, 0, 8),
                issue("A-2", "P-1", "ana", "todo", 8, 0, 8),
                issue("B-1", "P-2", "ana", "doing", 8, 0, 8),
                issue("B-2", "P-2", "beto", "todo", 8, 0, 8));
        var risks = SquadWorkInsightsService.compute(rows, null).risks();

        assertEquals(1, risks.size());
        RiskView r = risks.get(0);
        assertEquals("P-1", r.parentKey());
        assertEquals("ana", r.ownerAccountId());
        assertEquals(16.0, r.remainingHours());
        assertEquals(100, r.ownerSharePercent());
    }

    @Test
    @DisplayName("Pouco trabalho restante, uma tarefa só ou entrega concluída não geram aviso")
    void noRiskWhenSmallOrDone() {
        var rows = List.of(
                issue("A-1", "P-1", "ana", "doing", 2, 0, 2),
                issue("A-2", "P-1", "ana", "todo", 2, 0, 2),
                issue("B-1", "P-2", "ana", "doing", 40, 0, 40),
                issue("C-1", "P-3", "ana", "done", 20, 20, 0),
                issue("C-2", "P-3", "ana", "done", 20, 20, 0));
        assertTrue(SquadWorkInsightsService.compute(rows, null).risks().isEmpty());
    }

    @Test
    @DisplayName("Sem estimativa nenhuma, o aviso conta tarefas abertas (3 ou mais)")
    void riskWithoutEstimatesCountsIssues() {
        var rows = List.of(
                issue("A-1", "P-1", "ana", "doing", 0, 0, 0),
                issue("A-2", "P-1", "ana", "todo", 0, 0, 0),
                issue("A-3", "P-1", "ana", "todo", 0, 0, 0));
        var risks = SquadWorkInsightsService.compute(rows, null).risks();

        assertEquals(1, risks.size());
        assertEquals(0.0, risks.get(0).remainingHours());
        assertEquals(3, risks.get(0).openIssues());
    }

    @Test
    @DisplayName("Sem sprint ativa ou sem tarefas lidas: sem bloco; falha do banco não derruba a tabela de horas")
    void emptyAndFailure() {
        SquadIssueSnapshotRepository repo = mock(SquadIssueSnapshotRepository.class);
        var service = new SquadWorkInsightsService(repo);

        assertNull(service.forSquad(Squad.builder().id("S").build()).sprint());
        verify(repo, never()).findBySquadIdAndSprintId("S", null);

        when(repo.findBySquadIdAndSprintId("S", "7")).thenReturn(List.of());
        assertNull(service.forSquad(Squad.builder().id("S").activeSprintId("7").build()).sprint());

        when(repo.findBySquadIdAndSprintId("S", "8")).thenThrow(new IllegalStateException("db"));
        assertNull(service.forSquad(Squad.builder().id("S").activeSprintId("8").build()).sprint());
    }

    @Test
    @DisplayName("Informa o nome e a hora da leitura da sprint")
    void sprintInfo() {
        var info = SquadWorkInsightsService.compute(List.of(issue("A-1", null, "ana", "done", 1, 1, 0)), null).sprint();
        assertEquals("Sprint 9", info.name());
        assertEquals("2026-12-10T08:00:00Z", info.syncedAt());
    }

    @Test
    @DisplayName("A soma da squad inclui tarefas sem responsável; por pessoa continua só de quem tem dono")
    void squadWorkIncludesUnassigned() {
        var rows = List.of(
                issue("A-1", "P-1", "ana", "done", 4, 4, 0),
                issue("A-2", "P-1", null, "todo", 6, 0, 6));
        var ins = SquadWorkInsightsService.compute(rows, null);

        assertEquals(1, ins.squadWork().doneIssues());
        assertEquals(1, ins.squadWork().openIssues());
        assertEquals(6.0, ins.squadWork().openRemainingHours());
        assertEquals(1, ins.byAccount().size());
        assertNull(SquadWorkInsightsService.compute(List.of(), null).squadWork());
    }

    @Test
    @DisplayName("Andamento: dias úteis passados e restantes, percentuais e capacidade que falta (ausência desconta)")
    void progressNumbers() {
        var work = SquadWorkInsightsService.compute(List.of(
                issue("A-1", "P-1", "ana", "done", 10, 10, 0),
                issue("A-2", "P-1", "ana", "doing", 10, 2, 30)), null).squadWork();
        var today = java.time.LocalDate.of(2026, 12, 10);
        var absent = new SquadCalendarService.Calendar(java.util.Map.of(),
                java.util.Map.of("ana", java.util.Map.of(java.time.LocalDate.of(2026, 12, 11), "Folga")));
        var pr = SquadWorkInsightsService.progress(today, java.time.LocalDate.of(2026, 11, 30), java.time.LocalDate.of(2026, 12, 11), work,
                List.of(new SquadWorkInsightsService.Capacity("ana", 6.0), new SquadWorkInsightsService.Capacity("beto", 8.0),
                        new SquadWorkInsightsService.Capacity("sem", null)), absent);

        assertEquals(10, pr.businessDaysTotal());
        assertEquals(8, pr.businessDaysElapsed());  // 30/11 a 09/12
        assertEquals(2, pr.businessDaysRemaining()); // hoje e amanhã
        assertEquals(80, pr.timeElapsedPercent());
        assertEquals(25, pr.workDonePercent());      // 10 entregues de 10 + 30 restantes
        assertEquals(6.0 + 8.0 + 8.0, pr.remainingCapacityHours()); // ana falta amanhã
    }

    @Test
    @DisplayName("Andamento sem datas do plano só traz o trabalho; sem sprint lida não há andamento")
    void progressWithoutDates() {
        var work = SquadWorkInsightsService.compute(List.of(issue("A-1", "P-1", "ana", "doing", 10, 0, 10)), null).squadWork();
        var pr = SquadWorkInsightsService.progress(java.time.LocalDate.of(2026, 12, 10), null, null, work, List.of(),
                SquadCalendarService.Calendar.empty());

        assertNull(pr.startDate());
        assertNull(pr.businessDaysTotal());
        assertNull(pr.remainingCapacityHours());
        assertEquals(0, pr.workDonePercent());
        assertNull(SquadWorkInsightsService.progress(java.time.LocalDate.of(2026, 12, 10), null, null, null, List.of(),
                SquadCalendarService.Calendar.empty()));
    }
}
