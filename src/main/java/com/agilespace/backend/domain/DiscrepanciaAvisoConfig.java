package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Configuracao do aviso automatico de discrepancias de uma squad (ver V116). Listas guardadas separadas por virgula. */
@Entity
@Table(name = "discrepancia_aviso_config")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DiscrepanciaAvisoConfig {

    @Id
    @Column(name = "squad_id")
    private String squadId;

    @Column(nullable = false)
    private boolean ativo;

    @Column(nullable = false, length = 10)
    private String frequencia;

    @Column(name = "dias_semana", nullable = false, length = 20)
    private String diasSemana;

    @Column(nullable = false, length = 5)
    private String hora;

    @Column(nullable = false, length = 200)
    private String tipos;

    @Column(name = "canal_chat", nullable = false)
    private boolean canalChat;

    @Column(name = "canal_sino", nullable = false)
    private boolean canalSino;

    @Column(name = "configurado_por")
    private String configuradoPor;

    @Column(name = "configurado_em")
    private LocalDateTime configuradoEm;

    @Column(name = "ultimo_dia_processado")
    private LocalDate ultimoDiaProcessado;

    @Column(name = "ultimo_envio_em")
    private LocalDateTime ultimoEnvioEm;

    @Column(name = "ultimo_resultado", length = 300)
    private String ultimoResultado;
}
