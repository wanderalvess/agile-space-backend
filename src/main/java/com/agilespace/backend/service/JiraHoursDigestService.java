package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.dto.AcompanhamentoDto.RiskView;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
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
 * Feriados e ausências de dia inteiro vêm do Sprint Planner ({@link SquadCalendarService}): em feriado da squad o aviso
 * não sai, e quem estava ausente aparece como "ausente" em vez de 0h. Além das horas, a liderança recebe um aviso quando
 * surge uma entrega da sprint que depende de uma pessoa só (uma vez por conjunto de entregas, não todo dia).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JiraHoursDigestService {

    static final String LINK = "/acompanhamento";
    static final int RISK_TEXT_BUDGET = 420;
    /** Teto do texto da notificação (NotificationService.MAX_TEXT = 500), com folga para o sufixo "e mais N". */
    static final int TEXT_BUDGET = 460;
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("EEE dd/MM", new Locale("pt", "BR"));

    private final SquadRepository squadRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final SquadMemberExclusionRepository exclusionRepository;
    private final NotificationService notificationService;
    private final SquadHoursService squadHoursService;
    private final SquadCalendarService calendarService;
    private final SquadWorkInsightsService insightsService;
    private final SquadChatService chatService;

    /** Endereço do portal (ex.: https://app.exemplo.com.br), para o link nas mensagens do Google Chat. Vazio = sem link. */
    @Value("${app.public-url:}")
    private String publicUrl;

    /** Horas de uma pessoa no dia. {@code away}: ausência de dia inteiro lançada no Sprint Planner. */
    public record PersonHours(String name, double hours, boolean away) {
        public PersonHours(String name, double hours) {
            this(name, hours, false);
        }
    }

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
            try {
                riskAlertForSquad(squad);
            } catch (Exception e) {
                log.error("[jira-hours-digest] aviso de risco falhou em {}: {}", squad.getId(), e.getMessage());
            }
        }
        return done;
    }

    SquadDigest digestForSquad(Squad squad, LocalDate day, ZoneId zone) {
        Set<String> recipients = leadershipUserIds(squad);
        if (recipients.isEmpty()) return null; // ninguém para avisar: não gasta chamada no Jira

        SquadCalendarService.Calendar cal = calendarService.forSquad(squad.getId(), day, day);
        if (cal.isHoliday(day)) {
            log.info("[jira-hours-digest] {} {} é feriado da squad ({}); sem aviso.", squad.getId(), day, cal.holidayLabel(day));
            return null;
        }

        SquadHoursService.Credentials creds = squadHoursService.credentialsFor(squad, recipients, null);
        if (creds == null) {
            log.warn("[jira-hours-digest] {} sem token do Jira (nem na liderança nem em quem sincroniza); pulando.", squad.getId());
            return null;
        }

        Map<String, Double> hoursByAuthor = fetchHoursByAuthor(squad, creds, day);
        List<PersonHours> people = rosterHours(squad.getId(), hoursByAuthor, cal, day);
        if (people.isEmpty()) return null;

        String title = "Horas no Jira — " + squad.getJiraProjectKey();
        String text = composeText(day, people);
        Set<String> notified = notificationService.notifyUsers(recipients,
                new NotificationService.Draft(Notification.REMINDER, title, text, LINK, null, squad.getId(),
                        "JIRA_HOURS:" + squad.getId() + ":" + day),
                UserSignalService.NOTIFICATION);
        log.info("[jira-hours-digest] {} {}: {} pessoas, {} avisadas", squad.getId(), day, people.size(), notified.size());
        // Google Chat da squad (se a liderança ligou um webhook). Nunca lança e não depende de o sino ter avisado agora.
        chatService.postDigest(squad.getId(), day, composeChatText(squad.getJiraProjectKey(), day, people, publicUrl));
        return new SquadDigest(squad.getId(), day, people, notified.size());
    }

    /**
     * Avisa a liderança quando a sprint ativa tem entregas que dependem de uma pessoa só. A chave de repetição guarda
     * o conjunto de entregas: o mesmo conjunto não avisa de novo, um conjunto novo (ou menor, com entrega nova) avisa.
     * É um aviso para pensar em apoio, não uma avaliação de quem está com a entrega.
     */
    Set<String> riskAlertForSquad(Squad squad) {
        SquadWorkInsightsService.Insights insights = insightsService.forSquad(squad);
        if (insights.risks().isEmpty()) return Set.of();
        Set<String> recipients = leadershipUserIds(squad);
        if (recipients.isEmpty()) return Set.of();
        List<RiskView> risks = new ArrayList<>(insights.risks());
        risks.sort(Comparator.comparing(RiskView::parentKey));
        String sprintName = insights.sprint() != null && insights.sprint().name() != null ? insights.sprint().name() : "";
        String title = "Entregas que dependem de uma pessoa só — " + squad.getJiraProjectKey();
        String key = "SPRINT_RISK:" + squad.getId() + ":" + squad.getActiveSprintId() + ":" + riskSignature(risks);
        Set<String> notified = notificationService.notifyUsers(recipients,
                new NotificationService.Draft(Notification.REMINDER, title, composeRiskText(sprintName, risks), LINK, null,
                        squad.getId(), key),
                UserSignalService.NOTIFICATION);
        if (!notified.isEmpty()) {
            log.info("[jira-hours-digest] {}: aviso de {} entrega(s) com dono único para {} pessoa(s)", squad.getId(), risks.size(), notified.size());
        }
        chatService.postRisk(squad.getId(), key,
                composeChatRiskText(squad.getJiraProjectKey(), composeRiskText(sprintName, risks), publicUrl));
        return notified;
    }

    static String riskSignature(List<RiskView> risks) {
        String joined = risks.stream().map(r -> r.parentKey() + "=" + r.ownerAccountId()).sorted().reduce("", (a, b) -> a + "|" + b);
        return Integer.toHexString(joined.hashCode());
    }

    static String composeRiskText(String sprintName, List<RiskView> risks) {
        StringBuilder sb = new StringBuilder(sprintName.isBlank() ? "Na sprint: " : sprintName + ": ");
        int shown = 0;
        for (RiskView r : risks) {
            String part = (shown == 0 ? "" : " · ") + r.parentKey() + " (" + firstName(r.ownerName()) + ")";
            if (sb.length() + part.length() > RISK_TEXT_BUDGET) break;
            sb.append(part);
            shown++;
        }
        if (shown < risks.size()) sb.append(" · e mais ").append(risks.size() - shown);
        sb.append(". Vale pensar em apoio para que a entrega não dependa de uma pessoa só.");
        return sb.toString();
    }

    private Set<String> leadershipUserIds(Squad squad) {
        return squadHoursService.leadershipUserIds(squad);
    }

    /** Pessoas do roster (sem as excluídas) com as horas do dia; quem não lançou aparece com 0. Ordem alfabética. */
    private List<PersonHours> rosterHours(String squadId, Map<String, Double> hoursByAuthorLower,
                                          SquadCalendarService.Calendar cal, LocalDate day) {
        Set<String> excluded = new HashSet<>();
        for (SquadMemberExclusion e : exclusionRepository.findBySquadId(squadId)) {
            if (e.getJiraAccountId() != null) excluded.add(e.getJiraAccountId().toLowerCase(Locale.ROOT));
        }
        List<PersonHours> out = new ArrayList<>();
        for (SquadMember m : squadMemberRepository.findBySquadIdOrderByDisplayNameAsc(squadId)) {
            String acc = m.getJiraAccountId() == null ? "" : m.getJiraAccountId().toLowerCase(Locale.ROOT);
            // Sem conta do Jira (chave gerada) não há como ter horas: fora do aviso para não acusar 0h todo dia.
            if (acc.isBlank() || excluded.contains(acc) || PersonIdentity.isSyntheticId(acc)) continue;
            String name = m.getDisplayName() != null && !m.getDisplayName().isBlank() ? m.getDisplayName() : m.getJiraAccountId();
            double h = hoursByAuthorLower.getOrDefault(acc, 0.0);
            out.add(new PersonHours(name, h, h == 0 && cal.isAbsent(acc, day)));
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
            String part = (shown == 0 ? "" : " · ") + firstName(p.name()) + " "
                    + (p.away() && p.hours() == 0 ? "ausente" : formatHours(p.hours()));
            if (sb.length() + part.length() > TEXT_BUDGET) break;
            sb.append(part);
            shown++;
        }
        if (shown < people.size()) sb.append(" · e mais ").append(people.size() - shown);
        return sb.toString();
    }

    /** Teto do texto no Google Chat. O limite do Chat é maior, mas a lista não precisa passar disso. */
    static final int CHAT_TEXT_BUDGET = 3500;
    private static final int CHAT_MORE_RESERVE = 20;

    /**
     * Texto do aviso de horas no Google Chat: a lista inteira em ordem alfabética (sem ranking), com "ausente" no lugar
     * de 0h para quem tem ausência lançada. Usa a marcação do Chat: *negrito*.
     */
    static String composeChatText(String projectKey, LocalDate day, List<PersonHours> people, String publicUrl) {
        StringBuilder sb = new StringBuilder("*Horas no Jira — ").append(projectKey).append("* · ").append(DAY_FMT.format(day));
        String footer = portalLink(publicUrl);
        int shown = 0;
        for (PersonHours p : people) {
            String line = "\n• " + firstName(p.name()) + " — " + (p.away() && p.hours() == 0 ? "ausente" : formatHours(p.hours()));
            // reserva espaço para a linha "… e mais N"
            if (sb.length() + line.length() + footer.length() + CHAT_MORE_RESERVE > CHAT_TEXT_BUDGET) break;
            sb.append(line);
            shown++;
        }
        if (shown < people.size()) sb.append("\n… e mais ").append(people.size() - shown);
        return sb.append(footer).toString();
    }

    static String composeChatRiskText(String projectKey, String riskText, String publicUrl) {
        return "*Entregas que dependem de uma pessoa só — " + projectKey + "*\n" + riskText + portalLink(publicUrl);
    }

    private static String portalLink(String publicUrl) {
        if (publicUrl == null || publicUrl.isBlank()) return "";
        String base = publicUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return "\nAbrir o painel: " + base + LINK;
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
