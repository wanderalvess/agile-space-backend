package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Stack e observação que a pessoa escreveu numa issue em que trabalhou ("Meu trabalho no Jira"; ver V122). */
@Entity
@Table(name = "meu_trabalho_nota", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "issue_key"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MeuTrabalhoNota {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "issue_key", nullable = false, length = 40)
    private String issueKey;

    @Column(length = 20)
    private String stack;

    @Column(length = 500)
    private String observacao;

    @Column(name = "atualizado_em")
    private LocalDateTime atualizadoEm;
}
