package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadIssueSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Guarda as fotos da sprint (V125): primeiro e último dia. Escreve por JDBC, uma transação por foto. */
@Service
@RequiredArgsConstructor
public class SquadSprintPhotoStore {

    public static final String START = "START";
    public static final String END = "END";

    private final JdbcTemplate jdbc;

    public record Item(String jiraKey, String title, String type, String status, String statusCategory,
                       String assigneeName, Long estimateSec) {
        public boolean done() { return "done".equals(statusCategory); }
        public long estimate() { return estimateSec == null ? 0 : estimateSec; }
    }

    public record Photo(String sprintId, String kind, String sprintName, String sprintStart, String sprintEnd,
                        Instant capturedAt, List<Item> items) {}

    public record PhotoInfo(String sprintId, String kind, String sprintName, String sprintStart, String sprintEnd,
                            int itemCount, Instant capturedAt) {}

    /** Os itens da foto, cada um só com as horas que acrescenta à soma (história e subtarefas não contam em dobro). */
    public static List<Item> itemsOf(List<SquadIssueSnapshot> rows) {
        Map<String, Long> horas = HorasUnicas.estimativa(rows);
        return rows.stream().filter(r -> r.getJiraKey() != null)
                .map(s -> new Item(s.getJiraKey(), s.getTitle(), s.getType(), s.getStatus(), s.getStatusCategory(),
                        s.getAssigneeName(), s.getEstimateSec() == null ? null : horas.get(s.getJiraKey()))).toList();
    }

    /** Foto gravada na conta antiga: tira da história o que é das subtarefas que estavam na mesma foto. */
    static List<Item> semRepeticao(List<Item> items, Map<String, String> paiDe) {
        Map<String, Long> horas = HorasUnicas.calcular(items, Item::jiraKey, i -> paiDe.get(i.jiraKey()), Item::estimateSec, i -> null);
        return items.stream().map(i -> i.estimateSec() == null ? i : new Item(i.jiraKey(), i.title(), i.type(), i.status(),
                i.statusCategory(), i.assigneeName(), horas.get(i.jiraKey()))).toList();
    }

    public boolean exists(String squadId, String sprintId, String kind) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM squad_sprint_photos WHERE squad_id = ? AND sprint_id = ? AND kind = ?",
                Integer.class, squadId, sprintId, kind);
        return n != null && n > 0;
    }

    /** Grava a foto; se já houver uma do mesmo tipo, troca por esta (a do último dia é refeita a cada sync do dia). */
    @Transactional
    public void save(String squadId, String sprintId, String kind, String sprintName, String sprintStart,
                     String sprintEnd, Instant capturedAt, List<Item> items) {
        jdbc.update("DELETE FROM squad_sprint_photo_items WHERE squad_id = ? AND sprint_id = ? AND kind = ?", squadId, sprintId, kind);
        jdbc.update("INSERT INTO squad_sprint_photos (squad_id, sprint_id, kind, sprint_name, sprint_start, sprint_end, item_count, captured_at, horas_unicas) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, true) ON CONFLICT (squad_id, sprint_id, kind) DO UPDATE SET "
                        + "sprint_name = EXCLUDED.sprint_name, sprint_start = EXCLUDED.sprint_start, sprint_end = EXCLUDED.sprint_end, "
                        + "item_count = EXCLUDED.item_count, captured_at = EXCLUDED.captured_at, horas_unicas = true",
                squadId, sprintId, kind, sprintName, sprintStart, sprintEnd, items.size(), Timestamp.from(capturedAt));
        List<Object[]> args = new ArrayList<>();
        for (Item i : items) {
            if (i.jiraKey() == null) continue;
            args.add(new Object[] {squadId, sprintId, kind, i.jiraKey(), i.title(), i.type(), i.status(),
                    i.statusCategory(), i.assigneeName(), i.estimateSec()});
        }
        if (!args.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO squad_sprint_photo_items (squad_id, sprint_id, kind, jira_key, title, issue_type, status, "
                    + "status_category, assignee_name, estimate_sec) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (squad_id, sprint_id, kind, jira_key) DO NOTHING", args);
        }
    }

    public Optional<Photo> load(String squadId, String sprintId, String kind) {
        List<PhotoInfo> head = jdbc.query("SELECT sprint_id, kind, sprint_name, sprint_start, sprint_end, item_count, captured_at "
                        + "FROM squad_sprint_photos WHERE squad_id = ? AND sprint_id = ? AND kind = ?",
                (rs, n) -> new PhotoInfo(rs.getString("sprint_id"), rs.getString("kind"), rs.getString("sprint_name"),
                        rs.getString("sprint_start"), rs.getString("sprint_end"), rs.getInt("item_count"),
                        rs.getTimestamp("captured_at").toInstant()),
                squadId, sprintId, kind);
        if (head.isEmpty()) return Optional.empty();
        PhotoInfo h = head.get(0);
        List<Item> items = jdbc.query("SELECT jira_key, title, issue_type, status, status_category, assignee_name, estimate_sec "
                        + "FROM squad_sprint_photo_items WHERE squad_id = ? AND sprint_id = ? AND kind = ? ORDER BY jira_key",
                (rs, n) -> new Item(rs.getString("jira_key"), rs.getString("title"), rs.getString("issue_type"),
                        rs.getString("status"), rs.getString("status_category"), rs.getString("assignee_name"),
                        (Long) rs.getObject("estimate_sec")),
                squadId, sprintId, kind);
        Boolean unicas = jdbc.queryForObject("SELECT coalesce(horas_unicas, false) FROM squad_sprint_photos WHERE squad_id = ? AND sprint_id = ? AND kind = ?",
                Boolean.class, squadId, sprintId, kind);
        if (!Boolean.TRUE.equals(unicas)) {
            Map<String, String> paiDe = new HashMap<>();
            jdbc.query("SELECT i.jira_key, s.parent_key FROM squad_sprint_photo_items i JOIN squad_issue_snapshots s "
                            + "ON s.squad_id = i.squad_id AND s.jira_key = i.jira_key WHERE i.squad_id = ? AND i.sprint_id = ? AND i.kind = ?",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> paiDe.put(rs.getString("jira_key"), rs.getString("parent_key")),
                    squadId, sprintId, kind);
            items = semRepeticao(items, paiDe);
        }
        return Optional.of(new Photo(h.sprintId(), h.kind(), h.sprintName(), h.sprintStart(), h.sprintEnd(), h.capturedAt(), items));
    }

    /** Todas as fotos da squad, da mais recente para a mais antiga (sem os itens). */
    public List<PhotoInfo> list(String squadId) {
        return jdbc.query("SELECT sprint_id, kind, sprint_name, sprint_start, sprint_end, item_count, captured_at "
                        + "FROM squad_sprint_photos WHERE squad_id = ? ORDER BY captured_at DESC",
                (rs, n) -> new PhotoInfo(rs.getString("sprint_id"), rs.getString("kind"), rs.getString("sprint_name"),
                        rs.getString("sprint_start"), rs.getString("sprint_end"), rs.getInt("item_count"),
                        rs.getTimestamp("captured_at").toInstant()),
                squadId);
    }
}
