package com.agilespace.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Os números do ano de uma squad, contados do que o Portal já guarda. Só totais do time: nada por pessoa, nem horas,
 * atrasos ou notas do Radar. Toda consulta recebe a squad duas vezes por causa do alias DDWMISSI/MISSI.
 */
@Service
@RequiredArgsConstructor
public class NossoAnoNumerosService {

    /**
     * Itens concluídos no ano. Sub-tarefa e épico ficam de fora (contariam o mesmo trabalho duas vezes), e item cancelado
     * também. {@code desde} é a entrega mais antiga que o cache tem: a tela avisa quando ele não cobre o ano inteiro.
     */
    static final String SQL_ENTREGUES = """
            SELECT count(DISTINCT jira_key) AS total, min(left(resolution_date, 10)) AS desde
              FROM squad_issue_snapshots
             WHERE upper(squad_id) IN (?, ?) AND lower(status_category) = 'done'
               AND left(resolution_date, 10) >= ? AND left(resolution_date, 10) < ?
               AND coalesce(issue_type, '') !~* '^(sub|epic|épico)' AND coalesce(status, '') !~* 'cancel'
            """;
    /** Revotar a mesma tarefa conta uma vez; pulada ou cancelada não conta. */
    static final String SQL_POKER = """
            SELECT count(DISTINCT r.room_id || '|' || coalesce(r.issue_id, r.topic, r.id)) AS estimadas,
                   count(DISTINCT CASE WHEN r.stats ->> 'consensus' = 'true' THEN r.room_id || '|' || coalesce(r.issue_id, r.topic, r.id) END) AS consensos
              FROM poker_rounds r JOIN poker_rooms s ON s.id = r.room_id
             WHERE upper(s.team) IN (?, ?) AND r.round_timestamp >= ? AND r.round_timestamp < ?
               AND NOT coalesce(r.skipped, false) AND NOT coalesce(r.cancelled, false)
            """;
    /** Quadro aberto e nunca usado não é retro: precisa ter ao menos um cartão. */
    static final String SQL_RETROS = """
            SELECT count(*) FROM retro_boards b
             WHERE upper(coalesce(nullif(b.squad_id, ''), b.team)) IN (?, ?) AND b.created_at >= ? AND b.created_at < ?
               AND EXISTS (SELECT 1 FROM retro_cards c WHERE c.board_id = b.id)
            """;
    /** O cartão mais votado, sem autor (as retros são anônimas). Com um voto só não há "mais votado". */
    static final String SQL_CARTAO = """
            SELECT c.content AS texto, count(v.user_id) AS votos, extract(month FROM b.created_at)::int AS mes
              FROM retro_cards c JOIN retro_boards b ON b.id = c.board_id
              JOIN retro_card_votes v ON v.card_id = c.id
             WHERE upper(coalesce(nullif(b.squad_id, ''), b.team)) IN (?, ?) AND b.created_at >= ? AND b.created_at < ?
               AND c.carried_from_board_id IS NULL AND btrim(c.content) <> ''
             GROUP BY c.id, c.content, b.created_at HAVING count(v.user_id) > 1
             ORDER BY count(v.user_id) DESC, b.created_at DESC, c.id LIMIT 1
            """;
    static final String SQL_IDEIAS = """
            SELECT count(*) FROM brainstorming_ideas i JOIN brainstorming_boards b ON b.id = i.board_id
             WHERE upper(b.team) IN (?, ?) AND i.created_at >= ? AND i.created_at < ?
            """;
    static final String SQL_PESSOAS = """
            SELECT min(display_name) FROM project_member_roles WHERE upper(project_id) IN (?, ?)
             GROUP BY coalesce(user_id, lower(email), jira_account_id, id) ORDER BY 1
            """;

    private final JdbcTemplate jdbc;

    public record Cartao(String texto, long votos, int mes) {}

    /** {@code entreguesDesde} (AAAA-MM-DD) só vem quando o cache do Jira não cobre janeiro. */
    public record Numeros(long pessoas, List<String> siglas, long entregues, String entreguesDesde, long estimadas,
                          long consensos, long retros, Cartao cartaoMaisVotado, long ideias) {}

    @Transactional(readOnly = true)
    public Numeros numeros(String squadId, int ano) {
        String a = squadId.toUpperCase(Locale.ROOT);
        String b = alias(a);
        LocalDate de = LocalDate.of(ano, 1, 1);
        LocalDate ate = de.plusYears(1);
        String deIso = de.atStartOfDay(RetrospectivaDoAnoAvisoService.ZONE).toInstant().toString();
        String ateIso = ate.atStartOfDay(RetrospectivaDoAnoAvisoService.ZONE).toInstant().toString();

        Map<String, Object> jira = jdbc.queryForMap(SQL_ENTREGUES, a, b, de.toString(), ate.toString());
        Map<String, Object> poker = jdbc.queryForMap(SQL_POKER, a, b, deIso, ateIso);
        Long retros = jdbc.queryForObject(SQL_RETROS, Long.class, a, b, de.atStartOfDay(), ate.atStartOfDay());
        List<Cartao> cartao = jdbc.query(SQL_CARTAO, (rs, i) -> new Cartao(rs.getString("texto").trim(), rs.getLong("votos"), rs.getInt("mes")),
                a, b, de.atStartOfDay(), ate.atStartOfDay());
        Long ideias = jdbc.queryForObject(SQL_IDEIAS, Long.class, a, b, deIso, ateIso);
        List<String> nomes = jdbc.queryForList(SQL_PESSOAS, String.class, a, b);

        String desde = (String) jira.get("desde");
        return new Numeros(nomes.size(), nomes.stream().limit(5).map(NossoAnoNumerosService::sigla).toList(),
                n(jira.get("total")), desde != null && desde.compareTo(ano + "-02-01") >= 0 ? desde : null,
                n(poker.get("estimadas")), n(poker.get("consensos")), n(retros), cartao.isEmpty() ? null : cartao.get(0), n(ideias));
    }

    /** DDWMISSI e MISSI são a mesma squad; para as outras, o alias é ela mesma. */
    static String alias(String upper) {
        return switch (upper) {
            case "DDWMISSI" -> "MISSI";
            case "MISSI" -> "DDWMISSI";
            default -> upper;
        };
    }

    static String sigla(String nome) {
        List<String> p = new ArrayList<>(List.of((nome == null ? "" : nome).trim().split("\\s+")));
        p.removeIf(String::isEmpty);
        if (p.isEmpty()) return "?";
        String s = p.get(0).substring(0, 1) + (p.size() > 1 ? p.get(p.size() - 1).substring(0, 1) : "");
        return s.toUpperCase(Locale.ROOT);
    }

    private static long n(Object v) {
        return v instanceof Number x ? x.longValue() : 0;
    }
}
