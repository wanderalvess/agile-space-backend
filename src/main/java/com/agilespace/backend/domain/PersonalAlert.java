package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Preferência de um aviso pessoal de uma pessoa (ver V121). Sem linha = desligado. */
@Entity
@Table(name = "personal_alert", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "tipo"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PersonalAlert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false, length = 30)
    private String tipo;

    @Column(nullable = false)
    private boolean ativo;

    @Column(length = 5)
    private String hora;

    @Column(name = "dia_semana")
    private Integer diaSemana;

    @Column(name = "limite_dias")
    private Integer limiteDias;

    @Column(name = "ultimo_dia_processado")
    private LocalDate ultimoDiaProcessado;

    @Column(name = "ultimo_envio_em")
    private LocalDateTime ultimoEnvioEm;

    @Column(name = "ultimo_resultado", length = 300)
    private String ultimoResultado;

    @Column(name = "configurado_em")
    private LocalDateTime configuradoEm;
}
