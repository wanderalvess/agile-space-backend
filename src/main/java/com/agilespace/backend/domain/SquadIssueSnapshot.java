package com.agilespace.backend.domain;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "squad_issue_snapshots")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonIgnoreProperties(ignoreUnknown = true)
public class SquadIssueSnapshot {

    @Id
    @Column(name = "db_id")
    private String dbId; // PK = {squadId}_{jiraKey}

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @JsonProperty("jiraKey")
    @JsonAlias({"key", "jiraKey", "jira_key"})
    @Column(name = "jira_key", nullable = false)
    private String jiraKey; // ex: PROJ-123 — renomeado de 'key' para evitar colisão SQL

    @JsonProperty("key")
    public String getKey() {
        return jiraKey != null ? jiraKey : "";
    }

    public void setKey(String key) {
        if (key != null && !key.isBlank()) {
            this.jiraKey = key;
        }
    }

    @Column(name = "issue_type")
    private String type;

    @Column(name = "is_bug")
    private Boolean isBug;

    @Column(name = "status")
    private String status;

    @Column(name = "status_category")
    private String statusCategory;

    @Column(name = "sprint_id")
    private String sprintId;

    @Column(name = "sprint_name")
    private String sprintName;

    @Column(name = "assignee_id")
    private String assigneeId;

    @Column(name = "assignee_name")
    private String assigneeName;

    @Column(name = "estimate_sec")
    private Long estimateSec;

    @Column(name = "remaining_sec")
    private Long remainingSec;

    @Column(name = "logged_sec")
    private Long loggedSec;

    @Column(name = "stale_since_days")
    private Integer staleSinceDays;

    @Column(name = "due_date")
    private String dueDate;

    @Column(name = "target_start")
    private String targetStart;

    @Column(name = "target_end")
    private String targetEnd;

    // Posição no array fields.subtasks da issue pai (ordem de rank do Jira) —
    // desempate de ordem de fase quando duas fases caem na mesma data.
    @Column(name = "order_index")
    private Integer orderIndex;

    // true = target_start/target_end vieram de campo de data real do Jira;
    // false/null = caiu no fallback (dueDate, created/updated). Ver
    // squadIssueToPlansTask no frontend.
    @Column(name = "dates_are_inferred")
    private Boolean datesAreInferred;

    // summary do Jira da própria issue (null em linhas sincronizadas antes da V29).
    @Column(name = "title", columnDefinition = "TEXT")
    private String title;

    @Column(name = "parent_key")
    private String parentKey;

    @Column(name = "parent_title")
    private String parentTitle;

    @Column(name = "updated_at_jira")
    private String updatedAtJira;

    // Jira `created` — usado pra taxa de escape de bugs (bug criado dentro da janela da
    // sprint?), não confundir com syncedAt (quando ESTA linha foi sincronizada).
    @Column(name = "created_at_jira")
    private String createdAtJira;

    // Jira `resolutiondate` — só muda uma vez, quando a issue resolve/fecha
    // (diferente de updatedAtJira, que muda a qualquer edição). Usado pro
    // sinal "concluiu atrasado" sem falso-positivo de edição tardia.
    @Column(name = "resolution_date")
    private String resolutionDate;

    @Column(name = "synced_at")
    private String syncedAt;

    // --- Campos de cerimônia (Poker/Planner/Showcase) ---
    // Consolidados aqui em vez de numa tabela work_items separada: esta linha já é a mesma
    // que o sync real do Squad popula (type/status/assignee/estimate vindos do Jira de
    // verdade), então commit/estimativa/decisão de showcase passam a enriquecer o dado real
    // em vez de um casco paralelo nunca sincronizado. Ver plano de unificação Squad Pulse +
    // Fase 1. "ceremonyStatus" é o estágio da cerimônia (backlog/committed/
    // delivered/rejected/carried_over) — nunca confundir com "status", que é o status bruto
    // do Jira (To Do/In Progress/Done).
    @Column(name = "ceremony_status")
    private String ceremonyStatus;

    @Column(name = "points_estimated")
    private Double pointsEstimated;

    @Column(name = "decision_feedback", columnDefinition = "TEXT")
    private String decisionFeedback;

    @Column(name = "decided_at")
    private String decidedAt;

    // --- Sprint Planner (V89) ---
    /** sprint_id das linhas que só existem por causa do backlog do planner (fora de qualquer sprint sincronizada). */
    public static final String PLANNER_BACKLOG_SPRINT_ID = "PLANNER_BACKLOG";

    @Column(name = "issue_type_id")
    private String issueTypeId;

    @Column(name = "status_id")
    private String statusId;

    /** timeoriginalestimate da própria issue (sem aggregate*); estimateSec continua agregado na pai. */
    @Column(name = "own_original_estimate_sec")
    private Long ownOriginalEstimateSec;

    /** timeestimate da própria issue (sem aggregate*). */
    @Column(name = "own_remaining_sec")
    private Long ownRemainingSec;

    /** Flag do Jira (impedimento) ligada no item. Null = ainda não sincronizado com o campo (V114). */
    @Column(name = "flagged")
    private Boolean flagged;

    /** Chaves dos itens ainda abertos que bloqueiam este ("is blocked by"), separadas por vírgula (V114). */
    @Column(name = "blocked_by", columnDefinition = "text")
    private String blockedBy;

    @Builder.Default
    @Column(name = "in_planner_backlog", nullable = false)
    private boolean inPlannerBacklog = false;

    @Column(name = "planner_synced_at")
    private String plannerSyncedAt;
}
