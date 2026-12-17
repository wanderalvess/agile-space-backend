package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.WorkItem;
import com.agilespace.backend.repository.SquadIssueSnapshotRepository;
import com.agilespace.backend.repository.SquadRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Cerimônias (Poker/Planner/Showcase) gravam aqui, mas o dado mora em SquadIssueSnapshot —
 * a mesma linha que o sync real do Squad já popula com type/status/assignee/estimate vindos
 * do Jira — em vez da antiga tabela work_items separada, que nunca era alimentada por um
 * sync de verdade. Os métodos seguem devolvendo WorkItem só como formato de resposta, pra
 * não quebrar o contrato que WorkItemController/frontend já consomem (ver plano de
 * unificação Squad Pulse, Fase 1).
 */
@Service
@RequiredArgsConstructor
public class WorkItemService {

    private final SquadIssueSnapshotRepository issueSnapshotRepository;
    private final SquadRepository squadRepository;

    private SquadIssueSnapshot findOrCreate(String squadId, String jiraKey) {
        return issueSnapshotRepository.findBySquadIdAndJiraKey(squadId, jiraKey)
                .orElseGet(() -> SquadIssueSnapshot.builder()
                        .dbId(squadId + "_" + jiraKey)
                        .squadId(squadId)
                        .jiraKey(jiraKey)
                        .build());
    }

    private WorkItem toWorkItemView(SquadIssueSnapshot s) {
        return WorkItem.builder()
                .id(s.getDbId())
                .squadId(s.getSquadId())
                .sprintId(s.getSprintId())
                .jiraKey(s.getJiraKey())
                .title(s.getTitle() != null && !s.getTitle().isBlank() ? s.getTitle() : s.getJiraKey())
                .type(s.getType())
                .assigneeName(s.getAssigneeName())
                .assigneeId(s.getAssigneeId())
                .pointsEstimated(s.getPointsEstimated())
                .estimateSec(s.getEstimateSec())
                .remainingSec(s.getRemainingSec())
                .loggedSec(s.getLoggedSec())
                .status(s.getCeremonyStatus())
                .decisionFeedback(s.getDecisionFeedback())
                .parentKey(s.getParentKey())
                .parentTitle(s.getParentTitle())
                .build();
    }

