package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Um comentário de discrepância postado no Jira: quem pediu, para qual issue e tipo, e quando. */
@Entity
@Table(name = "discrepancia_notificacao")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiscrepanciaNotificacao {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "squad_id", nullable = false, length = 100)
    private String squadId;

    @Column(name = "jira_key", nullable = false, length = 40)
    private String jiraKey;

    @Column(nullable = false, length = 40)
    private String tipo;

    @Column(columnDefinition = "TEXT")
    private String texto;

    @Column(name = "comment_id", length = 60)
    private String commentId;

    @Column(length = 100)
    private String solicitante;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
