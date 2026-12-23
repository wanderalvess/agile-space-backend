package com.agilespace.backend.service;

import com.agilespace.backend.domain.SprintPlan;
import com.agilespace.backend.domain.SprintPlanAbsence;
import com.agilespace.backend.domain.SprintPlanHoliday;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.SprintPlanAbsenceRepository;
import com.agilespace.backend.repository.SprintPlanHolidayRepository;
import com.agilespace.backend.repository.SprintPlanRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Feriados e ausências da squad, lidos do Sprint Planner (planos de sprint da squad). Serve para o painel
 * Acompanhamento e o aviso diário não tratarem como falta de lançamento um dia em que a pessoa não devia trabalhar.
 *
 * <p>Só lê. Só entram ausências de dia inteiro (sem horas por dia); ausência parcial não tira o dia. Se a squad não usa
 * o planner, o calendário vem vazio e nada muda. Falha de leitura também devolve vazio: o painel nunca cai por isso.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadCalendarService {

    private final SprintPlanRepository planRepository;
    private final SprintPlanHolidayRepository holidayRepository;
    private final SprintPlanAbsenceRepository absenceRepository;

    /** Feriados cadastrados uma vez para a squad (Configurações › Datas). Opcional: sem ele só valem os do plano. */
    private SquadHolidayService squadHolidays;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSquadHolidays(SquadHolidayService squadHolidays) {
        this.squadHolidays = squadHolidays;
    }

    /** Início e fim (inclusive) da sprint ativa da squad, quando há plano para ela. */
    public record SprintDates(LocalDate start, LocalDate end) { }

    /**
     * Dias sem expectativa de lançamento. {@code holidays}: dia para o nome do feriado (vale para a squad toda).
     * {@code absences}: conta do Jira em minúsculo para dia e motivo (motivo pode ser vazio).
     */
    public record Calendar(Map<LocalDate, String> holidays, Map<String, Map<LocalDate, String>> absences) {

        public static Calendar empty() {
            return new Calendar(Map.of(), Map.of());
        }

        public boolean isHoliday(LocalDate day) {
            return holidays.containsKey(day);
        }

        public String holidayLabel(LocalDate day) {
            String l = holidays.get(day);
            return l == null ? "" : l;
        }

        /** {@code null} se a pessoa não está ausente no dia; senão o motivo (pode ser texto vazio). */
        public String absenceOf(String accountIdLower, LocalDate day) {
            if (accountIdLower == null) return null;
            Map<LocalDate, String> mine = absences.get(accountIdLower);
            return mine == null ? null : mine.get(day);
        }

        public boolean isAbsent(String accountIdLower, LocalDate day) {
            return absenceOf(accountIdLower, day) != null;
        }

        /** Feriado ou ausência da pessoa: o dia não conta como "devia ter lançado". */
        public boolean isOff(String accountIdLower, LocalDate day) {
            return isHoliday(day) || isAbsent(accountIdLower, day);
        }
    }

    public Calendar forSquad(String squadId, LocalDate from, LocalDate to) {
        if (squadId == null || from == null || to == null || to.isBefore(from)) return Calendar.empty();
        try {
            Map<LocalDate, String> holidays = new HashMap<>();
            Map<String, Map<LocalDate, String>> absences = new HashMap<>();
            if (squadHolidays != null) holidays.putAll(squadHolidays.between(squadId, from, to));
            for (SprintPlan plan : planRepository.findBySquadIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(squadId, to, from)) {
                for (SprintPlanHoliday h : holidayRepository.findByPlanIdOrderByDayAsc(plan.getId())) {
                    if (h.getDay() == null || h.getDay().isBefore(from) || h.getDay().isAfter(to)) continue;
                    holidays.putIfAbsent(h.getDay(), h.getLabel() == null ? "" : h.getLabel().trim());
                }
                for (SprintPlanAbsence a : absenceRepository.findByPlanIdOrderByStartDateAsc(plan.getId())) {
                    if (a.getHoursPerDay() != null) continue; // parcial: a pessoa trabalhou parte do dia
                    if (a.getJiraAccountId() == null || a.getJiraAccountId().isBlank()
                            || a.getStartDate() == null || a.getEndDate() == null) continue;
                    String id = a.getJiraAccountId().toLowerCase(Locale.ROOT);
                    LocalDate d = a.getStartDate().isBefore(from) ? from : a.getStartDate();
                    LocalDate last = a.getEndDate().isAfter(to) ? to : a.getEndDate();
                    for (; !d.isAfter(last); d = d.plusDays(1)) {
                        absences.computeIfAbsent(id, k -> new HashMap<>())
                                .putIfAbsent(d, a.getReason() == null ? "" : a.getReason().trim());
                    }
                }
            }
            return new Calendar(holidays, absences);
        } catch (RuntimeException e) {
            log.warn("[acompanhamento] calendário de {} não lido: {}", squadId, e.getMessage());
            return Calendar.empty();
        }
    }

    /**
     * Datas da sprint ativa da squad ({@code squad.activeSprintId}): as do plano ligado a ela no Sprint Planner; sem
     * plano, as que a sincronização trouxe do Jira. Vazio só se nenhum dos dois souber.
     */
    public Optional<SprintDates> sprintDates(Squad squad) {
        if (squad == null || squad.getId() == null || squad.getActiveSprintId() == null || squad.getActiveSprintId().isBlank()) {
            return Optional.empty();
        }
        try {
            return planRepository.findFirstBySquadIdAndJiraSprintIdOrderByStartDateDesc(squad.getId(), squad.getActiveSprintId())
                    .filter(p -> p.getStartDate() != null && p.getEndDate() != null && !p.getEndDate().isBefore(p.getStartDate()))
                    .map(p -> new SprintDates(p.getStartDate(), p.getEndDate()))
                    .or(() -> jiraDates(squad));
        } catch (RuntimeException e) {
            log.warn("[acompanhamento] datas da sprint de {} não lidas: {}", squad.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<SprintDates> jiraDates(Squad squad) {
        com.fasterxml.jackson.databind.JsonNode history = squad.getSprintHistory();
        if (history == null || !history.isArray()) return Optional.empty();
        for (com.fasterxml.jackson.databind.JsonNode h : history) {
            if (!squad.getActiveSprintId().equals(h.path("sprintId").asText(""))) continue;
            LocalDate start = isoDay(h.path("sprintStart").asText(null));
            LocalDate end = isoDay(h.path("sprintEnd").asText(null));
            if (start != null && end != null && !end.isBefore(start)) return Optional.of(new SprintDates(start, end));
        }
        return Optional.empty();
    }

    /** Dias úteis da sprint e quantos faltam, contando hoje. Feriados da squad não contam. */
    public record DiasDaSprint(int total, int restantes) { }

    /**
     * A conta única de "faltam N dias úteis" (Resumo, cabeçalho da squad, página inicial): segunda a sexta, sem os
     * feriados da squad, e o dia de hoje ainda conta como dia que falta. Antes de começar, faltam todos; depois do
     * fim, nenhum. Mesma regra do Acompanhamento ({@code SquadWorkInsightsService.progress}).
     */
    public static DiasDaSprint diasDaSprint(LocalDate start, LocalDate end, LocalDate today, Calendar cal) {
        if (start == null || end == null || end.isBefore(start)) return null;
        List<LocalDate> all = workingDays(start, end, cal == null ? Calendar.empty() : cal);
        int restantes = (int) all.stream().filter(d -> !d.isBefore(today)).count();
        return new DiasDaSprint(all.size(), restantes);
    }

    /** {@link #diasDaSprint(LocalDate, LocalDate, LocalDate, Calendar)} com os feriados gravados da squad. */
    public DiasDaSprint diasDaSprint(String squadId, LocalDate start, LocalDate end, LocalDate today) {
        if (start == null || end == null || end.isBefore(start)) return null;
        return diasDaSprint(start, end, today, forSquad(squadId, start, end));
    }

    /** Lista dos dias úteis (segunda a sexta, sem feriado da squad) entre as datas, inclusive. */
    public static List<LocalDate> workingDays(LocalDate from, LocalDate to, Calendar cal) {
        List<LocalDate> out = new java.util.ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (SquadHoursService.isBusinessDay(d) && !cal.isHoliday(d)) out.add(d);
        }
        return out;
    }

    /** "2026-12-01" ou "2026-12-01T03:00:00.000Z" viram o dia (de São Paulo); o resto, nulo. */
    public static LocalDate isoDay(String value) {
        if (value == null || value.length() < 10) return null;
        if (value.length() > 10) {
            // Jira manda "2026-12-01T13:00:00.000-0300" ou "...Z": o dia é o de São Paulo, como na tela.
            String iso = value.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
            try {
                return java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.of("America/Sao_Paulo")).toLocalDate();
            } catch (java.time.format.DateTimeParseException ignored) {
                // sem fuso: vale o dia escrito
            }
        }
        try {
            return LocalDate.parse(value.substring(0, 10));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }
}
