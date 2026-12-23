package com.agilespace.backend.service;

import com.agilespace.backend.domain.SprintPlan;
import com.agilespace.backend.domain.SprintPlanAbsence;
import com.agilespace.backend.domain.SprintPlanHoliday;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.SprintPlanAbsenceRepository;
import com.agilespace.backend.repository.SprintPlanHolidayRepository;
import com.agilespace.backend.repository.SprintPlanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SquadCalendarService - feriados e ausências vindos do Sprint Planner")
class SquadCalendarServiceTest {

    SprintPlanRepository plans = mock(SprintPlanRepository.class);
    SprintPlanHolidayRepository holidays = mock(SprintPlanHolidayRepository.class);
    SprintPlanAbsenceRepository absences = mock(SprintPlanAbsenceRepository.class);
    SquadCalendarService service;

    @BeforeEach
    void setup() {
        service = new SquadCalendarService(plans, holidays, absences);
    }

    private static SprintPlan plan(String id) {
        return SprintPlan.builder().id(id).squadId("SQ1").jiraSprintId("77").sprintName("S")
                .startDate(LocalDate.of(2026, 11, 30)).endDate(LocalDate.of(2026, 12, 11)).build();
    }

    private static SprintPlanAbsence absence(String account, String from, String to, BigDecimal hours, String reason) {
        return SprintPlanAbsence.builder().id("a").planId("P1").jiraAccountId(account).startDate(LocalDate.parse(from))
                .endDate(LocalDate.parse(to)).hoursPerDay(hours).reason(reason).build();
    }

    @Test
    @DisplayName("Ausência de dia inteiro vira um dia por dia, cortada na janela pedida; conta em minúsculo")
    void absenceExpandsInsideWindow() {
        when(plans.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual("SQ1", LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 3)))
                .thenReturn(List.of(plan("P1")));
        when(holidays.findByPlanIdOrderByDayAsc("P1")).thenReturn(List.of(
                SprintPlanHoliday.builder().planId("P1").day(LocalDate.of(2026, 12, 8)).label(" Padroeira ").build(),
                SprintPlanHoliday.builder().planId("P1").day(LocalDate.of(2026, 11, 30)).label("Fora da janela").build()));
        when(absences.findByPlanIdOrderByStartDateAsc("P1")).thenReturn(List.of(
                absence("Ana", "2026-12-01", "2026-12-04", null, "Férias")));

        var cal = service.forSquad("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9));

        assertTrue(cal.isHoliday(LocalDate.of(2026, 12, 8)));
        assertEquals("Padroeira", cal.holidayLabel(LocalDate.of(2026, 12, 8)));
        assertFalse(cal.isHoliday(LocalDate.of(2026, 11, 30)));
        assertEquals("Férias", cal.absenceOf("ana", LocalDate.of(2026, 12, 3)));
        assertEquals("Férias", cal.absenceOf("ana", LocalDate.of(2026, 12, 4)));
        assertNull(cal.absenceOf("ana", LocalDate.of(2026, 12, 2))); // antes da janela
        assertNull(cal.absenceOf("ana", LocalDate.of(2026, 12, 7))); // depois do fim da ausência
        assertTrue(cal.isOff("ana", LocalDate.of(2026, 12, 8))); // feriado vale para todos
        assertFalse(cal.isOff("beto", LocalDate.of(2026, 12, 3)));
    }

