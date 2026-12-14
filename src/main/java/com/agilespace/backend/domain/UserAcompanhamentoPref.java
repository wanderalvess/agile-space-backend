package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * Preferência de aviso de uma pessoa da liderança numa squad (ver V109). Sem linha = tudo ligado.
 */
@Entity
@Table(name = "user_acompanhamento_pref")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserAcompanhamentoPref {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    /** Aviso diário de horas no sino. */
    @Column(name = "hours_digest", nullable = false)
    @Builder.Default
    private boolean hoursDigest = true;

    /** Aviso de entregas que dependem de uma pessoa só. */
    @Column(name = "risk_alert", nullable = false)
    @Builder.Default
    private boolean riskAlert = true;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
