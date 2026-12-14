package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Ajustes de aviso da pessoa que valem para todas as squads dela (ver V109). */
@Entity
@Table(name = "user_acompanhamento_setting")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserAcompanhamentoSetting {

    @Id
    @Column(name = "user_id")
    private String userId;

    /** Um aviso de horas por dia juntando as squads, em vez de um por squad. */
    @Column(name = "consolidate", nullable = false)
    private boolean consolidate;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
