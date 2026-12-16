package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Preferencia de aviso de discrepancias de uma pessoa numa squad (ver V117). Listas guardadas separadas por virgula. */
@Entity
@Table(name = "discrepancia_aviso_pessoal")
@IdClass(DiscrepanciaAvisoPessoal.Pk.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiscrepanciaAvisoPessoal {

    @Id
    @Column(name = "squad_id")
    private String squadId;

    @Id
    @Column(name = "user_id")
    private String userId;

    @Column(nullable = false)
    private boolean ativo;

    @Column(nullable = false, length = 10)
    private String escopo;

    @Column(nullable = false, length = 10)
    private String frequencia;

    @Column(name = "dias_semana", nullable = false, length = 20)
    private String diasSemana;

    @Column(nullable = false, length = 5)
    private String hora;

    @Column(nullable = false, length = 200)
    private String tipos;

    @Column(name = "ultimo_dia_processado")
    private LocalDate ultimoDiaProcessado;

    @Column(name = "ultimo_envio_em")
    private LocalDateTime ultimoEnvioEm;

    @Column(name = "ultimo_resultado", length = 300)
    private String ultimoResultado;

    @Column(name = "configurado_em")
    private LocalDateTime configuradoEm;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Pk implements Serializable {
        private String squadId;
        private String userId;
    }
}
