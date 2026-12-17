package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Receita de massa de dados de uma squad (ver V120). */
@Entity
@Table(name = "massa_receita")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MassaReceita {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(nullable = false, length = 120)
    private String nome;

    @Column(length = 500)
    private String descricao;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String ddl;

    /** JSON com as tabelas (nome, quantidade, regras) e as opções. */
    @Column(nullable = false, columnDefinition = "TEXT")
    private String config;

    @Column(name = "criado_por")
    private String criadoPor;

    @Column(name = "criado_em", nullable = false)
    private LocalDateTime criadoEm;

    @Column(name = "atualizado_por")
    private String atualizadoPor;

    @Column(name = "atualizado_em", nullable = false)
    private LocalDateTime atualizadoEm;
}
