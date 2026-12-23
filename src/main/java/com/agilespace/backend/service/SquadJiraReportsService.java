package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Relatórios ágeis do Jira para a tela da squad: Burndown, Burnup, Relatório de sprint, Velocidade, Fluxo cumulativo,
 * Gráfico de controle e os relatórios de épico e de versão. Os dados saem das mesmas consultas que a página
 * "Relatórios" do Jira usa ({@code /rest/greenhopper/1.0/rapid/charts/*}), com o quadro guardado na squad
 * ({@code rapid_view_id}), e voltam já reduzidos às séries que a tela desenha (ver {@link JiraReportMath}).
 *
 * <p>Só leitura. Usa o token do Jira de quem abre a tela; sem token, o de quem responde pela sincronização da squad.
 * O resultado fica alguns minutos em memória por squad, porque as consultas de Fluxo cumulativo e Controle trazem o
 * histórico inteiro do quadro.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadJiraReportsService {

    static final long TTL_LIGHT_MS = 5 * 60_000L;
    static final long TTL_HEAVY_MS = 30 * 60_000L;
    static final int MAX_CACHE_ENTRIES = 400;
    static final int DEFAULT_DAYS = 90;
    static final int MAX_DAYS = 365;
    static final int MAX_LIST = 60;
    /** Itens da sprint são gravados como adicionados ao iniciá-la, até alguns minutos após o horário marcado. */
    static final long START_GRACE_MS = 5 * 60_000L;
    private static final String BASE = "/rest/greenhopper/1.0/";
    private static final long DAY_MS = 86_400_000L;

    private final SquadService squadService;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final JiraService jiraService;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    private record CacheEntry(long expiresAt, Map<String, Object> value) {}

    /** Quadro e credenciais resolvidos para uma chamada. */
    record Board(String squadId, String rapidViewId, String domain, String token) {}

    // ------------------------------------------------------------------ listas

    public Map<String, Object> sprints(String squadId, String userId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "sprints", TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "sprintquery/" + b.rapidViewId() + "?includeHistoricSprints=false&includeFutureSprints=false");
            List<Map<String, Object>> list = new ArrayList<>();
            for (JsonNode s : root.path("sprints")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.path("id").asLong());
                item.put("name", s.path("name").asText(""));
                item.put("state", s.path("state").asText(""));
                list.add(item);
            }
            Collections.reverse(list);
            return Map.of("sprints", limit(list));
        });
    }

    public Map<String, Object> epics(String squadId, String userId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "epics", TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "xboard/plan/backlog/epics.json?rapidViewId=" + b.rapidViewId());
            List<Map<String, Object>> list = new ArrayList<>();
            for (JsonNode e : root.path("epics")) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", e.path("key").asText(""));
                String label = e.path("epicLabel").asText("");
                item.put("name", label.isBlank() ? e.path("summary").asText("") : label);
                item.put("done", e.path("done").asBoolean(false));
                list.add(item);
            }
            Collections.reverse(list);
            return Map.of("epics", limit(list));
        });
    }

    public Map<String, Object> versions(String squadId, String userId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "versions", TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "xboard/plan/backlog/versions.json?rapidViewId=" + b.rapidViewId());
            List<Map<String, Object>> list = new ArrayList<>();
            root.path("versionData").path("versionsPerProject").forEach(project -> project.forEach(v -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", v.path("id").asLong());
                item.put("name", v.path("name").asText(""));
                item.put("released", v.path("released").asBoolean(false));
                list.add(item);
            }));
            Collections.reverse(list);
            return Map.of("versions", limit(list));
        });
    }

    // ------------------------------------------------------------------ sprint

    /** Burndown e Burnup saem da mesma consulta: restante, concluído e escopo ao longo da sprint. */
    public Map<String, Object> sprintProgress(String squadId, String userId, long sprintId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "sprint-progress:" + sprintId, TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "rapid/charts/scopechangeburndownchart.json?rapidViewId=" + b.rapidViewId() + "&sprintId=" + sprintId);
            long now = root.path("now").asLong(System.currentTimeMillis());
            long start = root.path("startTime").asLong(now);
            long plannedEnd = root.path("endTime").asLong(now);
            long complete = root.path("completeTime").asLong(0);
            long to = complete > 0 ? complete : now;
            JsonNode stat = root.path("statisticField");
            boolean timeTracking = "timeestimate".equals(stat.path("fieldId").asText());
            long activated = root.path("activatedTime").asLong(0);
            List<JiraReportMath.Point> points = JiraReportMath.replay(root.path("changes"), start, Math.max(start, to), timeTracking,
                    Math.max(start, activated) + START_GRACE_MS);
            long guideEnd = Math.max(plannedEnd, start);
            List<JiraReportMath.Interval> off = JiraReportMath.nonWorking(root.path("workRateData"), start, Math.max(guideEnd, to));
            List<JiraReportMath.Interval> offGuide = new ArrayList<>();
            for (JiraReportMath.Interval i : off) {
                long e = Math.min(i.end(), guideEnd);
                if (e > i.start()) offGuide.add(new JiraReportMath.Interval(i.start(), e));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sprintId", sprintId);
            out.put("unit", unit(stat));
            out.put("statisticName", stat.path("name").asText(""));
            out.put("timeTracking", timeTracking);
            out.put("startTime", start);
            out.put("endTime", plannedEnd);
            out.put("completeTime", complete > 0 ? complete : null);
            out.put("now", now);
            out.put("points", JiraReportMath.downsampleDaily(points, zone(root)));
            out.put("guideline", JiraReportMath.guideline(points.get(0).remaining(), start, guideEnd, offGuide));
            out.put("nonWorking", off);
            return out;
        });
    }

    public Map<String, Object> sprintReport(String squadId, String userId, long sprintId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "sprint-report:" + sprintId, TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "rapid/charts/sprintreport?rapidViewId=" + b.rapidViewId() + "&sprintId=" + sprintId);
            JsonNode contents = root.path("contents");
            JsonNode entity = contents.path("entityData");
            JsonNode added = contents.path("issueKeysAddedDuringSprint");
            Map<String, Object> out = new LinkedHashMap<>();
            Map<String, Object> sprint = new LinkedHashMap<>();
            JsonNode s = root.path("sprint");
            for (String f : List.of("id", "name", "state", "goal", "startDate", "endDate", "completeDate",
                    "isoStartDate", "isoEndDate", "isoCompleteDate")) {
                if (s.hasNonNull(f)) sprint.put(f, s.get(f).isNumber() ? s.get(f).asLong() : s.get(f).asText());
            }
            out.put("sprint", sprint);
            boolean duration = false;
            List<Map<String, Object>> issues = new ArrayList<>();
            Map<String, Object> groups = new LinkedHashMap<>();
            String[][] defs = {
                    {"completed", "completedIssues", "completedIssuesEstimateSum"},
                    {"notCompleted", "issuesNotCompletedInCurrentSprint", "issuesNotCompletedEstimateSum"},
                    {"removed", "puntedIssues", "puntedIssuesEstimateSum"},
                    {"completedElsewhere", "issuesCompletedInAnotherSprint", "issuesCompletedInAnotherSprintEstimateSum"},
            };
            for (String[] def : defs) {
                JsonNode list = contents.path(def[1]);
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("count", list.size());
                g.put("estimate", contents.path(def[2]).path("value").asDouble(0));
                groups.put(def[0], g);
                for (JsonNode i : list) {
                    JsonNode est = i.path("estimateStatistic");
                    if (est.path("statFieldId").asText("").startsWith("time")) duration = true;
                    Map<String, Object> item = new LinkedHashMap<>();
                    String key = i.path("key").asText("");
                    item.put("key", key);
                    item.put("summary", i.path("summary").asText(""));
                    item.put("type", entity.path("types").path(i.path("typeId").asText()).path("typeName").asText(""));
                    item.put("status", entity.path("statuses").path(i.path("statusId").asText()).path("statusName").asText(""));
                    item.put("assignee", i.path("assigneeName").asText(""));
                    item.put("estimate", est.path("statFieldValue").has("value") ? est.path("statFieldValue").get("value").asDouble() : null);
                    item.put("group", def[0]);
                    item.put("addedDuringSprint", added.path(key).asBoolean(false));
                    issues.add(item);
                }
            }
            out.put("unit", duration ? "seconds" : "number");
            out.put("groups", groups);
            out.put("addedDuringSprint", added.size());
            out.put("issues", issues);
            return out;
        });
    }

    public Map<String, Object> velocity(String squadId, String userId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "velocity", TTL_LIGHT_MS, refresh, () -> {
            JsonNode root = get(b, "rapid/charts/velocity.json?rapidViewId=" + b.rapidViewId());
            JsonNode estimation = get(b, "rapidviewconfig/estimation.json?rapidViewId=" + b.rapidViewId());
            JsonNode stat = estimation.path("currentEstimationStatistic");
            JsonNode entries = root.path("velocityStatEntries");
            List<Map<String, Object>> list = new ArrayList<>();
            double total = 0;
            for (JsonNode s : root.path("sprints")) {
                JsonNode e = entries.path(s.path("id").asText());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.path("id").asLong());
                item.put("name", s.path("name").asText(""));
                item.put("state", s.path("state").asText(""));
                item.put("estimated", e.path("estimated").path("value").asDouble(0));
                double completed = e.path("completed").path("value").asDouble(0);
                item.put("completed", completed);
                total += completed;
                list.add(item);
            }
            Collections.reverse(list); // o Jira manda da mais nova para a mais antiga
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("unit", unit(stat));
            out.put("statisticName", stat.path("name").asText(""));
            String source = "jira";
            String reason = null;
            if (list.isEmpty()) {
                // O gráfico de velocidade do Jira volta vazio em alguns quadros mesmo com muitas sprints encerradas.
                // Nesse caso a velocidade sai dos relatórios de sprint das últimas encerradas (que o Jira responde).
                List<Long> closed = closedSprintIds(b);
                if (closed.isEmpty()) {
                    reason = "sem-encerradas";
                } else {
                    list = velocityFromSprintReports(squadId, userId, closed, refresh);
                    total = list.stream().mapToDouble(i -> (Double) i.get("completed")).sum();
                    if (list.isEmpty()) reason = "jira-sem-velocidade";
                    else source = "relatorios-de-sprint";
                }
            }
            out.put("sprints", list);
            out.put("averageCompleted", list.isEmpty() ? 0 : total / list.size());
            out.put("source", source);
            if (reason != null) out.put("reason", reason);
            return out;
        });
    }

    /** Quantas sprints encerradas entram na velocidade montada a partir dos relatórios de sprint. */
    static final int VELOCITY_FALLBACK_SPRINTS = 5;

    /** Ids das sprints encerradas do quadro, da mais nova para a mais antiga (id maior = mais nova). */
    private List<Long> closedSprintIds(Board b) {
        JsonNode root = get(b, "sprintquery/" + b.rapidViewId() + "?includeHistoricSprints=false&includeFutureSprints=false");
        List<Long> ids = new ArrayList<>();
        for (JsonNode s : root.path("sprints")) {
            if ("CLOSED".equalsIgnoreCase(s.path("state").asText(""))) ids.add(s.path("id").asLong());
        }
        ids.sort(Comparator.reverseOrder());
        return ids;
    }

    /**
     * Comprometido e concluído de cada sprint a partir do relatório de sprint: concluído = o que terminou; comprometido =
     * o que já estava na sprint no início (o que terminou, o que ficou e o que saiu, sem o que entrou depois).
     * Da mais antiga para a mais nova, como a resposta do Jira. Sprint que o Jira não responde é pulada.
     */
    private List<Map<String, Object>> velocityFromSprintReports(String squadId, String userId, List<Long> closedNewestFirst, boolean refresh) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Long id : tentar(closedNewestFirst, VELOCITY_FALLBACK_SPRINTS)) {
            if (out.size() >= VELOCITY_FALLBACK_SPRINTS) break;
            try {
                Map<String, Object> report = sprintReport(squadId, userId, id, refresh);
                @SuppressWarnings("unchecked")
                Map<String, Object> groups = (Map<String, Object>) report.get("groups");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> issues = (List<Map<String, Object>>) report.get("issues");
                double completed = groupEstimate(groups, "completed");
                double committed = 0;
                for (Map<String, Object> i : issues) {
                    if (Boolean.TRUE.equals(i.get("addedDuringSprint"))) continue;
                    String g = String.valueOf(i.get("group"));
                    if (!List.of("completed", "notCompleted", "removed").contains(g)) continue;
                    Object est = i.get("estimate");
                    if (est instanceof Number n) committed += n.doubleValue();
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> sprint = (Map<String, Object>) report.get("sprint");
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", id);
                item.put("name", String.valueOf(sprint.getOrDefault("name", "")));
                item.put("state", "CLOSED");
                item.put("estimated", committed);
                item.put("completed", completed);
                out.add(item);
            } catch (RuntimeException e) {
                log.warn("[jira-reports] velocidade: sprint {} sem relatório: {}", id, e.getMessage());
            }
        }
        Collections.reverse(out);
        return out;
    }

    static final int COMPARISON_SPRINTS = 6;

    /**
     * Sprint sem relatório é pulada, mas não sem fim: um quadro antigo tem centenas de sprints encerradas, e com o Jira
     * fora do ar cada uma seria mais uma chamada perdida.
     */
    static List<Long> tentar(List<Long> maisNovasPrimeiro, int quantas) {
        return maisNovasPrimeiro.subList(0, Math.min(maisNovasPrimeiro.size(), quantas * 2));
    }

    /**
     * Comparação das últimas sprints encerradas, lado a lado, a partir do relatório de sprint de cada uma: o que foi
     * combinado, o que entrou e saiu depois, o que terminou e o que ficou, em estimativa e em itens. Da mais antiga para a
     * mais nova. Sprint que o Jira não responde é pulada.
     */
    public Map<String, Object> sprintComparison(String squadId, String userId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "sprint-comparison", TTL_LIGHT_MS, refresh, () -> {
            List<Map<String, Object>> sprints = new ArrayList<>();
            boolean seconds = false;
            for (Long id : tentar(closedSprintIds(b), COMPARISON_SPRINTS)) {
                if (sprints.size() >= COMPARISON_SPRINTS) break;
                try {
                    Map<String, Object> report = sprintReport(squadId, userId, id, refresh);
                    if ("seconds".equals(report.get("unit"))) seconds = true;
                    sprints.add(comparisonItem(id, report));
                } catch (RuntimeException e) {
                    log.warn("[jira-reports] comparação: sprint {} sem relatório: {}", id, e.getMessage());
                }
            }
            Collections.reverse(sprints);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("unit", seconds ? "seconds" : "number");
            out.put("sprints", sprints);
            return out;
        });
    }

    /** Conta pura de uma sprint (testável): tudo sai do relatório de sprint que o Jira devolveu. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> comparisonItem(long id, Map<String, Object> report) {
        Map<String, Object> groups = (Map<String, Object>) report.get("groups");
        List<Map<String, Object>> issues = (List<Map<String, Object>>) report.get("issues");
        Map<String, Object> sprint = (Map<String, Object>) report.getOrDefault("sprint", Map.of());
        double committed = 0, added = 0;
        int itemsCommitted = 0, itemsAdded = 0, itemsDone = 0, itemsRemoved = 0, itemsCarried = 0, bugsDone = 0, unestimated = 0;
        for (Map<String, Object> i : issues) {
            String g = String.valueOf(i.get("group"));
            boolean addedLater = Boolean.TRUE.equals(i.get("addedDuringSprint"));
            Object est = i.get("estimate");
            double e = est instanceof Number n ? n.doubleValue() : 0;
            if (!(est instanceof Number)) unestimated++;
            if ("completed".equals(g)) {
                itemsDone++;
                if (String.valueOf(i.get("type")).toLowerCase(Locale.ROOT).contains("bug")) bugsDone++;
            }
            if ("notCompleted".equals(g)) itemsCarried++;
            if ("removed".equals(g)) itemsRemoved++;
            if (!List.of("completed", "notCompleted", "removed").contains(g)) continue;
            if (addedLater) {
                added += e;
                itemsAdded++;
            } else {
                committed += e;
                itemsCommitted++;
            }
        }
        double completed = groupEstimate(groups, "completed");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("name", String.valueOf(sprint.getOrDefault("name", "")));
        item.put("startDate", sprint.get("isoStartDate") != null ? sprint.get("isoStartDate") : sprint.get("startDate"));
        item.put("endDate", sprint.get("isoEndDate") != null ? sprint.get("isoEndDate") : sprint.get("endDate"));
        item.put("unit", report.get("unit"));
        item.put("committed", committed);
        item.put("added", added);
        item.put("removed", groupEstimate(groups, "removed"));
        item.put("completed", completed);
        item.put("carried", groupEstimate(groups, "notCompleted"));
        item.put("completionPct", committed > 0 ? Math.round(completed * 1000 / committed) / 10.0 : null);
        item.put("itemsCommitted", itemsCommitted);
        item.put("itemsAdded", itemsAdded);
        item.put("itemsRemoved", itemsRemoved);
        item.put("itemsDone", itemsDone);
        item.put("itemsCarried", itemsCarried);
        item.put("bugsDone", bugsDone);
        item.put("itemsUnestimated", unestimated);
        return item;
    }

    private static double groupEstimate(Map<String, Object> groups, String name) {
        Object g = groups == null ? null : groups.get(name);
        if (g instanceof Map<?, ?> m && m.get("estimate") instanceof Number n) return n.doubleValue();
        return 0;
    }

    // ------------------------------------------------------------------ quadro inteiro

    public Map<String, Object> cumulativeFlow(String squadId, String userId, Integer days, boolean refresh) {
        Board b = board(squadId, userId);
        int window = clampDays(days);
        return cached(b, "cfd:" + window, TTL_HEAVY_MS, refresh, () -> {
            JsonNode config = boardConfig(b);
            StringBuilder q = new StringBuilder("rapid/charts/cumulativeflowdiagram.json?rapidViewId=" + b.rapidViewId());
            for (JsonNode s : config.path("swimlanes")) q.append("&swimlaneId=").append(s.path("id").asLong());
            for (JsonNode c : config.path("columns")) q.append("&columnId=").append(c.path("id").asLong());
            JsonNode root = get(b, q.toString());
            List<String> columns = new ArrayList<>();
            for (JsonNode c : root.path("columns")) columns.add(c.path("name").asText("").trim());
            long now = root.path("now").asLong(System.currentTimeMillis());
            long from = Math.max(now - window * DAY_MS, root.path("firstChangeTime").asLong(0));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("columns", columns);
            out.put("days", JiraReportMath.cumulativeFlow(root.path("columnChanges"), columns.size(), from, now, JiraReportMath.DEFAULT_ZONE));
            out.put("windowDays", window);
            return out;
        });
    }

    public Map<String, Object> controlChart(String squadId, String userId, Integer days, boolean refresh) {
        Board b = board(squadId, userId);
        int window = clampDays(days);
        return cached(b, "control:" + window, TTL_HEAVY_MS, refresh, () -> {
            JsonNode config = boardConfig(b);
            StringBuilder q = new StringBuilder("rapid/charts/controlchart.json?rapidViewId=" + b.rapidViewId());
            for (JsonNode s : config.path("swimlanes")) q.append("&swimlaneId=").append(s.path("id").asLong());
            JsonNode root = get(b, q.toString());
            List<String> columns = new ArrayList<>();
            for (JsonNode c : root.path("columns")) columns.add(c.path("name").asText("").trim());
            long now = root.path("currentTime").asLong(System.currentTimeMillis());
            List<JiraReportMath.ControlPoint> points = JiraReportMath.controlPoints(root.path("issues"), columns.size(),
                    now - window * DAY_MS, now, 600);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("columns", columns);
            out.put("points", points);
            out.put("averageDays", JiraReportMath.average(points));
            out.put("medianDays", JiraReportMath.median(points));
            out.put("windowDays", window);
            return out;
        });
    }

    // ------------------------------------------------------------------ épico e versão

    public Map<String, Object> epicReport(String squadId, String userId, String epicKey, boolean refresh) {
        String key = requireIssueKey(epicKey);
        Board b = board(squadId, userId);
        return cached(b, "epic:" + key, TTL_LIGHT_MS, refresh, () -> {
            String q = "?rapidViewId=" + b.rapidViewId() + "&epicKey=" + enc(key);
            JsonNode progress = get(b, "rapid/charts/epicprogresschart" + q);
            JsonNode burndown = get(b, "rapid/charts/epicburndownchart" + q);
            Map<String, Object> out = scopeReport(progress, burndown);
            out.put("key", key);
            out.put("name", progress.path("epicSummary").asText(""));
            return out;
        });
    }

    public Map<String, Object> versionReport(String squadId, String userId, long versionId, boolean refresh) {
        Board b = board(squadId, userId);
        return cached(b, "version:" + versionId, TTL_LIGHT_MS, refresh, () -> {
            String q = "?rapidViewId=" + b.rapidViewId() + "&versionId=" + versionId;
            JsonNode progress = get(b, "rapid/charts/versionprogresschart" + q);
            JsonNode burndown = get(b, "rapid/charts/releaseburndownchart" + q);
            Map<String, Object> out = scopeReport(progress, burndown);
            JsonNode v = progress.path("version");
            out.put("id", versionId);
            out.put("name", v.path("name").asText(""));
            out.put("released", v.path("released").asBoolean(false));
            if (v.hasNonNull("releaseDate")) out.put("releaseDate", v.get("releaseDate").asLong());
            return out;
        });
    }

    /**
     * Parte comum de épico e versão: a evolução do escopo e do concluído (relatório) e as barras por sprint
     * (burndown): quanto restava no início, quanto foi concluído e quanto de escopo entrou em cada sprint.
     */
    private Map<String, Object> scopeReport(JsonNode progress, JsonNode burndown) {
        long now = progress.path("now").asLong(System.currentTimeMillis());
        var sorted = JiraReportMath.sortChanges(progress.path("changes"));
        long from = sorted.isEmpty() ? now : sorted.firstKey() - 1;
        List<JiraReportMath.Point> points = JiraReportMath.replay(progress.path("changes"), from, now, false);
        JiraReportMath.Point last = points.get(points.size() - 1);

        long bNow = burndown.path("now").asLong(now);
        var bSorted = JiraReportMath.sortChanges(burndown.path("changes"));
        long bFrom = bSorted.isEmpty() ? bNow : bSorted.firstKey() - 1;
        List<JiraReportMath.Point> full = JiraReportMath.replay(burndown.path("changes"), bFrom, bNow, false);
        List<Map<String, Object>> bars = new ArrayList<>();
        for (JsonNode s : burndown.path("sprints")) {
            long start = s.path("startTime").asLong(0);
            long end = Math.min(s.path("endTime").asLong(bNow), bNow);
            if (start <= 0 || end <= bFrom || start >= bNow) continue;
            JiraReportMath.Point a = JiraReportMath.at(full, Math.max(start, bFrom));
            JiraReportMath.Point z = JiraReportMath.at(full, end);
            double completed = z.completed() - a.completed();
            double scopeChange = z.scope() - a.scope();
            boolean active = "ACTIVE".equalsIgnoreCase(s.path("state").asText());
            int doneIssues = z.issuesDone() - a.issuesDone();
            int addedIssues = z.issues() - a.issues();
            if (!active && completed == 0 && scopeChange == 0 && doneIssues == 0 && addedIssues == 0) continue;
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("id", s.path("id").asLong());
            bar.put("name", s.path("name").asText(""));
            bar.put("state", s.path("state").asText(""));
            bar.put("remainingStart", a.remaining());
            bar.put("completed", completed);
            bar.put("scopeChange", scopeChange);
            bar.put("remainingEnd", z.remaining());
            bar.put("issuesOpenStart", a.issues() - a.issuesDone());
            bar.put("issuesDone", doneIssues);
            bar.put("issuesAdded", addedIssues);
            bars.add(bar);
        }
        if (bars.size() > 12) bars = new ArrayList<>(bars.subList(bars.size() - 12, bars.size()));

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("issues", last.issues());
        totals.put("issuesDone", last.issuesDone());
        totals.put("issuesUnestimated", last.issuesUnestimated());
        totals.put("scope", last.scope());
        totals.put("completed", last.completed());
        totals.put("remaining", last.remaining());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unit", unit(progress.path("statisticField")));
        out.put("statisticName", progress.path("statisticField").path("name").asText(""));
        out.put("now", now);
        out.put("points", JiraReportMath.downsampleDaily(points, zone(progress)));
        out.put("totals", totals);
        out.put("sprints", bars);
        return out;
    }

    // ------------------------------------------------------------------ apoio

    Board board(String squadId, String userId) {
        Squad squad = squadService.getSquad(squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad não encontrada."));
        String rapidViewId = squad.getRapidViewId() == null ? "" : squad.getRapidViewId().trim();
        if (!rapidViewId.matches("\\d{1,12}")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Esta squad ainda não tem o quadro do Jira definido. Escolha o quadro na aba Quadro para ver os relatórios.");
        }
        UserJiraConfig cfg = userId == null ? null : userJiraConfigRepository.findById(userId).orElse(null);
        if (cfg == null || isBlank(cfg.getToken())) {
            String owner = squad.getSyncOwnerUserId();
            cfg = isBlank(owner) ? null : userJiraConfigRepository.findById(owner).orElse(null);
        }
        if (cfg == null || isBlank(cfg.getToken())) {
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY,
                    "Configure seu Token de Acesso do Jira em Conexão Jira para ver os relatórios.");
        }
        // Mesmo critério da sincronização: o token vale para o domínio salvo na conta de quem o cadastrou.
        String domain = !isBlank(cfg.getDomain()) ? cfg.getDomain() : squad.getJiraDomain();
        if (isBlank(domain)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta squad não tem o endereço do Jira definido.");
        }
        return new Board(squadId, rapidViewId, domain, cfg.getToken());
    }

    /** Colunas e raias do quadro: as consultas de Fluxo cumulativo e Controle só devolvem dados com esses ids. */
    private JsonNode boardConfig(Board b) {
        return get(b, "xboard/config.json?rapidViewId=" + b.rapidViewId()).path("currentViewConfig");
    }

    JsonNode get(Board b, String pathAndQuery) {
        URI uri;
        try {
            uri = new URI("https://" + JiraService.cleanDomain(b.domain()) + BASE + pathAndQuery);
        } catch (java.net.URISyntaxException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Endereço do Jira inválido.");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + b.token().trim());
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        headers.set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7");
        try {
            ResponseEntity<String> response = jiraService.exchangeGet(uri, new HttpEntity<>(headers));
            String body = response.getBody();
            return mapper.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (HttpStatusCodeException e) {
            if (JiraService.tokenRecusado(e) || e.getStatusCode().value() == 403) {
                throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY,
                        e.getStatusCode().value() == 403
                                ? "O Jira não deixou este token ver o quadro da squad."
                                : JiraService.MSG_TOKEN_RECUSADO);
            }
            log.warn("Relatório do Jira falhou: {} em {}", e.getStatusCode(), uri.getPath());
            if (e.getStatusCode().value() == 404) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "O Jira não encontrou esse relatório para o quadro da squad.");
            }
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY,
                    "O Jira respondeu com erro (" + e.getStatusCode().value() + ") ao montar o relatório.");
        } catch (ResponseStatusException e) {
            throw e;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY, "O Jira devolveu uma resposta que não é um relatório.");
        } catch (Exception e) {
            log.warn("Relatório do Jira falhou em {}: {}", uri.getPath(), e.toString());
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY,
                    "Não foi possível falar com o Jira: " + JiraService.describe(e) + ".");
        }
    }

    private Map<String, Object> cached(Board b, String report, long ttl, boolean refresh, Supplier<Map<String, Object>> loader) {
        String key = b.squadId() + "|" + b.rapidViewId() + "|" + report;
        long now = System.currentTimeMillis();
        CacheEntry hit = cache.get(key);
        if (!refresh && hit != null && hit.expiresAt() > now) return hit.value();
        Map<String, Object> value = loader.get();
        if (cache.size() >= MAX_CACHE_ENTRIES) cache.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
        if (cache.size() >= MAX_CACHE_ENTRIES) cache.clear();
        cache.put(key, new CacheEntry(now + ttl, value));
        return value;
    }

    private static String unit(JsonNode statisticField) {
        return "duration".equals(statisticField.path("renderer").asText()) ? "seconds" : "number";
    }

    private static ZoneId zone(JsonNode root) {
        try {
            String tz = root.path("workRateData").path("timezone").asText("");
            return tz.isBlank() ? JiraReportMath.DEFAULT_ZONE : ZoneId.of(tz);
        } catch (Exception e) {
            return JiraReportMath.DEFAULT_ZONE;
        }
    }

    private static int clampDays(Integer days) {
        if (days == null) return DEFAULT_DAYS;
        return Math.max(7, Math.min(MAX_DAYS, days));
    }

    private static <T> List<T> limit(List<T> list) {
        return list.size() > MAX_LIST ? new ArrayList<>(list.subList(0, MAX_LIST)) : list;
    }

    private static String requireIssueKey(String key) {
        String k = key == null ? "" : key.trim().toUpperCase(java.util.Locale.ROOT);
        if (!k.matches("[A-Z][A-Z0-9_]{0,30}-\\d{1,9}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chave do épico inválida.");
        }
        return k;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
