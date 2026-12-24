package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDateTime;

/** Escolha de uma pessoa sobre um tipo de aviso ir ao aparelho (ver V131). Sem linha = padrão do tipo. */
@Entity
@Table(name = "push_preference")
@IdClass(PushPreference.Pk.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PushPreference {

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
