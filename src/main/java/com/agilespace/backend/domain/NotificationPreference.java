package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDateTime;

/** Escolha de uma pessoa sobre um tipo de notificacao (ver V118). Hoje so se grava "desligado". */
@Entity
@Table(name = "notification_preference")
@IdClass(NotificationPreference.Pk.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NotificationPreference {

    @Id
    @Column(name = "user_id")
    private String userId;

    @Id
    @Column(length = 40)
    private String tipo;

    @Column(nullable = false)
    private boolean ativo;

    @Column(name = "atualizado_em")
    private LocalDateTime atualizadoEm;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Pk implements Serializable {
        private String userId;
        private String tipo;
    }
}
