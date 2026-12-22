package com.agilespace.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

/**
 * Os números do ano da pessoa logada, só com o que o Portal guarda (as horas do Jira vêm de "Meu trabalho").
 * Conta apenas o que é dela: nada aqui compara pessoas nem mostra o que outra pessoa fez.
 */
@Service
@RequiredArgsConstructor
public class RetrospectivaDoAnoService {

    static final int PRIMEIRO_ANO = 2025;
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    /** Revotar a mesma tarefa conta uma vez; pulada ou cancelada não conta. */
    static final String SQL_POKER = """
            SELECT count(DISTINCT room_id) AS salas,
                   count(DISTINCT room_id || '|' || coalesce(issue_id, topic, id)) AS tarefas,
                   count(DISTINCT CASE WHEN stats ->> 'consensus' = 'true' THEN room_id || '|' || coalesce(issue_id, topic, id) END) AS consensos
              FROM poker_rounds
             WHERE round_timestamp >= ? AND round_timestamp < ?
               AND NOT coalesce(skipped, false) AND NOT coalesce(cancelled, false)
               AND votes @> jsonb_build_array(jsonb_build_object('participantId', ?::text))
            """;
    static final String SQL_RETROS = """
            SELECT count(DISTINCT b.id) FROM retro_boards b JOIN retro_participants p ON p.board_id = b.id
             WHERE p.user_id = ? AND b.created_at >= ? AND b.created_at < ?
            """;
    /** Cartão trazido de uma retro anterior não é cartão novo. */
    static final String SQL_CARTOES = """
            SELECT count(DISTINCT c.id) AS cartoes, count(v.user_id) AS votos
              FROM retro_cards c JOIN retro_boards b ON b.id = c.board_id
              LEFT JOIN retro_card_votes v ON v.card_id = c.id AND v.user_id <> c.author_id
             WHERE c.author_id = ? AND c.carried_from_board_id IS NULL AND b.created_at >= ? AND b.created_at < ?
            """;
    static final String SQL_IDEIAS = "SELECT count(*) FROM brainstorming_ideas WHERE author_id = ? AND created_at >= ? AND created_at < ?";

    private final JdbcTemplate jdbc;

    public record Numeros(int ano, long pokerSalas, long pokerTarefas, long pokerConsensos,
                          long retros, long retroCartoes, long retroVotosRecebidos, long ideias) {}

    @Transactional(readOnly = true)
    public Numeros numeros(String userId, int ano) {
        if (ano < PRIMEIRO_ANO || ano > LocalDate.now(ZONE).getYear()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ano inválido.");
        }
        LocalDate de = LocalDate.of(ano, 1, 1);
        LocalDate ate = de.plusYears(1);
        // Poker e brainstorming guardam o instante em texto ISO (UTC): a comparação é por texto, com a virada de Brasília.
        String deIso = de.atStartOfDay(ZONE).toInstant().toString();
        String ateIso = ate.atStartOfDay(ZONE).toInstant().toString();

        Map<String, Object> poker = jdbc.queryForMap(SQL_POKER, deIso, ateIso, userId);
        Long retros = jdbc.queryForObject(SQL_RETROS, Long.class, userId, de.atStartOfDay(), ate.atStartOfDay());
        Map<String, Object> cartoes = jdbc.queryForMap(SQL_CARTOES, userId, de.atStartOfDay(), ate.atStartOfDay());
        Long ideias = jdbc.queryForObject(SQL_IDEIAS, Long.class, userId, deIso, ateIso);
        return new Numeros(ano, n(poker.get("salas")), n(poker.get("tarefas")), n(poker.get("consensos")),
                n(retros), n(cartoes.get("cartoes")), n(cartoes.get("votos")), n(ideias));
    }

    private static long n(Object v) {
        return v instanceof Number x ? x.longValue() : 0;
    }
}
