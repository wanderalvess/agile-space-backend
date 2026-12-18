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
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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

    /** Link do painel já na squad do aviso (nunca depende da squad ativa da sessão). Sem squad = o painel geral. */
    static String link(String squadId) {
        if (squadId == null || squadId.isBlank()) return LINK;
        return LINK + "?squadId=" + java.net.URLEncoder.encode(squadId, java.nio.charset.StandardCharsets.UTF_8);
    }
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
    private final AcompanhamentoPrefService prefService;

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

    /** Horas de uma squad num dia, guardadas para o aviso único de quem pediu para juntar as squads. */
    record SquadDay(Squad squad, LocalDate day, List<PersonHours> people) { }

    /** Como terminou um "Enviar agora". */
    public enum SendOutcome { SENT, HOLIDAY, NO_TOKEN, NO_PEOPLE }

    /** Resultado de um "Enviar agora": o que foi enviado e para onde ({@code chat} só vale quando {@code outcome == SENT}). */
    public record SendNow(SendOutcome outcome, LocalDate day, int people, SquadChatService.Delivery chat, String at) { }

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
        Map<String, List<SquadDay>> consolidated = new LinkedHashMap<>();
        for (Squad squad : squadRepository.findAll()) {
            if (squad.getJiraProjectKey() == null || squad.getJiraProjectKey().isBlank()) continue;
            try {
                SquadDigest d = digestForSquad(squad, day, zone, consolidated);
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
        try {
            flushConsolidated(consolidated, day);
        } catch (Exception e) {
            log.error("[jira-hours-digest] aviso único falhou: {}", e.getMessage());
        }
        return done;
    }

    SquadDigest digestForSquad(Squad squad, LocalDate day, ZoneId zone) {
        Map<String, List<SquadDay>> consolidated = new LinkedHashMap<>();
        SquadDigest d = digestForSquad(squad, day, zone, consolidated);
        flushConsolidated(consolidated, day);
        return d;
    }

    /**
     * Lê o Jira e avisa. {@code consolidated} recebe, por pessoa, as squads de quem pediu um aviso só por dia: o aviso
     * delas sai em {@link #flushConsolidated}, depois que todas as squads foram lidas.
     */
    SquadDigest digestForSquad(Squad squad, LocalDate day, ZoneId zone, Map<String, List<SquadDay>> consolidated) {
        Set<String> leaders = leadershipUserIds(squad);
        if (leaders.isEmpty()) return null; // ninguém para avisar: não gasta chamada no Jira

        SquadCalendarService.Calendar cal = calendarService.forSquad(squad.getId(), day, day);
        if (cal.isHoliday(day)) {
            log.info("[jira-hours-digest] {} {} é feriado da squad ({}); sem aviso.", squad.getId(), day, cal.holidayLabel(day));
            return null;
        }

        SquadHoursService.Credentials creds = squadHoursService.credentialsFor(squad, leaders, null);
        if (creds == null) {
            log.warn("[jira-hours-digest] {} sem token do Jira (nem na liderança nem em quem sincroniza); pulando.", squad.getId());
            return null;
        }

        Map<String, Double> hoursByAuthor = fetchHoursByAuthor(squad, creds, day);
        List<PersonHours> people = rosterHours(squad.getId(), hoursByAuthor, cal, day);
        if (people.isEmpty()) return null;

        // O sino respeita o que cada pessoa escolheu (V109); o Google Chat é da squad e não depende disso.
        Set<String> wanting = prefService.wantingHours(squad.getId(), leaders);
        Set<String> together = prefService.consolidating(wanting);
        Set<String> direct = new LinkedHashSet<>(wanting);
        direct.removeAll(together);
        Set<String> notified = notifySquadHours(squad, day, people, direct);
        for (String u : together) consolidated.computeIfAbsent(u, k -> new ArrayList<>()).add(new SquadDay(squad, day, people));
        log.info("[jira-hours-digest] {} {}: {} pessoas, {} avisadas", squad.getId(), day, people.size(), notified.size());
        // Google Chat da squad (se a liderança ligou um webhook). Nunca lança e não depende de o sino ter avisado agora.
        chatService.postDigest(squad.getId(), day, composeChatText(squad.getId(), squad.getJiraProjectKey(), day, people, publicUrl));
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
        Set<String> leaders = leadershipUserIds(squad);
        if (leaders.isEmpty()) return Set.of();
        Set<String> recipients = prefService.wantingRisk(squad.getId(), leaders);
        List<RiskView> risks = new ArrayList<>(insights.risks());
        risks.sort(Comparator.comparing(RiskView::parentKey));
        String sprintName = insights.sprint() != null && insights.sprint().name() != null ? insights.sprint().name() : "";
        String title = "Entregas que dependem de uma pessoa só — " + squad.getJiraProjectKey();
        String key = "SPRINT_RISK:" + squad.getId() + ":" + squad.getActiveSprintId() + ":" + riskSignature(risks);
        Set<String> notified = recipients.isEmpty() ? Set.of() : notificationService.notifyUsers(recipients,
                new NotificationService.Draft(Notification.REMINDER, title, composeRiskText(sprintName, risks), link(squad.getId()), null,
                        squad.getId(), key),
                UserSignalService.NOTIFICATION);
        if (!notified.isEmpty()) {
            log.info("[jira-hours-digest] {}: aviso de {} entrega(s) com dono único para {} pessoa(s)", squad.getId(), risks.size(), notified.size());
        }
        chatService.postRisk(squad.getId(), key,
                composeChatRiskText(squad.getId(), squad.getJiraProjectKey(), composeRiskText(sprintName, risks), publicUrl));
        return notified;
    }

    private Set<String> notifySquadHours(Squad squad, LocalDate day, List<PersonHours> people, Set<String> recipients) {
        if (recipients.isEmpty()) return Set.of();
        return notificationService.notifyUsers(recipients,
                new NotificationService.Draft(Notification.REMINDER, "Horas no Jira — " + squad.getJiraProjectKey(),
                        composeText(day, people), link(squad.getId()), null, squad.getId(), "JIRA_HOURS:" + squad.getId() + ":" + day),
                UserSignalService.NOTIFICATION);
    }

    /**
     * Um aviso de horas por dia para quem pediu para juntar as squads. Quem lidera uma squad só recebe o aviso normal
     * dela (juntar uma squad não muda nada).
     */
    void flushConsolidated(Map<String, List<SquadDay>> consolidated, LocalDate day) {
        for (Map.Entry<String, List<SquadDay>> e : consolidated.entrySet()) {
            List<SquadDay> squads = e.getValue();
            if (squads.isEmpty()) continue;
            if (squads.size() == 1) {
                SquadDay one = squads.get(0);
                notifySquadHours(one.squad(), one.day(), one.people(), Set.of(e.getKey()));
                continue;
            }
            notificationService.notifyUsers(Set.of(e.getKey()),
                    new NotificationService.Draft(Notification.REMINDER, "Horas no Jira — " + squads.size() + " squads",
                            composeConsolidatedText(day, squads), LINK, null, null, "JIRA_HOURS_ALL:" + e.getKey() + ":" + day),
                    UserSignalService.NOTIFICATION);
        }
    }

    /** "Seg 14/12 — DDWMISSI: todos lançaram · DDWPRIME: 2 com 0h (Ana, Caio)". Quem tem ausência lançada não conta como 0h. */
    static String composeConsolidatedText(LocalDate day, List<SquadDay> squads) {
        StringBuilder sb = new StringBuilder(DAY_FMT.format(day)).append(" — ");
        int shown = 0;
        for (SquadDay s : squads) {
            List<String> zero = new ArrayList<>();
            for (PersonHours p : s.people()) if (p.hours() == 0 && !p.away()) zero.add(shortName(p.name()));
            String what = zero.isEmpty() ? "todos lançaram" : zero.size() + " com 0h (" + String.join(", ", zero) + ")";
            String part = (shown == 0 ? "" : " · ") + s.squad().getJiraProjectKey() + ": " + what;
            if (sb.length() + part.length() > TEXT_BUDGET - 30) break;
            sb.append(part);
            shown++;
        }
        if (shown < squads.size()) sb.append(" · e mais ").append(squads.size() - shown).append(" squad(s)");
        return sb.toString();
    }

    /**
     * "Enviar agora": a liderança pede o status de novo (por exemplo, depois de alguém ajustar as horas). Relê o Jira,
     * manda para o sino de quem pediu e para o Google Chat da squad, se houver, sem o controle de "uma vez por dia".
     * Mostra o dia útil anterior, o mesmo do aviso das 07:30.
     */
    public SendNow sendNow(Squad squad, String callerId, LocalDate today, ZoneId zone) {
        LocalDate day = previousBusinessDay(today);
        SquadCalendarService.Calendar cal = calendarService.forSquad(squad.getId(), day, day);
        if (cal.isHoliday(day)) return new SendNow(SendOutcome.HOLIDAY, day, 0, null, null);
        SquadHoursService.Credentials creds = squadHoursService.credentialsFor(squad, leadershipUserIds(squad), callerId);
        if (creds == null) return new SendNow(SendOutcome.NO_TOKEN, day, 0, null, null);
        List<PersonHours> people = rosterHours(squad.getId(), fetchHoursByAuthor(squad, creds, day), cal, day);
        if (people.isEmpty()) return new SendNow(SendOutcome.NO_PEOPLE, day, 0, null, null);

        String at = LocalTime.now(zone).withSecond(0).withNano(0).toString(); // HH:mm
        notificationService.notifyUsers(Set.of(callerId),
                new NotificationService.Draft(Notification.REMINDER,
                        "Horas no Jira — " + squad.getJiraProjectKey() + " · atualizado às " + at, composeText(day, people), link(squad.getId()),
                        null, squad.getId(), "JIRA_HOURS_NOW:" + squad.getId() + ":" + day + ":" + System.currentTimeMillis()),
                UserSignalService.NOTIFICATION);
        SquadChatService.Delivery chat = chatService.postNow(squad.getId(),
                composeChatText(squad.getId(), squad.getJiraProjectKey(), day, people, publicUrl, at));
        log.info("[jira-hours-digest] {} {}: envio imediato ({} pessoas, chat {})", squad.getId(), day, people.size(), chat);
        return new SendNow(SendOutcome.SENT, day, people.size(), chat, at);
    }

    static String riskSignature(List<RiskView> risks) {
        String joined = risks.stream().map(r -> r.parentKey() + "=" + r.ownerAccountId()).sorted().reduce("", (a, b) -> a + "|" + b);
        return Integer.toHexString(joined.hashCode());
    }

    static String composeRiskText(String sprintName, List<RiskView> risks) {
        StringBuilder sb = new StringBuilder(sprintName.isBlank() ? "Na sprint: " : sprintName + ": ");
        int shown = 0;
        for (RiskView r : risks) {
            String part = (shown == 0 ? "" : " · ") + r.parentKey() + " (" + shortName(r.ownerName()) + ")";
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

    /** Só quem lança horas em tarefa entra no aviso: DEV e QA (pedido da liderança, 2026-12-17). */
    static final Set<String> PAPEIS_DO_AVISO = Set.of("Developer", "QA");

    static boolean entraNoAviso(String role) {
        return PAPEIS_DO_AVISO.contains(RoleNames.canonical(role == null ? "" : role));
    }

    /** Pessoas DEV e QA do roster (sem as excluídas) com as horas do dia; quem não lançou aparece com 0. Ordem alfabética. */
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
            if (!entraNoAviso(m.getRole())) continue;
            // Capacidade 0 h/dia = fora desta sprint (está em outra squad): não é cobrado aqui.
            if (m.getCapacityHoursPerDay() != null && m.getCapacityHoursPerDay() <= 0) continue;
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
            String part = (shown == 0 ? "" : " · ") + shortName(p.name()) + " "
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
    static String composeChatText(String squadId, String projectKey, LocalDate day, List<PersonHours> people, String publicUrl) {
        return composeChatText(squadId, projectKey, day, people, publicUrl, null);
    }

    /** Igual ao aviso normal; com {@code updatedAt} (HH:mm) o cabeçalho diz que é uma atualização pedida pela liderança. */
    static String composeChatText(String squadId, String projectKey, LocalDate day, List<PersonHours> people, String publicUrl,
                                  String updatedAt) {
        StringBuilder sb = new StringBuilder("*Horas no Jira — ").append(projectKey).append("* · ").append(DAY_FMT.format(day));
        if (updatedAt != null && !updatedAt.isBlank()) sb.append(" · atualizado às ").append(updatedAt);
        String footer = portalLink(publicUrl, squadId);
        int shown = 0;
        for (PersonHours p : people) {
            String line = "\n• " + shortName(p.name()) + " — " + (p.away() && p.hours() == 0 ? "ausente" : formatHours(p.hours()));
            // reserva espaço para a linha "… e mais N"
            if (sb.length() + line.length() + footer.length() + CHAT_MORE_RESERVE > CHAT_TEXT_BUDGET) break;
            sb.append(line);
            shown++;
        }
        if (shown < people.size()) sb.append("\n… e mais ").append(people.size() - shown);
        return sb.append(footer).toString();
    }

    static String composeChatRiskText(String squadId, String projectKey, String riskText, String publicUrl) {
        return "*Entregas que dependem de uma pessoa só — " + projectKey + "*\n" + riskText + portalLink(publicUrl, squadId);
    }

    private static String portalLink(String publicUrl, String squadId) {
        if (publicUrl == null || publicUrl.isBlank()) return "";
        String base = publicUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return "\nAbrir o painel: " + base + link(squadId);
    }

    static String formatHours(double h) {
        double r = Math.round(h * 10.0) / 10.0;
        return (r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r).replace('.', ',')) + "h";
    }

    /** Nome e sobrenome: o primeiro e o último nome ("Wanderson Alves Santos" -> "Wanderson Santos"). */
    static String shortName(String name) {
        String[] parts = (name == null ? "" : name.trim()).split("\\s+");
        if (parts.length <= 1) return parts.length == 1 ? parts[0] : "";
        return parts[0] + " " + parts[parts.length - 1];
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }
}
