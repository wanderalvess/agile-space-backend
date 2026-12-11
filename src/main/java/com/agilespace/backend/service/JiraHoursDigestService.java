package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Aviso diário de horas lançadas no Jira (pedido de 2026-12-10): uma vez por dia, a liderança de cada squad recebe no
 * sino quanto cada pessoa da squad lançou no dia útil anterior, inclusive quem ficou com 0h.
 *
 * <p>Lê o Jira (JQL {@code worklogDate}) pelo {@link SquadHoursService}, o mesmo que alimenta o painel Acompanhamento, e
 * guarda as horas por dia em {@code squad_worklog_day}. Usa o token da liderança. Só lê o Jira: não escreve nada nele.
 * Os nomes saem em ordem alfabética (não há ranking entre pessoas).
 * Não considera feriados (só sábado e domingo); isso fica para uma próxima versão.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JiraHoursDigestService {

    static final String LINK = "/acompanhamento";
    /** Teto do texto da notificação (NotificationService.MAX_TEXT = 500), com folga para o sufixo "e mais N". */
    static final int TEXT_BUDGET = 460;
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("EEE dd/MM", new Locale("pt", "BR"));

    private final SquadRepository squadRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final SquadMemberExclusionRepository exclusionRepository;
    private final NotificationService notificationService;
    private final SquadHoursService squadHoursService;

    /** Horas de uma pessoa no dia. */
    public record PersonHours(String name, double hours) { }

    /** Resultado de uma squad: quem aparece e quem foi avisado. */
    public record SquadDigest(String squadId, LocalDate day, List<PersonHours> people, int recipients) { }

    /** Dia útil anterior a {@code today} (segunda olha a sexta). Sem calendário de feriados. */
    public static LocalDate previousBusinessDay(LocalDate today) {
        LocalDate d = today.minusDays(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) {
            d = d.minusDays(1);
        }
        return d;
    }

    public static boolean isBusinessDay(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    /** Roda para todas as squads com projeto Jira e alguém com token para consultá-lo. Falha de uma squad não trava as outras. */
    public List<SquadDigest> runForAllSquads(LocalDate today, ZoneId zone) {
        LocalDate day = previousBusinessDay(today);
        List<SquadDigest> done = new ArrayList<>();
        for (Squad squad : squadRepository.findAll()) {
            if (squad.getJiraProjectKey() == null || squad.getJiraProjectKey().isBlank()) continue;
            try {
                SquadDigest d = digestForSquad(squad, day, zone);
                if (d != null) done.add(d);
            } catch (Exception e) {
                log.error("[jira-hours-digest] falha em {}: {}", squad.getId(), e.getMessage());
            }
        }
        return done;
    }

    SquadDigest digestForSquad(Squad squad, LocalDate day, ZoneId zone) {
        Set<String> recipients = leadershipUserIds(squad);
        if (recipients.isEmpty()) return null; // ninguém para avisar: não gasta chamada no Jira

        SquadHoursService.Credentials creds = squadHoursService.credentialsFor(squad, recipients, null);
        if (creds == null) {
            log.warn("[jira-hours-digest] {} sem token do Jira (nem na liderança nem em quem sincroniza); pulando.", squad.getId());
            return null;
        }

        Map<String, Double> hoursByAuthor = fetchHoursByAuthor(squad, creds, day);
        List<PersonHours> people = rosterHours(squad.getId(), hoursByAuthor);
        if (people.isEmpty()) return null;

        String title = "Horas no Jira — " + squad.getJiraProjectKey();
        String text = composeText(day, people);
        Set<String> notified = notificationService.notifyUsers(recipients,
                new NotificationService.Draft(Notification.REMINDER, title, text, LINK, null, squad.getId(),
                        "JIRA_HOURS:" + squad.getId() + ":" + day),
                UserSignalService.NOTIFICATION);
        log.info("[jira-hours-digest] {} {}: {} pessoas, {} avisadas", squad.getId(), day, people.size(), notified.size());
        return new SquadDigest(squad.getId(), day, people, notified.size());
    }

    private Set<String> leadershipUserIds(Squad squad) {
        return squadHoursService.leadershipUserIds(squad);
    }

    /** Pessoas do roster (sem as excluídas) com as horas do dia; quem não lançou aparece com 0. Ordem alfabética. */
    private List<PersonHours> rosterHours(String squadId, Map<String, Double> hoursByAuthorLower) {
        Set<String> excluded = new HashSet<>();
        for (SquadMemberExclusion e : exclusionRepository.findBySquadId(squadId)) {
            if (e.getJiraAccountId() != null) excluded.add(e.getJiraAccountId().toLowerCase(Locale.ROOT));
        }
        List<PersonHours> out = new ArrayList<>();
        for (SquadMember m : squadMemberRepository.findBySquadIdOrderByDisplayNameAsc(squadId)) {
            String acc = m.getJiraAccountId() == null ? "" : m.getJiraAccountId().toLowerCase(Locale.ROOT);
            if (acc.isBlank() || excluded.contains(acc)) continue;
            String name = m.getDisplayName() != null && !m.getDisplayName().isBlank() ? m.getDisplayName() : m.getJiraAccountId();
            out.add(new PersonHours(name, hoursByAuthorLower.getOrDefault(acc, 0.0)));
        }
        out.sort(java.util.Comparator.comparing(PersonHours::name, SquadHoursService.collator()));
        return out;
    }

    /**
     * Lê do Jira, e guarda, as horas dos últimos dias úteis até {@code day} e devolve a soma por autor (minúsculo) do
     * dia pedido, no fuso informado.
     */
    Map<String, Double> fetchHoursByAuthor(Squad squad, SquadHoursService.Credentials creds, LocalDate day) {
        LocalDate from = SquadHoursService.lastBusinessDays(day.plusDays(1), SquadHoursService.WINDOW_BUSINESS_DAYS).get(0);
        Map<String, Double> hours = new LinkedHashMap<>();
        for (SquadHoursService.WorklogRow r : squadHoursService.refreshSquad(squad, creds, from, day)) {
            if (day.equals(r.day())) hours.merge(r.authorId(), r.seconds() / 3600.0, Double::sum);
        }
        return hours;
    }

    static LocalDate startedDay(String started, ZoneId zone) {
        return SquadHoursService.startedDay(started, zone);
    }

    static String composeText(LocalDate day, List<PersonHours> people) {
        StringBuilder sb = new StringBuilder(DAY_FMT.format(day)).append(": ");
        int shown = 0;
        for (PersonHours p : people) {
            String part = (shown == 0 ? "" : " · ") + firstName(p.name()) + " " + formatHours(p.hours());
            if (sb.length() + part.length() > TEXT_BUDGET) break;
            sb.append(part);
            shown++;
        }
        if (shown < people.size()) sb.append(" · e mais ").append(people.size() - shown);
        return sb.toString();
    }

    static String formatHours(double h) {
        double r = Math.round(h * 10.0) / 10.0;
        return (r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r).replace('.', ',')) + "h";
    }

    private static String firstName(String name) {
        String n = name == null ? "" : name.trim();
        int sp = n.indexOf(' ');
        return sp > 0 ? n.substring(0, sp) : n;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }
}