    @Test
    @DisplayName("Ausência parcial (com horas por dia) não tira o dia da pessoa")
    void partialAbsenceIgnored() {
        when(plans.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(any(), any(), any())).thenReturn(List.of(plan("P1")));
        when(holidays.findByPlanIdOrderByDayAsc("P1")).thenReturn(List.of());
        when(absences.findByPlanIdOrderByStartDateAsc("P1")).thenReturn(List.of(
                absence("ana", "2026-12-03", "2026-12-04", new BigDecimal("2.0"), "Consulta")));

        var cal = service.forSquad("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9));

        assertFalse(cal.isAbsent("ana", LocalDate.of(2026, 12, 3)));
    }

    @Test
    @DisplayName("Sem plano ou com erro de leitura o calendário vem vazio")
    void emptyOnNoPlanOrFailure() {
        assertTrue(service.forSquad("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9)).holidays().isEmpty());
        when(plans.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(any(), any(), any()))
                .thenThrow(new IllegalStateException("banco fora"));
        assertTrue(service.forSquad("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9)).absences().isEmpty());
        assertTrue(service.forSquad(null, LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9)).holidays().isEmpty());
        assertTrue(service.forSquad("SQ1", LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 3)).holidays().isEmpty());
    }

    @Test
    @DisplayName("Datas da sprint ativa vêm do plano ligado à sprint; sem sprint ativa ou sem plano, vazio")
    void sprintDates() {
        Squad squad = Squad.builder().id("SQ1").build();
        assertTrue(service.sprintDates(squad).isEmpty());
        squad.setActiveSprintId("77");
        assertTrue(service.sprintDates(squad).isEmpty());
        when(plans.findFirstBySquadIdAndJiraSprintIdOrderByStartDateDesc("SQ1", "77")).thenReturn(Optional.of(plan("P1")));
        var d = service.sprintDates(squad).orElseThrow();
        assertEquals(LocalDate.of(2026, 11, 30), d.start());
        assertEquals(LocalDate.of(2026, 12, 11), d.end());
    }

    @Test
    @DisplayName("Dias úteis do período deixam de fora fim de semana e feriado da squad")
    void workingDaysSkipHolidays() {
        var cal = new SquadCalendarService.Calendar(java.util.Map.of(LocalDate.of(2026, 12, 8), "Feriado"), java.util.Map.of());
        var days = SquadCalendarService.workingDays(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 9), cal);
        assertEquals(List.of(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 9)), days);
    }

    @Test
    @DisplayName("Feriado da squad (Configurações › Datas) entra no calendário junto com os do plano")
    void squadHolidaysAreMerged() {
        var squadHolidays = mock(SquadHolidayService.class);
        service.setSquadHolidays(squadHolidays);
        when(squadHolidays.between("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9)))
                .thenReturn(java.util.Map.of(LocalDate.of(2026, 12, 4), "Natal da squad"));
        when(plans.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual("SQ1", LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 3)))
                .thenReturn(List.of(plan("P1")));
        when(holidays.findByPlanIdOrderByDayAsc("P1")).thenReturn(List.of(
                SprintPlanHoliday.builder().planId("P1").day(LocalDate.of(2026, 12, 8)).label("Padroeira").build()));
        when(absences.findByPlanIdOrderByStartDateAsc("P1")).thenReturn(List.of());

        var cal = service.forSquad("SQ1", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9));

        assertEquals("Natal da squad", cal.holidayLabel(LocalDate.of(2026, 12, 4)));
        assertTrue(cal.isHoliday(LocalDate.of(2026, 12, 8)));
    }

    @Test
    @DisplayName("Squad sem plano ainda recebe os feriados da squad")
    void squadHolidaysWithoutPlan() {
        var squadHolidays = mock(SquadHolidayService.class);
        service.setSquadHolidays(squadHolidays);
        when(squadHolidays.between("SQ1", LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 28)))
                .thenReturn(java.util.Map.of(LocalDate.of(2026, 12, 25), "Natal"));
        when(plans.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(any(), any(), any())).thenReturn(List.of());

        assertTrue(service.forSquad("SQ1", LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 28)).isHoliday(LocalDate.of(2026, 12, 25)));
    }

    @Test
    @DisplayName("Dias da sprint: hoje conta como dia que falta, fim de semana e feriado não contam")
    void diasDaSprintCountsTodayAndSkipsHolidays() {
        // 30/11 (seg) a 11/12 (sex) = 10 dias úteis; feriado em 08/12 (ter) tira um.
        var cal = new SquadCalendarService.Calendar(java.util.Map.of(LocalDate.of(2026, 12, 8), "Feriado"), java.util.Map.of());
        LocalDate start = LocalDate.of(2026, 11, 30);
        LocalDate end = LocalDate.of(2026, 12, 11);

        var quarta = SquadCalendarService.diasDaSprint(start, end, LocalDate.of(2026, 12, 2), cal);
        assertEquals(9, quarta.total());
        assertEquals(7, quarta.restantes(), "02/12 a 11/12 sem o feriado: 2,3,4,7,9,10,11");

        var sabado = SquadCalendarService.diasDaSprint(start, end, LocalDate.of(2026, 12, 5), cal);
        assertEquals(4, sabado.restantes(), "no sábado faltam 7, 9, 10 e 11");

        assertEquals(1, SquadCalendarService.diasDaSprint(start, end, end, cal).restantes(), "último dia: falta só hoje");
        assertEquals(0, SquadCalendarService.diasDaSprint(start, end, end.plusDays(1), cal).restantes());
        assertEquals(9, SquadCalendarService.diasDaSprint(start, end, start.minusDays(3), cal).restantes(), "antes de começar, faltam todos");
        assertNull(SquadCalendarService.diasDaSprint(end, start, start, cal), "datas invertidas: sem conta");
    }

    @Test
    @DisplayName("Sem plano no Sprint Planner, as datas da sprint ativa vêm da sincronização do Jira (dia de São Paulo)")
    void sprintDatesFromJira() throws Exception {
        Squad squad = Squad.builder().id("SQ1").activeSprintId("77").sprintHistory(new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                "[{\"sprintId\":\"76\",\"sprintStart\":\"2026-11-16\",\"sprintEnd\":\"2026-11-27\"},"
                        + "{\"sprintId\":\"77\",\"sprintStart\":\"2026-11-30T09:00:00.000-0300\",\"sprintEnd\":\"2026-12-12T01:00:00.000Z\"}]")).build();
        var d = service.sprintDates(squad).orElseThrow();
        assertEquals(LocalDate.of(2026, 11, 30), d.start());
        assertEquals(LocalDate.of(2026, 12, 11), d.end());
    }
}
