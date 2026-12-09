package com.agilespace.backend.domain;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/** Pesquisa/feedback. As perguntas ficam em JSONB (mesma abordagem do Radar de clima). */
@Entity
@Table(name = "surveys")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Survey {

    @Id
    private String id;

    @Column(name = "creator_id", nullable = false)
    private String creatorId;

    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String intro;

    @Column(name = "subject_kind", nullable = false, length = 20)
    private String subjectKind;

    @Column(name = "subject_name")
    private String subjectName;

    @Column(name = "subject_owner")
    private String subjectOwner;

    @Column(nullable = false, length = 20)
    private String identification;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "min_responses", nullable = false)
    private int minResponses;

    @Column(name = "invited_count")
    private Integer invitedCount;

    @Column(name = "closes_at")
    private LocalDateTime closesAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "questions", columnDefinition = "jsonb", nullable = false)
    private JsonNode questions;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "report_viewer_ids", columnDefinition = "jsonb", nullable = false)
    private JsonNode reportViewerIds;
}
