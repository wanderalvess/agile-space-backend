package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Uma tarefa feita fora do Jira, com identificador próprio da pessoa (MEU-1, MEU-2...; ver V123). */
@Entity
@Table(name = "meu_trabalho_manual", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "numero"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MeuTrabalhoManual {

    public static final String PREFIXO = "MEU-";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false)
    private Integer numero;

    @Column(nullable = false, length = 200)
    private String titulo;

    @Column(nullable = false)
    private LocalDate data;

    @Column(nullable = false, precision = 6, scale = 1)
    private BigDecimal horas;

    @Column(length = 20)
    private String stack;

    @Column(length = 500)
    private String observacao;

    @Column(name = "criado_em")
    private LocalDateTime criadoEm;

    @Column(name = "atualizado_em")
    private LocalDateTime atualizadoEm;

    public String chave() {
        return PREFIXO + numero;
    }
}