    /** Estimativa: vazio limpa; senão um número finito entre 0 e 1000 (NaN/negativo/absurdo viravam dado da sprint). */
    static void requireValidPoints(Double points) {
        if (points == null) return;
        if (points.isNaN() || points.isInfinite() || points < 0 || points > 1000) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Estimativa inválida: use um número entre 0 e 1000.");
        }
    }

    @Transactional
    public void estimateWorkItem(String squadId, String jiraKey, Double pointsEstimated) {
        requireValidPoints(pointsEstimated);
        SquadIssueSnapshot item = findOrCreate(squadId, jiraKey);
        if (item.getCeremonyStatus() == null || item.getCeremonyStatus().isBlank()) {
            item.setCeremonyStatus("backlog");
        }
        item.setPointsEstimated(pointsEstimated);
        issueSnapshotRepository.save(item);
    }

    @Transactional
    public void commitWorkItem(String squadId, String jiraKey, String sprintId) {
        if (sprintId == null || sprintId.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Informe a sprint do compromisso.");
        }
        SquadIssueSnapshot item = findOrCreate(squadId, jiraKey);
        item.setCeremonyStatus("committed");
        item.setSprintId(sprintId);
        issueSnapshotRepository.save(item);
    }

    @Transactional
    public void showcaseDecision(String squadId, String jiraKey, String status, String feedback) {
        if (status == null || !java.util.Set.of("committed", "delivered", "rejected", "carried_over").contains(status)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Status de decisão inválido.");
        }
        SquadIssueSnapshot item = findOrCreate(squadId, jiraKey);
        item.setCeremonyStatus(status);
        item.setDecisionFeedback(feedback);
        item.setDecidedAt(Instant.now().toString());
        issueSnapshotRepository.save(item);
    }

    public List<WorkItem> getBacklogEstimated(String squadId) {
        return issueSnapshotRepository.findBySquadIdAndCeremonyStatus(squadId, "backlog").stream()
                .filter(w -> w.getPointsEstimated() != null && w.getPointsEstimated() > 0)
                .map(this::toWorkItemView)
                .toList();
    }

    public Map<String, Object> getSprintStats(String squadId, String sprintId) {
        List<SquadIssueSnapshot> items;
        if (sprintId == null || sprintId.isBlank() || "active".equalsIgnoreCase(sprintId.trim())) {
            String activeSprint = squadRepository.findById(squadId)
                    .map(com.agilespace.backend.domain.Squad::getActiveSprintId)
                    .filter(s -> s != null && !s.isBlank())
                    .orElse(null);

            if (activeSprint != null) {
                items = issueSnapshotRepository.findBySquadIdAndSprintId(squadId, activeSprint);
            } else {
                items = Collections.emptyList();
            }

            // Squad com sprint ativa conhecida e sem itens nela: zero. Antes caía para "todos os itens não-backlog
            // da squad", de TODAS as sprints, e o painel mostrava esse total como se fosse da sprint.
            // Só squad SEM sprint ativa gravada (nunca sincronizou) usa os itens em jogo, porque não há sprint a separar.
            if (items.isEmpty() && activeSprint == null) {
                items = issueSnapshotRepository.findBySquadId(squadId).stream()
                        .filter(w -> w.getCeremonyStatus() != null && !"backlog".equalsIgnoreCase(w.getCeremonyStatus()))
                        .toList();
            }
        } else {
            items = issueSnapshotRepository.findBySquadIdAndSprintId(squadId, sprintId);
        }

        double velocityReal = 0;
        double previsto = 0;
        int carryOvers = 0;
        double carryOverPontos = 0;
        int concluidosJira = 0;
        int bugs = 0;
        long estimadoSeg = 0;
        long concluidoSeg = 0;

        for (SquadIssueSnapshot item : items) {
            long est = item.getOwnOriginalEstimateSec() != null ? Math.max(0, item.getOwnOriginalEstimateSec()) : 0;
            estimadoSeg += est;
            if ("done".equals(item.getStatusCategory())) concluidoSeg += est;
            double pts = item.getPointsEstimated() != null ? item.getPointsEstimated() : 0;
            previsto += pts;
            if ("delivered".equals(item.getCeremonyStatus())) {
                velocityReal += pts;
            } else if ("carried_over".equals(item.getCeremonyStatus())) {
                carryOvers++;
                carryOverPontos += pts;
            }
            if ("done".equals(item.getStatusCategory())) {
                concluidosJira++;
            }
            if (Boolean.TRUE.equals(item.getIsBug())) {
                bugs++;
            }
        }

        // Os quatro primeiros vêm do estágio da cerimônia (Poker/Planner/Showcase); os quatro últimos, do Jira sincronizado.
        // Campos novos são aditivos (docs/ceremony-radar-retro-api.md, 2.5).
        Map<String, Object> stats = new java.util.LinkedHashMap<>();
        stats.put("velocityReal", velocityReal);
        stats.put("previsto", previsto);
        stats.put("entregue", velocityReal);
        stats.put("carryOvers", carryOvers);
        stats.put("totalItens", items.size());
        stats.put("concluidosJira", concluidosJira);
        stats.put("bugs", bugs);
        stats.put("carryOverPontos", carryOverPontos);
        // Squads que estimam em horas (não em pontos): estimativa original de cada item, toda e a dos concluídos no Jira.
        stats.put("horasEstimadas", Math.round(estimadoSeg / 360.0) / 10.0);
        stats.put("horasConcluidas", Math.round(concluidoSeg / 360.0) / 10.0);
        return stats;
    }

    public List<WorkItem> getAssignedWorkItems(String squadId, String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Collections.emptyList();
        }
        return issueSnapshotRepository.findBySquadIdAndAssigneeIdentifier(squadId, identifier.trim()).stream()
                .map(this::toWorkItemView)
                .toList();
    }

    public List<WorkItem> getWorkItemsBySquadId(String squadId) {
        return issueSnapshotRepository.findBySquadId(squadId).stream()
                .map(this::toWorkItemView)
                .toList();
    }
}
