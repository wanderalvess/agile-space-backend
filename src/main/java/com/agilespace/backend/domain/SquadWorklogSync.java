package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Estado da última leitura das horas do Jira de uma squad (de quando é o dado e se a última tentativa falhou). Ver V106. */
@Entity
@Table(name = "squad_worklog_sync")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SquadWorklogSync {

    public static final String OK = "OK";
    public static final String ERROR = "ERROR";

    @Id
    @Column(name = "squad_id")
    private String squadId;

    /** Última leitura que deu certo; nulo = nunca leu. */
    @Column(name = "synced_at")
    private LocalDateTime syncedAt;

    @Column(name = "window_from")
    private LocalDate windowFrom;

    @Column(name = "window_to")
    private LocalDate windowTo;

    @Column(name = "last_attempt_at")
    private LocalDateTime lastAttemptAt;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "error", length = 500)
    private String error;
}
