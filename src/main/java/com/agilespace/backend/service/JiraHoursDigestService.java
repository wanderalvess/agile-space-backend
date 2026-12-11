package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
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
 * <p>Consulta o Jira na hora (JQL {@code worklogDate}) com o token de quem sincroniza a squad, em vez de ler o cache de
 * sync, que guarda só o total por tarefa e não tem a data de cada lançamento. Só lê o Jira: não escreve nada nele.
 * Não considera feriados (só sábado e domingo); isso fica para uma próxima versão.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JiraHoursDigestService {

    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 20;
    static final String LINK = "/painel";
    /** Teto do texto da notificação (NotificationService.MAX_TEXT = 500), com folga para o sufixo "e mais N". */
    static final int TEXT_BUDGET = 460;
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("EEE dd/MM", new Locale("pt", "BR"));

    private final SquadRepository squadRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final SquadMemberExclusionRepository exclusionRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final JiraService jiraService;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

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

        UserJiraConfig cfg = tokenFor(squad, recipients);
        if (cfg == null) {
            log.warn("[jira-hours-digest] {} sem token do Jira (nem na liderança nem em quem sincroniza); pulando.", squad.getId());
            return null;
        }
        String domain = cfg.getDomain() != null && !cfg.getDomain().isBlank() ? cfg.getDomain() : squad.getJiraDomain();
        if (domain == null || domain.isBlank()) return null;

        Map<String, Double> hoursByAuthor = fetchHoursByAuthor(domain, cfg.getToken(), squad.getJiraProjectKey(), day, zone);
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

    /**
     * Quem consulta o Jira: a própria liderança que vai receber o aviso (quem sincroniza a squad primeiro, se for dela)
     * e, só se nenhum líder tiver token, quem sincroniza. A pessoa cujas horas aparecem não precisa de token.
     */
    private UserJiraConfig tokenFor(Squad squad, Set<String> leaders) {
        List<String> candidates = new ArrayList<>();
        String owner = squad.getSyncOwnerUserId();
        if (owner != null && leaders.contains(owner)) candidates.add(owner);
        for (String l : leaders) if (!candidates.contains(l)) candidates.add(l);
        if (owner != null && !candidates.contains(owner)) candidates.add(owner);
        for (String uid : candidates) {
            UserJiraConfig c = userJiraConfigRepository.findById(uid).orElse(null);
            if (c != null && c.getToken() != null && !c.getToken().isBlank()) return c;
        }
        return null;
    }

    private Set<String> leadershipUserIds(Squad squad) {
        Set<String> ids = new java.util.LinkedHashSet<>();
        for (ProjectMemberRole r : projectMemberRoleRepository.findByProjectId(squad.getJiraProjectKey())) {
            if (r.isLeadership() && r.getUserId() != null && !r.getUserId().isBlank()) ids.add(r.getUserId());
        }
        return ids;
    }

    /** Pessoas do roster (sem as excluídas) com as horas do dia; quem não lançou aparece com 0. Maior primeiro. */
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
        out.sort((a, b) -> Double.compare(b.hours(), a.hours()));
        return out;
    }

    /** Soma, por autor (minúsculo), o que foi lançado com {@code started} no dia dado, no fuso informado. */
    Map<String, Double> fetchHoursByAuthor(String domain, String token, String projectKey, LocalDate day, ZoneId zone) {
        Map<String, Double> hours = new LinkedHashMap<>();
        String jql = "project = \"" + projectKey.replace("\"", "") + "\" AND worklogDate = \"" + day + "\"";
        int startAt = 0;
        int total = Integer.MAX_VALUE;
        for (int page = 0; page < MAX_PAGES && startAt < total; page++) {
            JiraSearchRequest req = new JiraSearchRequest();
            req.setDomain(domain);
            req.setToken(token);
            req.setJql(jql);
            req.setMaxResults(PAGE_SIZE);
            req.setStartAt(startAt);
            req.setFields(List.of("worklog"));
            ResponseEntity<String> resp = jiraService.searchIssues(req);
            if (!resp.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("Jira respondeu " + resp.getStatusCode());
            }
            JsonNode root;
            try {
                root = objectMapper.readTree(resp.getBody());
            } catch (Exception e) {
                throw new IllegalStateException("Resposta inválida do Jira", e);
            }
            total = root.path("total").asInt(0);
            JsonNode issues = root.path("issues");
            if (!issues.isArray() || issues.isEmpty()) break;
            for (JsonNode issue : issues) addWorklogs(issue.path("fields").path("worklog").path("worklogs"), day, zone, hours);
            startAt += issues.size();
        }
        return hours;
    }

    static void addWorklogs(JsonNode worklogs, LocalDate day, ZoneId zone, Map<String, Double> into) {
        for (JsonNode wl : worklogs) {
            LocalDate started = startedDay(wl.path("started").asText(""), zone);
            if (!day.equals(started)) continue;
            JsonNode a = wl.path("author");
            String id = firstNonBlank(a.path("accountId").asText(""), a.path("key").asText(""), a.path("name").asText(""));
            if (id.isBlank()) continue;
            into.merge(id.toLowerCase(Locale.ROOT), wl.path("timeSpentSeconds").asLong(0) / 3600.0, Double::sum);
        }
    }

    /** O Jira manda "2026-12-09T10:00:00.000-0300"; vira a data no fuso do aviso. */
    static LocalDate startedDay(String started, ZoneId zone) {
        if (started == null || started.isBlank()) return null;
        try {
            return OffsetDateTime.parse(started, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ"))
                    .atZoneSameInstant(zone).toLocalDate();
        } catch (DateTimeParseException ignored) {
            try {
                return Instant.parse(started).atZone(zone).toLocalDate();
            } catch (DateTimeParseException e) {
                return null;
            }
        }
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
