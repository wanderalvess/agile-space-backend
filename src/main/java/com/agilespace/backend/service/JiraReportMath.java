package com.agilespace.backend.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Contas dos relatórios ágeis do Jira (Burndown, Burnup, Fluxo cumulativo, Controle, épico e versão). O Jira devolve
 * o histórico cru de mudanças (dezenas de milhares de eventos num quadro antigo) e desenha no navegador; aqui o
 * histórico é reduzido às séries que a tela desenha. Funções puras, sem rede nem banco.
 *
 * <p>Formato de {@code changes} (igual em sprint, épico e versão): {@code {"<epoch ms>": [{key, added?, column?,
 * timeC?, statC?}]}}. {@code added} põe ou tira o item do escopo; {@code column.done} diz se está numa coluna de
 * concluído; {@code timeC} traz a estimativa restante e o tempo lançado (quadro que acompanha por horas);
 * {@code statC.newValue} traz a estimativa (ausente = sem estimativa).
 */
public final class JiraReportMath {

    private JiraReportMath() {}

    /** Fuso usado para cortar os dias do Fluxo cumulativo quando o Jira não informa um. */
    static final ZoneId DEFAULT_ZONE = ZoneId.of("America/Sao_Paulo");
    /** Acima disto a série vira um ponto por dia: a tela não ganha nada com milhares de degraus. */
    static final int MAX_POINTS = 300;

    /** Um instante da série. Valores em segundos (quadro por horas) ou na unidade da estimativa (pontos). */
    public record Point(long t, double remaining, double completed, double scope, int issues, int issuesDone,
                        int issuesUnestimated) {}

    public record Guide(long t, double value) {}

    public record Interval(long start, long end) {}

    private static final class IssueState {
        boolean inScope;
        boolean done;
        double estimate;
        double spent;
    }

    static TreeMap<Long, List<JsonNode>> sortChanges(JsonNode changes) {
        TreeMap<Long, List<JsonNode>> sorted = new TreeMap<>();
        if (changes == null || !changes.isObject()) return sorted;
        changes.fields().forEachRemaining(e -> {
            long ts;
            try {
                ts = Long.parseLong(e.getKey());
            } catch (NumberFormatException ex) {
                return;
            }
            List<JsonNode> list = sorted.computeIfAbsent(ts, k -> new ArrayList<>());
            if (e.getValue().isArray()) e.getValue().forEach(list::add);
        });
        return sorted;
    }

    /**
     * Reproduz o histórico e devolve um ponto no início ({@code from}), um a cada mudança até {@code to} e um no fim.
     * Mudanças anteriores a {@code from} só montam o estado inicial.
     *
     * @param timeTracking quadro que acompanha por horas: "concluído" é o tempo lançado desde {@code from}, e o
     *                     restante é a estimativa restante dos itens ainda abertos. Senão, "concluído" é a soma da
     *                     estimativa dos itens concluídos.
     */
    public static List<Point> replay(JsonNode changes, long from, long to, boolean timeTracking) {
        return replay(changes, from, to, timeTracking, from);
    }

    /**
     * Igual a {@link #replay(JsonNode, long, long, boolean)}, mas tudo o que mudou até {@code initialUntil} já conta no
     * ponto inicial. O Jira grava os itens da sprint como "adicionados" no momento em que ela é iniciada, até alguns
     * minutos depois do horário marcado; sem isso o escopo inicial sairia menor e entraria como "escopo adicionado".
     */
    public static List<Point> replay(JsonNode changes, long from, long to, boolean timeTracking, long initialUntil) {
        long baseline = Math.max(from, initialUntil);
        TreeMap<Long, List<JsonNode>> sorted = sortChanges(changes);
        Map<String, IssueState> states = new HashMap<>();
        List<Point> points = new ArrayList<>();
        boolean started = false;
        for (Map.Entry<Long, List<JsonNode>> entry : sorted.entrySet()) {
            long ts = entry.getKey();
            if (ts > to) break;
            if (!started && ts > baseline) {
                points.add(snapshot(from, states, timeTracking));
                started = true;
            }
            for (JsonNode change : entry.getValue()) {
                apply(states, change, ts >= from);
            }
            if (started) points.add(snapshot(ts, states, timeTracking));
        }
        if (!started) points.add(snapshot(from, states, timeTracking));
        if (to > points.get(points.size() - 1).t()) points.add(snapshot(to, states, timeTracking));
        return points;
    }

