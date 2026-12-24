package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Um navegador em que a pessoa ligou "Receber neste aparelho" (ver V131). O endpoint é segredo: nunca volta pela API. */
@Entity
@Table(name = "push_subscription")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PushSubscription {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false, length = 1000)
    private String endpoint;

    /** Chave pública do navegador (P-256, base64url). */
    @Column(nullable = false, length = 120)
    private String p256dh;

    @Column(nullable = false, length = 40)
    private String auth;

    /** Nome para a pessoa reconhecer: "Chrome no Android". */
    @Column(nullable = false, length = 80)
    private String aparelho;

    @Column(name = "criado_em", nullable = false)
    private LocalDateTime criadoEm;

    @Column(name = "ultimo_envio")
    private LocalDateTime ultimoEnvio;

    @Column(name = "ultimo_erro", length = 200)
    private String ultimoErro;
}
