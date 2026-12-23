package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.SquadWorklogSync;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.AcompanhamentoDto;
import com.agilespace.backend.dto.AcompanhamentoDto.DayMark;
import com.agilespace.backend.dto.AcompanhamentoDto.PersonView;
import com.agilespace.backend.dto.AcompanhamentoDto.RiskView;
import com.agilespace.backend.dto.AcompanhamentoDto.SprintProgress;
import com.agilespace.backend.dto.AcompanhamentoDto.SprintWork;
import com.agilespace.backend.dto.AcompanhamentoDto.SquadView;
import com.agilespace.backend.dto.AcompanhamentoDto.TrendView;
import com.agilespace.backend.dto.AcompanhamentoDto.TypeHours;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.repository.SquadWorklogSyncRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.text.Collator;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Horas lançadas no Jira por dia, pessoa e tarefa: lê do Jira (JQL {@code worklogDate}), guarda em
 * {@code squad_worklog_day} (V106) e monta a visão do gestor (painel Acompanhamento). O aviso diário
 * ({@link JiraHoursDigestService}) usa a mesma leitura, então aviso e tela mostram os mesmos números.
 *
 * <p>Só lê o Jira, nunca escreve. Uma busca paginada por squad cobre a janela inteira (não uma por dia), e a tela só
 * volta ao Jira quando o dado tem mais de {@code app.acompanhamento.refresh-ttl-minutes} (padrão 30). O dia de hoje
 * nunca entra: lançamentos do dia ainda estão abertos. Feriados e ausências de dia inteiro vêm do Sprint Planner
 * ({@link SquadCalendarService}); sem ele, só sábado e domingo ficam de fora.
 */
@Service
@Slf4j
public class SquadHoursService {

    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 20;
    /** Quantos dias úteis a leitura cobre sempre, para a tela de 5 ou 10 dias e o aviso usarem o mesmo dado. */
    public static final int WINDOW_BUSINESS_DAYS = 10;
    public static final int MAX_DAYS = 10;
    /** Com "Atualizar" a tela pede leitura nova do Jira, mas não antes de passados estes minutos da última (protege o Jira). */
    static final long FORCE_COOLDOWN_MINUTES = 2;
    /** A tendência compara este tanto de dias úteis recentes com o mesmo tanto antes deles. */
    static final int TREND_DAYS = 5;

    /** Uma linha de horas: pessoa, tarefa e dia. */
    public record WorklogRow(LocalDate day, String authorId, String authorName, String issueKey, String issueType, long seconds) { }

    /** Quem consulta o Jira: domínio e token. */
    public record Credentials(String domain, String token) { }

