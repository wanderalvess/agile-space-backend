package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Pessoa a quem a liderança de uma squad liberou o Acompanhamento, só para ver (ver V110). */
@Entity
@Table(name = "acompanhamento_designee")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AcompanhamentoDesignee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    /** Quem da liderança liberou. */
    @Column(name = "granted_by", nullable = false)
    private String grantedBy;

    @Column(name = "granted_at", nullable = false)
    private LocalDateTime grantedAt;
}
