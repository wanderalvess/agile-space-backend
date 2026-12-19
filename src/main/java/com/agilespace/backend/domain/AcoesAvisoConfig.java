package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Aviso diario das acoes da sprint de uma squad (ver V124). {@code ultimasAcoes}: ids da ultima leitura, um por linha. */
@Entity
@Table(name = "acoes_aviso_config")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AcoesAvisoConfig {

    @Id
    @Column(name = "squad_id")
    private String squadId;

    @Column(nullable = false)
    private boolean ativo;

    @Column(nullable = false, length = 5)
    private String hora;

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

    @Column(name = "ultimas_acoes", columnDefinition = "TEXT")
    private String ultimasAcoes;
}