    private static void apply(Map<String, IssueState> states, JsonNode change, boolean countSpent) {
        String key = change.path("key").asText("");
        if (key.isEmpty()) return;
        IssueState s = states.computeIfAbsent(key, k -> new IssueState());
        if (change.has("added")) s.inScope = change.get("added").asBoolean(false);
        JsonNode column = change.get("column");
        if (column != null && column.isObject()) s.done = column.path("done").asBoolean(false);
        JsonNode timeC = change.get("timeC");
        if (timeC != null && timeC.isObject()) {
            if (timeC.has("newEstimate")) s.estimate = timeC.get("newEstimate").asDouble(0);
            if (countSpent && timeC.has("timeSpent")) s.spent += timeC.get("timeSpent").asDouble(0);
        }
        JsonNode statC = change.get("statC");
        if (statC != null && statC.isObject()) s.estimate = statC.path("newValue").asDouble(0);
    }

    private static Point snapshot(long t, Map<String, IssueState> states, boolean timeTracking) {
        double remaining = 0;
        double completed = 0;
        int issues = 0;
        int done = 0;
        int unestimated = 0;
        for (IssueState s : states.values()) {
            if (!s.inScope) continue;
            issues++;
            if (s.done) done++;
            if (s.estimate <= 0 && !(timeTracking && s.spent > 0)) unestimated++;
            if (!s.done) remaining += s.estimate;
            if (timeTracking) completed += s.spent;
            else if (s.done) completed += s.estimate;
        }
        return new Point(t, remaining, completed, remaining + completed, issues, done, unestimated);
    }

    /** Mantém o último ponto de cada dia (e sempre o primeiro e o último) quando a série passa de {@link #MAX_POINTS}. */
    public static List<Point> downsampleDaily(List<Point> points, ZoneId zone) {
        if (points.size() <= MAX_POINTS) return points;
        Map<LocalDate, Point> lastOfDay = new LinkedHashMap<>();
        for (Point p : points) lastOfDay.put(Instant.ofEpochMilli(p.t()).atZone(zone).toLocalDate(), p);
        List<Point> out = new ArrayList<>(lastOfDay.size() + 1);
        out.add(points.get(0));
        for (Point p : lastOfDay.values()) {
            if (p.t() > out.get(out.size() - 1).t()) out.add(p);
        }
        return out;
    }

    /** Valor da série num instante: o último ponto em ou antes de {@code t} (o primeiro, se {@code t} é anterior). */
    public static Point at(List<Point> points, long t) {
        Point best = points.get(0);
        for (Point p : points) {
            if (p.t() > t) break;
            best = p;
        }
        return best;
    }

    /** Períodos sem expediente (fim de semana, feriado do quadro) entre {@code from} e {@code to}. */
    public static List<Interval> nonWorking(JsonNode workRateData, long from, long to) {
        List<Interval> out = new ArrayList<>();
        JsonNode rates = workRateData == null ? null : workRateData.get("rates");
        if (rates == null || !rates.isArray()) return out;
        for (JsonNode r : rates) {
            if (r.path("rate").asDouble(1) > 0) continue;
            long start = Math.max(from, r.path("start").asLong());
            long end = Math.min(to, r.path("end").asLong());
            if (end > start) out.add(new Interval(start, end));
        }
        return out;
    }

    /**
     * Linha ideal do Burndown: sai de {@code startValue} em {@code from} e chega a zero em {@code to}, descendo só no
     * expediente (fica reta nos períodos sem expediente).
     */
    public static List<Guide> guideline(double startValue, long from, long to, List<Interval> nonWorking) {
        List<Guide> out = new ArrayList<>();
        out.add(new Guide(from, startValue));
        if (to <= from) return out;
        long working = to - from;
        for (Interval i : nonWorking) working -= (i.end() - i.start());
        if (working <= 0) {
            out.add(new Guide(to, 0));
            return out;
        }
        List<Interval> sorted = new ArrayList<>(nonWorking);
        sorted.sort((a, b) -> Long.compare(a.start(), b.start()));
        long cursor = from;
        long worked = 0;
        for (Interval i : sorted) {
            worked += Math.max(0, i.start() - cursor);
            double value = startValue * (1 - (double) worked / working);
            if (i.start() > from) out.add(new Guide(i.start(), value));
            out.add(new Guide(i.end(), value));
            cursor = i.end();
        }
        if (cursor < to) out.add(new Guide(to, 0));
        return out;
    }

