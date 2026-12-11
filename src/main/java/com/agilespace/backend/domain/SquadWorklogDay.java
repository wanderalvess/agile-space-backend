package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

/**
 * Horas que uma pessoa lançou no Jira, numa tarefa da squad, num dia (data do campo {@code started} do lançamento no
 * fuso do portal). Base do painel Acompanhamento e do aviso diário. Ver V106.
 */
@Entity
@Table(name = "squad_worklog_day")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SquadWorklogDay {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(name = "work_day", nullable = false)
    private LocalDate workDay;

    /** accountId do Jira em minúsculas. */
    @Column(name = "author_id", nullable = false)
    private String authorId;

    @Column(name = "author_name")
    private String authorName;

    @Column(name = "issue_key", nullable = false)
    private String issueKey;

    @Column(name = "issue_type")
    private String issueType;

    @Column(name = "seconds", nullable = false)
    private long seconds;
}
