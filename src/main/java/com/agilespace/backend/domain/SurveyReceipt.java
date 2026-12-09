package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

/** Recibo anti-duplicidade da pesquisa anônima: (pesquisa, hash do token). Nunca referencia a resposta. */
@Entity
@Table(name = "survey_receipts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SurveyReceipt {

    @Id
    private String id;

    @Column(name = "survey_id", nullable = false)
    private String surveyId;
}