    // ------------------------------------------------------------------ Fluxo cumulativo

    public record FlowDay(String date, long t, int[] counts) {}

    /**
     * Itens por coluna no fim de cada dia, de {@code from} a {@code to}. {@code columnChanges}:
     * {@code {"<epoch ms>": [{key, columnFrom?, columnTo?}]}}; sem {@code columnTo} o item saiu do quadro.
     */
    public static List<FlowDay> cumulativeFlow(JsonNode columnChanges, int columnCount, long from, long to, ZoneId zone) {
        TreeMap<Long, List<JsonNode>> sorted = sortChanges(columnChanges);
        Map<String, Integer> columnOf = new HashMap<>();
        int[] counts = new int[columnCount];
        List<FlowDay> days = new ArrayList<>();
        LocalDate day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate();
        LocalDate lastDay = Instant.ofEpochMilli(to).atZone(zone).toLocalDate();
        long dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        for (Map.Entry<Long, List<JsonNode>> entry : sorted.entrySet()) {
            long ts = entry.getKey();
            if (ts > to) break;
            while (ts >= dayEnd && !day.isAfter(lastDay)) {
                days.add(new FlowDay(day.toString(), dayEnd - 1, counts.clone()));
                day = day.plusDays(1);
                dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            }
            for (JsonNode change : entry.getValue()) {
                String key = change.path("key").asText("");
                if (key.isEmpty()) continue;
                Integer previous = columnOf.remove(key);
                if (previous != null && previous >= 0 && previous < columnCount) counts[previous]--;
                if (change.has("columnTo")) {
                    int target = change.get("columnTo").asInt(-1);
                    if (target >= 0 && target < columnCount) {
                        counts[target]++;
                        columnOf.put(key, target);
                    }
                }
            }
        }
        while (!day.isAfter(lastDay)) {
            long end = Math.min(to, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1);
            days.add(new FlowDay(day.toString(), end, counts.clone()));
            day = day.plusDays(1);
        }
        return days;
    }

    // ------------------------------------------------------------------ Gráfico de controle

    public record ControlPoint(String key, String summary, long doneAt, double cycleDays) {}

    private static final double DAY_MS = 86_400_000d;

    /**
     * Um ponto por item que chegou à última coluna dentro da janela. Tempo de ciclo = tempo corrido nas colunas do
     * meio (fora a primeira, de espera, e a última, de concluído). A chegada é a última saída de uma coluna anterior.
     */
    public static List<ControlPoint> controlPoints(JsonNode issues, int columnCount, long from, long to, int max) {
        List<ControlPoint> out = new ArrayList<>();
        if (issues == null || !issues.isArray() || columnCount < 2) return out;
        int last = columnCount - 1;
        for (JsonNode issue : issues) {
            JsonNode total = issue.path("totalTime");
            JsonNode leave = issue.path("leaveTimes");
            if (total.size() < columnCount || leave.size() < columnCount) continue;
            if (total.get(last).asLong(0) <= 0) continue;
            long doneAt = -1;
            for (int i = 0; i < last; i++) doneAt = Math.max(doneAt, leave.get(i).asLong(-1));
            if (doneAt < from || doneAt > to) continue;
            long cycle = 0;
            for (int i = 1; i < last; i++) cycle += Math.max(0, total.get(i).asLong(0));
            out.add(new ControlPoint(issue.path("key").asText(""), issue.path("summary").asText(""), doneAt,
                    Math.round(cycle / DAY_MS * 100) / 100d));
        }
        out.sort((a, b) -> Long.compare(a.doneAt(), b.doneAt()));
        if (out.size() > max) return new ArrayList<>(out.subList(out.size() - max, out.size()));
        return out;
    }

    public static double average(List<ControlPoint> points) {
        if (points.isEmpty()) return 0;
        double sum = 0;
        for (ControlPoint p : points) sum += p.cycleDays();
        return Math.round(sum / points.size() * 100) / 100d;
    }

    public static double median(List<ControlPoint> points) {
        if (points.isEmpty()) return 0;
        List<Double> values = new ArrayList<>(points.size());
        for (ControlPoint p : points) values.add(p.cycleDays());
        Collections.sort(values);
        int mid = values.size() / 2;
        double m = values.size() % 2 == 1 ? values.get(mid) : (values.get(mid - 1) + values.get(mid)) / 2;
        return Math.round(m * 100) / 100d;
    }
}
