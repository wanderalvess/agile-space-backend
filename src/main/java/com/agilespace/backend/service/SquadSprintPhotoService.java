package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.service.SquadSprintPhotoStore.Item;
import com.agilespace.backend.service.SquadSprintPhotoStore.Photo;
import com.agilespace.backend.service.SquadSprintPhotoStore.PhotoInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Fotos da sprint: uma no primeiro dia (a primeira vez que a sprint ativa aparece no sync) e outra no último dia
 * (refeita a cada sync daquele dia, ou na virada se nenhum sync pegou o dia). Depois compara as duas: o que entrou,
 * o que saiu e quais estimativas mudaram. As fotos são tiradas pelo sync; ler a comparação nunca grava nada.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadSprintPhotoService {

    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    private final SquadSprintPhotoStore store;

    // ===================== captura (chamada pelo sync) =====================

    /** Dia (no fuso da squad) de uma data do Jira; null se não der para ler. */
    static LocalDate dayOf(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return OffsetDateTime.parse(iso).atZoneSameInstant(ZONE).toLocalDate(); } catch (Exception ignored) {}
        try { return Instant.parse(iso).atZone(ZONE).toLocalDate(); } catch (Exception ignored) {}
        try { return LocalDate.parse(iso.substring(0, 10)); } catch (Exception ignored) {}
        return null;
    }

    /** A foto do fim vale a partir do último dia da sprint: refaz até a virada, para refletir o fim real. */
    static boolean endPhotoDue(String sprintEnd, LocalDate today) {
        LocalDate end = dayOf(sprintEnd);
        return end != null && !today.isBefore(end);
    }

    /**
     * Chamado a cada sync da squad, com a sprint ativa e os itens dela já mesclados.
     * Falha aqui nunca derruba o sync: as fotos são um extra.
     */
    public void onSync(String squadId, String sprintId, String sprintName, String sprintStart, String sprintEnd,
                       List<SquadIssueSnapshot> rows, Instant now) {
        try {
            if (squadId == null || sprintId == null || sprintId.isBlank() || rows == null) return;
            List<Item> items = rows.stream().filter(r -> r.getJiraKey() != null).map(SquadSprintPhotoStore::itemOf).toList();
            if (!store.exists(squadId, sprintId, SquadSprintPhotoStore.START)) {
                store.save(squadId, sprintId, SquadSprintPhotoStore.START, sprintName, sprintStart, sprintEnd, now, items);
                log.info("[squad:{}] foto do início da sprint {}: {} itens", squadId, sprintId, items.size());
            }
            if (endPhotoDue(sprintEnd, LocalDate.now(ZONE))) {
                store.save(squadId, sprintId, SquadSprintPhotoStore.END, sprintName, sprintStart, sprintEnd, now, items);
                log.info("[squad:{}] foto do fim da sprint {}: {} itens", squadId, sprintId, items.size());
            }
        } catch (Exception e) {
            log.warn("[squad:{}] fotos da sprint {}: falha ao gravar: {}", squadId, sprintId, e.getMessage());
        }
    }

    /**
     * Na virada: se nenhum sync pegou o último dia, a foto do fim sai do último estado guardado da sprint que fechou.
     * Só vale se a sprint tem foto do início (sem ela não há o que comparar).
     */
    public void onRollover(String squadId, String closedSprintId, List<SquadIssueSnapshot> rows, Instant now) {
        try {
            if (squadId == null || closedSprintId == null || rows == null) return;
            if (store.exists(squadId, closedSprintId, SquadSprintPhotoStore.END)) return;
            Optional<Photo> start = store.load(squadId, closedSprintId, SquadSprintPhotoStore.START);
            if (start.isEmpty()) return;
            Photo s = start.get();
            List<Item> items = rows.stream().filter(r -> r.getJiraKey() != null).map(SquadSprintPhotoStore::itemOf).toList();
            store.save(squadId, closedSprintId, SquadSprintPhotoStore.END, s.sprintName(), s.sprintStart(), s.sprintEnd(), now, items);
            log.info("[squad:{}] foto do fim da sprint {} na virada: {} itens", squadId, closedSprintId, items.size());
        } catch (Exception e) {
            log.warn("[squad:{}] fotos da sprint {}: falha ao gravar o fim na virada: {}", squadId, closedSprintId, e.getMessage());
        }
    }

    // ===================== leitura =====================

    public record SprintEntry(String sprintId, String sprintName, String sprintStart, String sprintEnd,
                              Instant startPhotoAt, Instant endPhotoAt, boolean active) {}

    /** As sprints que têm foto, da mais recente para a mais antiga. */
    public List<SprintEntry> sprints(String squadId, String activeSprintId) {
        Map<String, List<PhotoInfo>> bySprint = store.list(squadId).stream()
                .collect(Collectors.groupingBy(PhotoInfo::sprintId, LinkedHashMap::new, Collectors.toList()));
        List<SprintEntry> out = new ArrayList<>();
        for (Map.Entry<String, List<PhotoInfo>> e : bySprint.entrySet()) {
            PhotoInfo any = e.getValue().get(0);
            Instant start = null, end = null;
            for (PhotoInfo p : e.getValue()) {
                if (SquadSprintPhotoStore.START.equals(p.kind())) start = p.capturedAt();
                else end = p.capturedAt();
            }
            out.add(new SprintEntry(e.getKey(), any.sprintName(), any.sprintStart(), any.sprintEnd(), start, end,
                    e.getKey().equals(activeSprintId)));
        }
        return out;
    }

    public record Line(String key, String title, String type, String assignee, String status, Long estimateSec) {}

    public record Change(String key, String title, String type, String assignee, Long fromSec, Long toSec) {}

    public record Totals(int count, long estimateSec) {}

    public record Diff(List<Line> added, List<Line> removed, List<Change> changed, long addedSec, long removedSec,
                       long changedNetSec, Totals deliveredFromStart, Totals deliveredAdded) {}

    public record Comparison(String sprintId, String sprintName, String sprintStart, String sprintEnd, boolean active,
                             Instant startAt, Instant endAt, String endKind, Totals start, Totals end, Diff diff) {}

    /** Compara a foto do início com o estado final. Puro: sem banco, sem relógio. */
    static Diff diff(List<Item> start, List<Item> end) {
        Map<String, Item> before = new LinkedHashMap<>();
        for (Item i : start) before.put(i.jiraKey(), i);
        Map<String, Item> after = new LinkedHashMap<>();
        for (Item i : end) after.put(i.jiraKey(), i);

        List<Line> added = new ArrayList<>();
        List<Line> removed = new ArrayList<>();
        List<Change> changed = new ArrayList<>();
        long addedSec = 0, removedSec = 0, changedNet = 0;
        int doneStartCount = 0, doneAddedCount = 0;
        long doneStartSec = 0, doneAddedSec = 0;

        for (Item a : after.values()) {
            Item b = before.get(a.jiraKey());
            if (b == null) {
                added.add(line(a));
                addedSec += a.estimate();
                if (a.done()) { doneAddedCount++; doneAddedSec += a.estimate(); }
                continue;
            }
            if (a.done()) { doneStartCount++; doneStartSec += a.estimate(); }
            if (b.estimate() != a.estimate()) {
                changed.add(new Change(a.jiraKey(), a.title(), a.type(), a.assigneeName(), b.estimateSec(), a.estimateSec()));
                changedNet += a.estimate() - b.estimate();
            }
        }
        for (Item b : before.values()) {
            if (!after.containsKey(b.jiraKey())) {
                removed.add(line(b));
                removedSec += b.estimate();
            }
        }
        Comparator<Line> byKey = Comparator.comparing(Line::key);
        added.sort(byKey);
        removed.sort(byKey);
        changed.sort(Comparator.comparing(Change::key));
        return new Diff(added, removed, changed, addedSec, removedSec, changedNet,
                new Totals(doneStartCount, doneStartSec), new Totals(doneAddedCount, doneAddedSec));
    }

    private static Line line(Item i) {
        return new Line(i.jiraKey(), i.title(), i.type(), i.assigneeName(), i.status(), i.estimateSec());
    }

    private static Totals totals(List<Item> items) {
        return new Totals(items.size(), items.stream().mapToLong(Item::estimate).sum());
    }

    /**
     * Comparação de uma sprint. O estado final é a foto do fim quando existe; senão, na sprint ativa, o estado de agora
     * ({@code liveRows}); senão não há final (sprint encerrada sem foto do fim). Sem foto do início, devolve vazio.
     */
    public Optional<Comparison> compare(String squadId, String sprintId, boolean active, List<SquadIssueSnapshot> liveRows) {
        Optional<Photo> startOpt = store.load(squadId, sprintId, SquadSprintPhotoStore.START);
        if (startOpt.isEmpty()) return Optional.empty();
        Photo start = startOpt.get();
        Optional<Photo> endOpt = store.load(squadId, sprintId, SquadSprintPhotoStore.END);

        List<Item> endItems = null;
        Instant endAt = null;
        String endKind = null;
        if (endOpt.isPresent()) {
            endItems = endOpt.get().items();
            endAt = endOpt.get().capturedAt();
            endKind = "FIM";
        } else if (active && liveRows != null) {
            endItems = liveRows.stream().filter(r -> r.getJiraKey() != null).map(SquadSprintPhotoStore::itemOf).toList();
            endAt = Instant.now();
            endKind = "AGORA";
        }
        Diff diff = endItems == null ? null : diff(start.items(), endItems);
        return Optional.of(new Comparison(sprintId, start.sprintName(), start.sprintStart(), start.sprintEnd(), active,
                start.capturedAt(), endAt, endKind, totals(start.items()), endItems == null ? null : totals(endItems), diff));
    }

    // ===================== histórico (várias sprints lado a lado) =====================

    /**
     * Uma sprint resumida em números, para comparar com as outras. {@code growthPct}: quanto as horas da sprint
     * cresceram (ou caíram) do início ao fim. {@code churnPct}: quanto o escopo mexeu no total, para cima ou para
     * baixo (entrou + saiu + mudança de estimativa em módulo), sobre as horas do início. Sem horas no início, ambos
     * ficam nulos: dividir por zero seria inventar número.
     */
    public record SprintChange(String sprintId, String sprintName, String sprintStart, String sprintEnd, boolean active,
                               String endKind, int startCount, long startSec, int endCount, long endSec,
                               int addedCount, long addedSec, int removedCount, long removedSec,
                               int changedCount, long changedAbsSec, Double growthPct, Double churnPct) {}

    /** Resume uma comparação. Pura. Sem estado final (sprint encerrada sem foto do fim), devolve só o início. */
    static SprintChange summarize(Comparison c) {
        long startSec = c.start().estimateSec();
        if (c.diff() == null || c.end() == null) {
            return new SprintChange(c.sprintId(), c.sprintName(), c.sprintStart(), c.sprintEnd(), c.active(), c.endKind(),
                    c.start().count(), startSec, 0, 0, 0, 0, 0, 0, 0, 0, null, null);
        }
        Diff d = c.diff();
        long changedAbs = d.changed().stream()
                .mapToLong(ch -> Math.abs((ch.toSec() == null ? 0L : ch.toSec()) - (ch.fromSec() == null ? 0L : ch.fromSec())))
                .sum();
        long endSec = c.end().estimateSec();
        Double growth = startSec > 0 ? round1((endSec - startSec) * 100.0 / startSec) : null;
        Double churn = startSec > 0 ? round1((d.addedSec() + d.removedSec() + changedAbs) * 100.0 / startSec) : null;
        return new SprintChange(c.sprintId(), c.sprintName(), c.sprintStart(), c.sprintEnd(), c.active(), c.endKind(),
                c.start().count(), startSec, c.end().count(), endSec, d.added().size(), d.addedSec(),
                d.removed().size(), d.removedSec(), d.changed().size(), changedAbs, growth, churn);
    }

    private static Double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /** O histórico: uma linha por sprint com foto do início, da mais recente para a mais antiga. */
    public List<SprintChange> history(String squadId, String activeSprintId, List<SquadIssueSnapshot> activeLiveRows) {
        List<SprintChange> out = new ArrayList<>();
        for (SprintEntry e : sprints(squadId, activeSprintId)) {
            boolean active = e.active();
            compare(squadId, e.sprintId(), active, active ? activeLiveRows : null).ifPresent(c -> out.add(summarize(c)));
        }
        return out;
    }
}
