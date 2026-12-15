package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Feriado da squad (V113). {@code recurring}: vale todo ano no mesmo dia e mês; {@code day} guarda o ano de origem. */
@Entity
@Table(name = "squad_holidays")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SquadHoliday {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(name = "day", nullable = false)
    private LocalDate day;

    @Column(name = "label", length = 120)
    private String label;

    @Column(name = "recurring", nullable = false)
    private boolean recurring;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** Dia em que o feriado cai no ano dado (29/02 só em ano bissexto); {@code null} se não cai. */
    public LocalDate occurrenceIn(int year) {
        if (!recurring) return day.getYear() == year ? day : null;
        if (day.getMonthValue() == 2 && day.getDayOfMonth() == 29 && !java.time.Year.isLeap(year)) return null;
        return LocalDate.of(year, day.getMonthValue(), day.getDayOfMonth());
    }
}