    private final SquadRepository squadRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final SquadMemberExclusionRepository exclusionRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final JiraService jiraService;
    private final SquadWorklogStore store;
    private final SquadWorklogDayRepository dayRepository;
    private final SquadWorklogSyncRepository syncRepository;
    private final ObjectMapper objectMapper;
    private final ZoneId zone;
    private final long ttlMinutes;
    private final SquadWorkInsightsService insightsService;
    private final SquadCalendarService calendarService;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "acompanhamento-jira");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    public SquadHoursService(SquadRepository squadRepository,
                             SquadMemberRepository squadMemberRepository,
                             SquadMemberExclusionRepository exclusionRepository,
                             ProjectMemberRoleRepository projectMemberRoleRepository,
                             UserJiraConfigRepository userJiraConfigRepository,
                             JiraService jiraService,
                             SquadWorklogStore store,
                             SquadWorklogDayRepository dayRepository,
                             SquadWorklogSyncRepository syncRepository,
                             SquadWorkInsightsService insightsService,
                             SquadCalendarService calendarService,
                             ObjectMapper objectMapper,
                             @Value("${app.jira-hours-digest.zone:America/Sao_Paulo}") String zone,
                             @Value("${app.acompanhamento.refresh-ttl-minutes:30}") long ttlMinutes) {
        this.squadRepository = squadRepository;
        this.squadMemberRepository = squadMemberRepository;
        this.exclusionRepository = exclusionRepository;
        this.projectMemberRoleRepository = projectMemberRoleRepository;
        this.userJiraConfigRepository = userJiraConfigRepository;
        this.jiraService = jiraService;
        this.store = store;
        this.dayRepository = dayRepository;
        this.syncRepository = syncRepository;
        this.insightsService = insightsService;
        this.calendarService = calendarService;
        this.objectMapper = objectMapper;
        this.zone = ZoneId.of(zone);
        this.ttlMinutes = Math.max(1, ttlMinutes);
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    // ---------- calendário ----------

    public static boolean isBusinessDay(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    /** Os {@code n} dias úteis anteriores a {@code today} (hoje fica de fora), do mais antigo ao mais recente. */
    public static List<LocalDate> lastBusinessDays(LocalDate today, int n) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate d = today.minusDays(1);
        while (out.size() < n) {
            if (isBusinessDay(d)) out.add(0, d);
            d = d.minusDays(1);
        }
        return out;
    }

    /** O Jira manda "2026-12-09T10:00:00.000-0300"; vira a data no fuso do portal. */
    public static LocalDate startedDay(String started, ZoneId zone) {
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

    // ---------- leitura do Jira ----------

    /**
     * Lê do Jira as horas entre {@code from} e {@code to} (inclusive), troca a janela guardada e devolve as linhas.
     * Se falhar, registra a falha (sem apagar o dado antigo) e relança.
     */
    public List<WorklogRow> refreshSquad(Squad squad, Credentials creds, LocalDate from, LocalDate to) {
        LocalDateTime now = LocalDateTime.now(zone);
        try {
            List<WorklogRow> rows = fetchRows(creds, squad.getJiraProjectKey(), from, to, rosterAccountIds(squad.getId()));
            store.replaceWindow(squad.getId(), from, to, rows, now);
            return rows;
        } catch (RuntimeException e) {
            try {
                store.markFailure(squad.getId(), now, e.getMessage());
            } catch (RuntimeException inner) {
                log.warn("[acompanhamento] não consegui registrar a falha de {}: {}", squad.getId(), inner.getMessage());
            }
            throw e;
        }
    }

    List<WorklogRow> fetchRows(Credentials creds, String projectKey, LocalDate from, LocalDate to) {
        return fetchRows(creds, projectKey, from, to, Set.of());
    }

    /** Contas do roster (minúsculas): o autor de um lançamento é gravado com a identificação que o roster já usa. */
    private Set<String> rosterAccountIds(String squadId) {
        Set<String> ids = new HashSet<>();
        for (SquadMember m : squadMemberRepository.findBySquadIdOrderByDisplayNameAsc(squadId)) {
            if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) ids.add(m.getJiraAccountId().trim().toLowerCase(Locale.ROOT));
        }
        return ids;
    }

    List<WorklogRow> fetchRows(Credentials creds, String projectKey, LocalDate from, LocalDate to, Set<String> rosterIds) {
        // O worklogDate do Jira usa o fuso de quem consulta: alarga um dia para cada lado e filtra pelo "started" abaixo.
        String jql = "project = \"" + projectKey.replace("\"", "") + "\" AND worklogDate >= \"" + from.minusDays(1)
                + "\" AND worklogDate <= \"" + to.plusDays(1) + "\"";
        Map<String, WorklogRow> acc = new LinkedHashMap<>();
        int startAt = 0;
        int total = Integer.MAX_VALUE;
        int page = 0;
        for (; page < MAX_PAGES && startAt < total; page++) {
            JiraSearchRequest req = new JiraSearchRequest();
            req.setDomain(creds.domain());
            req.setToken(creds.token());
            req.setJql(jql);
            req.setMaxResults(PAGE_SIZE);
            req.setStartAt(startAt);
            req.setFields(List.of("worklog", "issuetype"));
            ResponseEntity<String> resp = jiraService.searchIssues(req);
            if (!resp.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("O Jira respondeu " + resp.getStatusCode().value());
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
            for (JsonNode issue : issues) {
                String key = issue.path("key").asText("");
                JsonNode fields = issue.path("fields");
                String type = fields.path("issuetype").path("name").asText(null);
                JsonNode wlNode = fields.path("worklog");
                JsonNode worklogs = wlNode.path("worklogs");
                // A busca devolve só os primeiros 20 lançamentos de cada tarefa: se há mais, lê todos (senão subconta).
                int declared = wlNode.path("total").asInt(worklogs.size());
                if (declared > worklogs.size() && !key.isBlank()) {
                    List<JsonNode> all = jiraService.listWorklogs(creds.domain(), creds.token(), key);
                    addWorklogs(all, key, type, from, to, acc, rosterIds);
                } else {
                    List<JsonNode> list = new ArrayList<>();
                    worklogs.forEach(list::add);
                    addWorklogs(list, key, type, from, to, acc, rosterIds);
                }
            }
            startAt += issues.size();
        }
        if (startAt < total) {
            log.warn("[acompanhamento] {}: {} de {} tarefas lidas (limite de {} páginas); as horas podem estar incompletas.",
                    projectKey, startAt, total, MAX_PAGES);
        }
        return new ArrayList<>(acc.values());
    }

    void addWorklogs(List<JsonNode> worklogs, String issueKey, String issueType, LocalDate from, LocalDate to, Map<String, WorklogRow> into) {
        addWorklogs(worklogs, issueKey, issueType, from, to, into, Set.of());
    }

    /**
     * O Jira Server identifica a mesma pessoa por {@code name} (usuário) e por {@code key} (JIRAUSER…), e o roster pode ter
     * gravado qualquer um dos dois. O autor é gravado com o primeiro identificador (conta, usuário ou chave) que já é uma
     * conta do roster; se nenhum é, vale a mesma ordem que a leitura do time usa (conta, usuário, chave). Nunca por nome.
     */
    void addWorklogs(List<JsonNode> worklogs, String issueKey, String issueType, LocalDate from, LocalDate to,
                     Map<String, WorklogRow> into, Set<String> rosterIds) {
        for (JsonNode wl : worklogs) {
            LocalDate day = startedDay(wl.path("started").asText(""), zone);
            if (day == null || day.isBefore(from) || day.isAfter(to)) continue;
            JsonNode a = wl.path("author");
            List<String> candidates = new ArrayList<>();
            for (String f : new String[] {"accountId", "name", "key"}) {
                String v = a.path(f).asText("").trim();
                if (!v.isBlank() && !candidates.contains(v)) candidates.add(v);
            }
            if (candidates.isEmpty()) continue;
            String id = candidates.get(0);
            for (String c : candidates) {
                if (rosterIds.contains(c.toLowerCase(Locale.ROOT))) { id = c; break; }
            }
            String authorId = id.toLowerCase(Locale.ROOT);
            String name = firstNonBlank(a.path("displayName").asText(""), id);
            long seconds = wl.path("timeSpentSeconds").asLong(0);
            String k = day + "|" + authorId + "|" + issueKey;
            WorklogRow prev = into.get(k);
            into.put(k, prev == null
                    ? new WorklogRow(day, authorId, name, issueKey, issueType, seconds)
                    : new WorklogRow(day, authorId, prev.authorName(), issueKey, issueType, prev.seconds() + seconds));
        }
    }

    // ---------- credenciais ----------

    /**
     * Quem consulta o Jira: primeiro {@code preferredUserId} (quem abriu a tela), depois quem sincroniza a squad se for
     * da liderança, depois a liderança, e só por último quem sincroniza. Quem aparece nas horas não precisa de token.
     */
    public Credentials credentialsFor(Squad squad, Set<String> leaders, String preferredUserId) {
        List<String> candidates = new ArrayList<>();
        if (preferredUserId != null && !preferredUserId.isBlank()) candidates.add(preferredUserId);
        String owner = squad.getSyncOwnerUserId();
        if (owner != null && leaders.contains(owner) && !candidates.contains(owner)) candidates.add(owner);
        for (String l : leaders) if (!candidates.contains(l)) candidates.add(l);
        if (owner != null && !candidates.contains(owner)) candidates.add(owner);
        for (String uid : candidates) {
            UserJiraConfig c = userJiraConfigRepository.findById(uid).orElse(null);
            if (c == null || c.getToken() == null || c.getToken().isBlank()) continue;
            String domain = c.getDomain() != null && !c.getDomain().isBlank() ? c.getDomain() : squad.getJiraDomain();
            if (domain == null || domain.isBlank()) continue;
            return new Credentials(domain, c.getToken());
        }
        return null;
    }

    /** Fuso em que os dias úteis do painel e dos avisos são contados. */
    public ZoneId zone() {
        return zone;
    }

    public Set<String> leadershipUserIds(Squad squad) {
        Set<String> ids = new LinkedHashSet<>();
        for (ProjectMemberRole r : projectMemberRoleRepository.findByProjectId(squad.getJiraProjectKey())) {
            if (r.isLeadership() && r.getUserId() != null && !r.getUserId().isBlank()) ids.add(r.getUserId());
        }
        return ids;
    }

    // ---------- visão do gestor ----------

    /**
     * Monta a resposta para as squads em que a pessoa é liderança. {@code ledSquadIds} vem da autorização (vínculos com
     * liderança); aqui não se decide permissão. Atualiza do Jira só as squads com dado velho, em paralelo.
     */
    public AcompanhamentoDto overview(Collection<String> ledSquadIds, String callerUserId, int daysRequested) {
        return overview(ledSquadIds, callerUserId, daysRequested, LocalDateTime.now(zone), false);
    }

    /** Igual a {@link #overview(Collection, String, int)}, mas relê o Jira já se a última leitura tem mais de {@value #FORCE_COOLDOWN_MINUTES} minutos. */
    public AcompanhamentoDto overviewForced(Collection<String> ledSquadIds, String callerUserId, int daysRequested) {
        return overview(ledSquadIds, callerUserId, daysRequested, LocalDateTime.now(zone), true);
    }

    AcompanhamentoDto overview(Collection<String> ledSquadIds, String callerUserId, int daysRequested, LocalDateTime nowLocal) {
        return overview(ledSquadIds, callerUserId, daysRequested, nowLocal, false);
    }

    AcompanhamentoDto overview(Collection<String> ledSquadIds, String callerUserId, int daysRequested, LocalDateTime nowLocal, boolean force) {
        int n = Math.max(1, Math.min(MAX_DAYS, daysRequested));
        LocalDate today = nowLocal.toLocalDate();
        List<LocalDate> days = lastBusinessDays(today, n);
        List<LocalDate> window = lastBusinessDays(today, WINDOW_BUSINESS_DAYS);

        List<Squad> squads = resolveSquads(ledSquadIds);
        List<CompletableFuture<SquadView>> futures = new ArrayList<>();
        for (Squad s : squads) {
            futures.add(CompletableFuture.supplyAsync(() -> viewOf(s, callerUserId, days, window, nowLocal, force), pool));
        }
        List<SquadView> views = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                views.add(futures.get(i).join());
            } catch (RuntimeException e) {
                Squad s = squads.get(i);
                log.error("[acompanhamento] falha em {}: {}", s.getId(), e.getMessage());
                views.add(new SquadView(s.getId(), s.getName(), s.getJiraProjectKey(), "ERROR", null,
                        "Não foi possível montar esta squad agora. Tente de novo em instantes.", List.of(), null));
            }
        }
        views.sort(Comparator.comparing(v -> v.name() == null ? v.squadId() : v.name(), collator()));
        return new AcompanhamentoDto(nowLocal.atZone(zone).toOffsetDateTime().toString(), zone.getId(),
                days.stream().map(LocalDate::toString).toList(), views);
    }

    private List<Squad> resolveSquads(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Squad> all = squadRepository.findAll();
        List<Squad> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            if (id == null || id.isBlank()) continue;
            Squad found = all.stream().filter(s -> id.equalsIgnoreCase(s.getId())).findFirst()
                    .orElseGet(() -> all.stream().filter(s -> id.equalsIgnoreCase(s.getJiraProjectKey())).findFirst().orElse(null));
            if (found != null && seen.add(found.getId())) out.add(found);
        }
        return out;
    }

    private SquadView viewOf(Squad squad, String callerUserId, List<LocalDate> days, List<LocalDate> window, LocalDateTime now, boolean force) {
        List<SquadMember> roster = rosterOf(squad);
        if (squad.getJiraProjectKey() == null || squad.getJiraProjectKey().isBlank()) {
            return new SquadView(squad.getId(), squad.getName(), null, "NO_JIRA", null,
                    "Esta squad ainda não tem projeto do Jira configurado.",
                    people(roster, null, days, null, null, SquadCalendarService.Calendar.empty()), null);
        }
        LocalDate winFrom = window.get(0);
        LocalDate winTo = window.get(window.size() - 1);
        SquadCalendarService.Calendar cal = calendarService.forSquad(squad.getId(), winFrom, winTo);
        String status = "OK";
        String message = null;

        SquadWorklogSync sync = syncRepository.findById(squad.getId()).orElse(null);
        if (!isFresh(sync, winFrom, winTo, now, force)) {
            ReentrantLock lock = locks.computeIfAbsent(squad.getId(), k -> new ReentrantLock());
            if (!lock.tryLock()) {
                status = "REFRESHING";
                message = "Outra pessoa está atualizando esta squad. Tente de novo em instantes.";
            } else {
                try {
                    Credentials creds = credentialsFor(squad, leadershipUserIds(squad), callerUserId);
                    if (creds == null) {
                        status = "NO_TOKEN";
                        message = "Ninguém da liderança desta squad conectou o Jira no perfil (Meu perfil › Jira).";
                    } else {
                        try {
                            refreshSquad(squad, creds, winFrom, winTo);
                        } catch (RuntimeException e) {
                            log.warn("[acompanhamento] {} não atualizou: {}", squad.getId(), e.getMessage());
                            status = "ERROR";
                            message = "Não consegui ler o Jira agora. Confira o token em Meu perfil › Jira e tente de novo.";
                        }
                    }
                } finally {
                    lock.unlock();
                }
            }
            sync = syncRepository.findById(squad.getId()).orElse(null);
        }

        boolean known = sync != null && sync.getSyncedAt() != null && sync.getWindowFrom() != null && sync.getWindowTo() != null;
        String asOf = known ? sync.getSyncedAt().atZone(zone).toOffsetDateTime().toString() : null;
        // Dado antigo ainda vale, mas a tela precisa saber que ele está velho.
        if (known && !"OK".equals(status)) status = "STALE";
        if (!known) {
            if ("OK".equals(status)) status = "ERROR";
            return new SquadView(squad.getId(), squad.getName(), squad.getJiraProjectKey(), status, null,
                    message != null ? message : "As horas desta squad ainda não foram lidas do Jira.",
                    people(roster, null, days, null, null, cal), null);
        }

        List<SquadWorklogDay> rows = dayRepository.findBySquadIdAndWorkDayBetween(squad.getId(), days.get(0), days.get(days.size() - 1));
        SquadWorkInsightsService.Insights insights = insightsService.forSquad(squad);
        List<PersonView> people = withInsights(people(roster, rows, days, sync.getWindowFrom(), sync.getWindowTo(), cal), rows, insights);
        List<SquadWorklogDay> windowRows = dayRepository.findBySquadIdAndWorkDayBetween(squad.getId(), winFrom, winTo);
        TrendView trend = trendOf(roster, windowRows, window, cal, sync.getWindowFrom(), sync.getWindowTo());
        return new SquadView(squad.getId(), squad.getName(), squad.getJiraProjectKey(), status, asOf, message,
                people, null, typeMix(teamRows(roster, rows), null), insights.sprint(), insights.risks(),
                trend, progressOf(squad, insights, roster, now.toLocalDate()), holidaysOf(days, cal));
    }

    /** Feriados da squad entre os dias mostrados (para a tela marcar a coluna). */
    static List<DayMark> holidaysOf(List<LocalDate> days, SquadCalendarService.Calendar cal) {
        List<DayMark> out = new ArrayList<>();
        for (LocalDate d : days) if (cal.isHoliday(d)) out.add(DayMark.holiday(cal.holidayLabel(d), d.toString()));
        return out;
    }

    /** Andamento da sprint ativa; só existe se a sprint foi lida. Datas e feriados vêm do plano do Sprint Planner. */
    private SprintProgress progressOf(Squad squad, SquadWorkInsightsService.Insights insights, List<SquadMember> roster, LocalDate today) {
        if (insights.sprint() == null || insights.squadWork() == null) return null;
        try {
            var dates = calendarService.sprintDates(squad);
            LocalDate start = dates.map(SquadCalendarService.SprintDates::start).orElse(null);
            LocalDate end = dates.map(SquadCalendarService.SprintDates::end).orElse(null);
            SquadCalendarService.Calendar cal = start == null ? SquadCalendarService.Calendar.empty()
                    : calendarService.forSquad(squad.getId(), start, end);
            List<SquadWorkInsightsService.Capacity> people = new ArrayList<>();
            for (SquadMember m : roster) {
                Double cap = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : m.getSystemCalculatedCapacityHoursPerDay();
                people.add(new SquadWorkInsightsService.Capacity(m.getJiraAccountId().toLowerCase(Locale.ROOT), cap));
            }
            return SquadWorkInsightsService.progress(today, start, end, insights.squadWork(), people, cal);
        } catch (RuntimeException e) {
            log.warn("[acompanhamento] andamento da sprint de {} não calculado: {}", squad.getId(), e.getMessage());
            return null;
        }
    }

    /**
     * Soma da squad nos 5 dias úteis mais recentes contra os 5 anteriores (só pessoas do cadastro). Só existe se a
     * leitura guardada cobre os 10 dias úteis; senão {@code null} (nunca compara com um período sem leitura).
     */
    static TrendView trendOf(List<SquadMember> roster, List<SquadWorklogDay> windowRows, List<LocalDate> window,
                             SquadCalendarService.Calendar cal, LocalDate covFrom, LocalDate covTo) {
        if (window == null || window.size() < 2 * TREND_DAYS || covFrom == null || covTo == null) return null;
        int n = window.size();
        List<LocalDate> current = window.subList(n - TREND_DAYS, n);
        List<LocalDate> previous = window.subList(n - 2 * TREND_DAYS, n - TREND_DAYS);
        if (covFrom.isAfter(previous.get(0)) || covTo.isBefore(current.get(TREND_DAYS - 1))) return null;

        Map<String, Map<LocalDate, Long>> byAuthor = new LinkedHashMap<>();
        for (SquadWorklogDay r : windowRows) {
            byAuthor.computeIfAbsent(r.getAuthorId(), k -> new LinkedHashMap<>()).merge(r.getWorkDay(), r.getSeconds(), Long::sum);
        }
        double[] hours = new double[2];
        int[] expected = new int[2];
        int[] logged = new int[2];
        for (SquadMember m : roster) {
            String id = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            Map<LocalDate, Long> mine = byAuthor.getOrDefault(id, Map.of());
            for (int part = 0; part < 2; part++) {
                for (LocalDate d : part == 0 ? previous : current) {
                    long sec = mine.getOrDefault(d, 0L);
                    hours[part] += sec / 3600.0;
                    if (cal.isOff(id, d) || (sec == 0 && SquadCockpitService.foraDaSprint(m))) continue;
                    expected[part]++;
                    if (sec > 0) logged[part]++;
                }
            }
        }
        return new TrendView(current.get(0).toString(), current.get(TREND_DAYS - 1).toString(),
                previous.get(0).toString(), previous.get(TREND_DAYS - 1).toString(),
                round(hours[1]), round(hours[0]),
                expected[1] == 0 ? null : (int) Math.round(logged[1] * 100.0 / expected[1]),
                expected[0] == 0 ? null : (int) Math.round(logged[0] * 100.0 / expected[0]));
    }


    /**
     * Junta à tabela de horas: tipos de tarefa em que a pessoa lançou no período, tarefas da sprint e entregas em que
     * ela é a única responsável. Quem não tem leitura do Jira (horas nulas) fica sem esses blocos.
     */
    private List<PersonView> withInsights(List<PersonView> base, List<SquadWorklogDay> rows, SquadWorkInsightsService.Insights insights) {
        List<PersonView> out = new ArrayList<>();
        for (PersonView p : base) {
            String id = p.accountId() == null ? "" : p.accountId().toLowerCase(Locale.ROOT);
            List<TypeHours> types = typeMix(rows, id);
            SprintWork work = insights.byAccount().get(id);
            List<String> sole = insights.risks().stream().filter(r -> id.equals(r.ownerAccountId())).map(RiskView::parentKey).toList();
            out.add(new PersonView(p.accountId(), p.name(), p.capacityHoursPerDay(), p.hours(), p.total(), p.habit(),
                    p.zeroStreak(), types, work, sole, p.marks(), p.role()));
        }
        return out;
    }

    /** Horas por tipo de tarefa (maior primeiro; empate em ordem alfabética). {@code authorId == null}: a squad toda. */
    static List<TypeHours> typeMix(List<SquadWorklogDay> rows, String authorId) {
        if (rows == null) return List.of();
        Map<String, Long> seconds = new LinkedHashMap<>();
        for (SquadWorklogDay r : rows) {
            if (authorId != null && !authorId.equals(r.getAuthorId())) continue;
            String type = r.getIssueType() == null || r.getIssueType().isBlank() ? "Sem tipo" : r.getIssueType().trim();
            seconds.merge(type, r.getSeconds(), Long::sum);
        }
        List<TypeHours> out = new ArrayList<>();
        seconds.forEach((t, sec) -> out.add(new TypeHours(t, round(sec / 3600.0))));
        out.sort(Comparator.comparingDouble(TypeHours::hours).reversed().thenComparing(TypeHours::type, collator()));
        return out;
    }

    private boolean isFresh(SquadWorklogSync sync, LocalDate winFrom, LocalDate winTo, LocalDateTime now, boolean force) {
        if (sync == null || sync.getSyncedAt() == null || !SquadWorklogSync.OK.equals(sync.getStatus())) return false;
        if (sync.getWindowFrom() == null || sync.getWindowTo() == null) return false;
        if (sync.getWindowFrom().isAfter(winFrom) || sync.getWindowTo().isBefore(winTo)) return false;
        return sync.getSyncedAt().plusMinutes(force ? Math.min(ttlMinutes, FORCE_COOLDOWN_MINUTES) : ttlMinutes).isAfter(now);
    }

    private Set<String> excludedIds(String squadId) {
        Set<String> excluded = new HashSet<>();
        for (SquadMemberExclusion e : exclusionRepository.findBySquadId(squadId)) {
            if (e.getJiraAccountId() != null) excluded.add(e.getJiraAccountId().toLowerCase(Locale.ROOT));
        }
        return excluded;
    }

    /** Papéis que não lançam horas em tarefas: People Lead, Product Owner, SME e Agile Master. */
    static final Set<String> NAO_LANCAM_HORAS = Set.of("People Lead", "Product Owner", "SME", "Agile Master");

    /** Pessoas do roster (com conta do Jira, sem as excluídas) em ordem alfabética. */
    List<SquadMember> rosterOf(Squad squad) {
        Set<String> excluded = excludedIds(squad.getId());
        List<SquadMember> out = new ArrayList<>();
        for (SquadMember m : squadMemberRepository.findBySquadIdOrderByDisplayNameAsc(squad.getId())) {
            String acc = m.getJiraAccountId() == null ? "" : m.getJiraAccountId().toLowerCase(Locale.ROOT);
            // Sem conta do Jira (chave gerada: e-mail ou manual-...) a pessoa nunca terá horas lançadas: mostrar 0h seria alarme falso.
            if (acc.isBlank() || excluded.contains(acc) || PersonIdentity.isSyntheticId(acc)) continue;
            // Quem tem papel que não aponta horas em tarefa (PL, PO, SME, AM) não entra: 0h deles não é alarme.
            if (NAO_LANCAM_HORAS.contains(RoleNames.canonical(m.getRole()))) continue;
            out.add(m);
        }
        out.sort(Comparator.comparing(SquadHoursService::displayName, collator()));
        return out;
    }

    /**
     * {@code rows == null}: dado não lido; as horas ficam nulas (a tela mostra "—", nunca 0h). Dia fora da janela que a
     * última leitura cobriu também fica nulo.
     */
    private List<PersonView> people(List<SquadMember> roster, List<SquadWorklogDay> rows, List<LocalDate> days,
                                    LocalDate covFrom, LocalDate covTo, SquadCalendarService.Calendar cal) {
        Map<String, Map<LocalDate, Long>> byAuthor = new LinkedHashMap<>();
        if (rows != null) {
            for (SquadWorklogDay r : rows) {
                byAuthor.computeIfAbsent(r.getAuthorId(), k -> new LinkedHashMap<>()).merge(r.getWorkDay(), r.getSeconds(), Long::sum);
            }
        }
        List<PersonView> out = new ArrayList<>();
        for (SquadMember m : roster) {
            Double cap = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : m.getSystemCalculatedCapacityHoursPerDay();
            if (cap != null && cap <= 0) cap = null;
            String accLower = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            List<DayMark> marks = marksOf(accLower, days, cal);
            if (rows == null) {
                out.add(new PersonView(m.getJiraAccountId(), displayName(m), cap, nulls(days.size()), 0, "UNKNOWN", 0,
                        List.of(), null, List.of(), marks, RoleNames.canonical(m.getRole())));
                continue;
            }
            Map<LocalDate, Long> mine = byAuthor.getOrDefault(m.getJiraAccountId().toLowerCase(Locale.ROOT), Map.of());
            List<Double> hours = new ArrayList<>();
            for (LocalDate d : days) {
                boolean covered = !d.isBefore(covFrom) && !d.isAfter(covTo);
                hours.add(covered ? round(mine.getOrDefault(d, 0L) / 3600.0) : null);
            }
            double total = round(hours.stream().filter(java.util.Objects::nonNull).mapToDouble(Double::doubleValue).sum());
            // Capacidade 0 = fora da sprint: não se espera hora desta pessoa, então 0h não é falta de lançamento.
            boolean fora = SquadCockpitService.foraDaSprint(m);
            out.add(new PersonView(m.getJiraAccountId(), displayName(m), cap, hours, total, fora && total == 0 ? "AWAY" : habitOf(hours, marks),
                    fora ? 0 : zeroStreak(hours, marks), List.of(), null, List.of(), marks, RoleNames.canonical(m.getRole())));
        }
        return out;
    }

    /** Uma marca por dia mostrado: feriado da squad, ausência da pessoa ou {@code null}. Sem calendário, lista vazia. */
    static List<DayMark> marksOf(String accountIdLower, List<LocalDate> days, SquadCalendarService.Calendar cal) {
        if (cal == null || (cal.holidays().isEmpty() && cal.absences().isEmpty())) return List.of();
        List<DayMark> out = new ArrayList<>();
        for (LocalDate d : days) {
            if (cal.isHoliday(d)) {
                out.add(DayMark.holiday(cal.holidayLabel(d), d.toString()));
            } else if (cal.isAbsent(accountIdLower, d)) {
                out.add(DayMark.absence(cal.absenceOf(accountIdLower, d), d.toString()));
            } else {
                out.add(null);
            }
        }
        return out;
    }

    /** Só as horas de quem está no time: quem lança em tarefa da squad sem ser do time (revisão, apoio) fica de fora. */
    static List<SquadWorklogDay> teamRows(List<SquadMember> roster, List<SquadWorklogDay> rows) {
        Set<String> inRoster = new HashSet<>();
        for (SquadMember m : roster) inRoster.add(m.getJiraAccountId().toLowerCase(Locale.ROOT));
        return rows.stream().filter(r -> inRoster.contains(r.getAuthorId())).toList();
    }

    // ---------- regras de leitura (hábito e lacunas) ----------

    /**
     * Descreve o padrão sem pontuar: DAILY lança em pelo menos 80% dos dias; BATCH concentra tudo em até 2 dias (e é
     * mais de 1 dia no período); IRREGULAR é o resto; NONE não lançou nada no período.
     */
    static String habitOf(List<Double> all) {
        return habitOf(all, List.of());
    }

    /**
     * Igual a {@link #habitOf(List)}, mas feriado e ausência com 0h não contam como dia em que devia lançar (um dia
     * marcado em que a pessoa lançou continua contando). Período todo marcado: AWAY.
     */
    static String habitOf(List<Double> all, List<DayMark> marks) {
        List<Double> known = all.stream().filter(java.util.Objects::nonNull).toList();
        if (known.isEmpty()) return "UNKNOWN";
        List<Double> hours = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i) != null && !offAndEmpty(all, marks, i)) hours.add(all.get(i));
        }
        int n = hours.size();
        if (n == 0) return "AWAY";
        int withHours = (int) hours.stream().filter(h -> h > 0).count();
        if (withHours == 0) return "NONE";
        if (withHours >= Math.ceil(n * 0.8)) return "DAILY";
        if (withHours <= 2 && n >= 4) return "BATCH";
        return "IRREGULAR";
    }

    /** Dias úteis seguidos com 0h até o último dia da janela. */
    static int zeroStreak(List<Double> hours) {
        return zeroStreak(hours, List.of());
    }

    /** Igual a {@link #zeroStreak(List)}, mas pula feriado e ausência com 0h (não quebram nem aumentam a sequência). */
    static int zeroStreak(List<Double> hours, List<DayMark> marks) {
        int streak = 0;
        for (int i = hours.size() - 1; i >= 0 && hours.get(i) != null && hours.get(i) == 0; i--) {
            if (!offAndEmpty(hours, marks, i)) streak++;
        }
        return streak;
    }

    private static boolean offAndEmpty(List<Double> hours, List<DayMark> marks, int i) {
        return marks != null && i < marks.size() && marks.get(i) != null && hours.get(i) != null && hours.get(i) == 0;
    }

    private static List<Double> nulls(int n) {
        List<Double> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(null);
        return l;
    }

    private static double round(double h) {
        return Math.round(h * 100.0) / 100.0;
    }

    static String displayName(SquadMember m) {
        return m.getDisplayName() != null && !m.getDisplayName().isBlank() ? m.getDisplayName() : m.getJiraAccountId();
    }

    /** Ordem alfabética do português (sem diferenciar acento nem caixa). */
    public static Collator collator() {
        Collator c = Collator.getInstance(new Locale("pt", "BR"));
        c.setStrength(Collator.PRIMARY);
        return c;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }
}
