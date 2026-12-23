package com.agilespace.backend.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "squad_daily_snapshots")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
public class SquadDailySnapshot {

    @Id
    @Column(name = "db_id")
    private String dbId; // PK = {squadId}_{date}

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(name = "snapshot_date", nullable = false) // Renomeado de 'date' para evitar colisão com funções SQL
    private String snapshotDate;

    @Column(name = "done_issues")
    private Integer doneIssues;

    @Column(name = "in_progress_issues")
    private Integer inProgressIssues;

    @Column(name = "total_issues")
    private Integer totalIssues;

    @Column(name = "bug_issues")
    private Integer bugIssues;

    @Column(name = "stale_issues")
    private Integer staleIssues;

    @Column(name = "logged_sec")
    private Long loggedSec;

    @Column(name = "synced_at")
    private String syncedAt;

    // V114, cockpit da sprint: a foto do dia em horas (mesma base de estimativa do rollup) e os impedimentos.
    @Column(name = "sprint_id")
    private String sprintId;

    @Column(name = "scope_estimate_sec")
    private Long scopeEstimateSec;

    @Column(name = "done_estimate_sec")
    private Long doneEstimateSec;

    @Column(name = "remaining_sec")
    private Long remainingSec;

    @Column(name = "flagged_issues")
    private Integer flaggedIssues;

    /** true: horas gravadas sem somar história e subtarefas em dobro (V129). Vazio = conta antiga, convertida na leitura. */
    @Column(name = "horas_unicas")
    private Boolean horasUnicas;
}
