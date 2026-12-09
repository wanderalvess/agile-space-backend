package com.agilespace.backend.domain;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;

/** Uma resposta. {@code respondentId} é nulo na pesquisa anônima. */
@Entity
@Table(name = "survey_responses")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SurveyResponse {

    @Id
    private String id;

    @Column(name = "survey_id", nullable = false)
    private String surveyId;

    @Column(name = "respondent_id")
    private String respondentId;

    @Column(name = "submitted_day", nullable = false)
    private LocalDate submittedDay;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "answers", columnDefinition = "jsonb", nullable = false)
    private JsonNode answers;
}
