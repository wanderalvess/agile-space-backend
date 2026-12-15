package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadIssueSnapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Grava o que o cockpit da sprint precisa e o sync do Jira lia sem guardar (V114):
 * as transições de cada item (status, sprint, flag) e o retrato do que ficou aberto quando a sprint fechou.
 * Escreve em lote por JDBC: um sync completo traz milhares de transições, e repetir o sync não duplica nada.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadCockpitStore {

    public static final String FIELD_STATUS = "STATUS";
    public static final String FIELD_SPRINT = "SPRINT";
    public static final String FIELD_FLAGGED = "FLAGGED";

    private static final int BATCH = 500;

    private final JdbcTemplate jdbc;

    /** Uma mudança de um item, já com o campo normalizado. */
    public record Transition(String jiraKey, String field, String fromValue, String toValue,
                             String fromDisplay, String toDisplay, Instant changedAt) {}

    /**
     * Nome do campo no changelog do Jira para o nosso tipo, ou null quando não interessa.
     * O changelog usa o nome de exibição: "status", "Sprint", "Flagged" (em português, "Sinalizado").
     */
    public static String normalizeField(String jiraField) {
        if (jiraField == null) return null;
        String f = jiraField.trim().toLowerCase(Locale.ROOT);
        return switch (f) {
            case "status" -> FIELD_STATUS;
            case "sprint" -> FIELD_SPRINT;
            case "flagged", "sinalizado", "sinalizador" -> FIELD_FLAGGED;
            default -> null;
        };
    }

    /** Item que ficou aberto quando a sprint fechou. */
    public record CloseItem(String sprintId, String jiraKey, String title, String status, String assigneeName,
                            Long estimateSec, Instant closedAt) {}

    /** Transições da squad desde a data, da mais antiga para a mais nova. */
    public List<Transition> transitionsSince(String squadId, Instant since) {
        return jdbc.query("SELECT jira_key, field, from_value, to_value, from_display, to_display, changed_at "
                        + "FROM squad_issue_transitions WHERE squad_id = ? AND changed_at >= ? ORDER BY changed_at ASC",
                (rs, i) -> new Transition(rs.getString("jira_key"), rs.getString("field"), rs.getString("from_value"),
                        rs.getString("to_value"), rs.getString("from_display"), rs.getString("to_display"),
                        rs.getTimestamp("changed_at").toInstant()),
                squadId, Timestamp.from(since));
    }

    /** Quantas transições a squad já tem: zero = o histórico ainda não começou (nenhum sync completo depois da V114). */
    public long countTransitions(String squadId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM squad_issue_transitions WHERE squad_id = ?", Long.class, squadId);
        return n == null ? 0 : n;
    }

    /** O que ficou aberto na sprint fechada mais recente guardada para a squad. */
    public List<CloseItem> latestCloseItems(String squadId) {
        return jdbc.query("SELECT sprint_id, jira_key, title, status, assignee_name, estimate_sec, closed_at "
                        + "FROM squad_sprint_close_items WHERE squad_id = ? AND sprint_id = ("
                        + "SELECT sprint_id FROM squad_sprint_close_items WHERE squad_id = ? ORDER BY closed_at DESC LIMIT 1) "
                        + "ORDER BY jira_key",
                (rs, i) -> new CloseItem(rs.getString("sprint_id"), rs.getString("jira_key"), rs.getString("title"),
                        rs.getString("status"), rs.getString("assignee_name"),
                        (Long) rs.getObject("estimate_sec"), rs.getTimestamp("closed_at").toInstant()),
                squadId, squadId);
    }

    public int saveTransitions(String squadId, List<Transition> transitions) {
        if (squadId == null || transitions == null || transitions.isEmpty()) return 0;
        String sql = "INSERT INTO squad_issue_transitions "
                + "(squad_id, jira_key, field, from_value, to_value, from_display, to_display, changed_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (squad_id, jira_key, field, changed_at) DO NOTHING";
        int written = 0;
        for (int i = 0; i < transitions.size(); i += BATCH) {
            List<Object[]> args = new ArrayList<>();
            for (Transition t : transitions.subList(i, Math.min(transitions.size(), i + BATCH))) {
                if (t.jiraKey() == null || t.field() == null || t.changedAt() == null) continue;
                args.add(new Object[] {squadId, t.jiraKey(), t.field(), t.fromValue(), t.toValue(),
                        t.fromDisplay(), t.toDisplay(), Timestamp.from(t.changedAt())});
            }
            if (args.isEmpty()) continue;
            for (int n : jdbc.batchUpdate(sql, args)) written += Math.max(n, 0);
        }
        return written;
    }

    /**
     * Guarda o que estava aberto na sprint que acabou de fechar, como estava no último sync antes da virada.
     * Itens concluídos ficam de fora. Rodar de novo para a mesma sprint atualiza a linha, sem duplicar.
     */
    public int saveCloseItems(String squadId, String sprintId, Instant closedAt, List<SquadIssueSnapshot> rows) {
        if (squadId == null || sprintId == null || rows == null || rows.isEmpty()) return 0;
        String sql = "INSERT INTO squad_sprint_close_items "
                + "(squad_id, sprint_id, jira_key, title, issue_type, status, status_category, assignee_id, assignee_name, "
                + "estimate_sec, remaining_sec, closed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (squad_id, sprint_id, jira_key) DO UPDATE SET title = EXCLUDED.title, "
                + "issue_type = EXCLUDED.issue_type, status = EXCLUDED.status, status_category = EXCLUDED.status_category, "
                + "assignee_id = EXCLUDED.assignee_id, assignee_name = EXCLUDED.assignee_name, "
                + "estimate_sec = EXCLUDED.estimate_sec, remaining_sec = EXCLUDED.remaining_sec, closed_at = EXCLUDED.closed_at";
        Timestamp at = Timestamp.from(closedAt != null ? closedAt : Instant.now());
        List<Object[]> args = new ArrayList<>();
        for (SquadIssueSnapshot s : rows) {
            if (s.getJiraKey() == null || "done".equals(s.getStatusCategory())) continue;
            args.add(new Object[] {squadId, sprintId, s.getJiraKey(), s.getTitle(), s.getType(), s.getStatus(),
                    s.getStatusCategory(), s.getAssigneeId(), s.getAssigneeName(), s.getEstimateSec(), s.getRemainingSec(), at});
        }
        if (args.isEmpty()) return 0;
        int written = 0;
        for (int n : jdbc.batchUpdate(sql, args)) written += Math.max(n, 0);
        return written;
    }
}
