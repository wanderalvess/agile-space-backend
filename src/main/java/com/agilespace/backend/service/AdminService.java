package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.SystemConfig;
import com.agilespace.backend.repository.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

import com.agilespace.backend.dto.UnifiedSessionDto;

@Service
@Slf4j
public class AdminService {

    @Autowired
    private SystemConfigRepository configRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // --- System Configs ---
    @Transactional(readOnly = true)
    public String getConfig(String key) {
        return configRepository.findById(key)
                .map(SystemConfig::getValue)
                .orElse(null);
    }

    @Transactional
    public void setConfig(String key, String value) {
        SystemConfig config = SystemConfig.builder()
                .key(key)
                .value(value)
                .build();
        configRepository.save(config);
    }

    // Avisos (announcements): AnnouncementService.

    // --- Audit Logs ---
    /** Os 2000 mais recentes: a tabela só cresce, e a tela baixava tudo a cada abertura. */
    @Transactional(readOnly = true)
    public List<AuditLog> getAuditLogs() {
        return auditLogRepository.findTop2000ByOrderByCreatedAtDesc();
    }

    @Transactional
    public AuditLog logAction(String action, String performedBy, String details) {
        AuditLog log = AuditLog.builder()
                .id(UUID.randomUUID().toString())
                .action(action)
                .performedBy(performedBy)
                .details(details)
                .createdAt(LocalDateTime.now())
                .build();
        return auditLogRepository.save(log);
    }

    // --- Aggregated Stats ---
    @Transactional(readOnly = true)
    public Map<String, Object> getSystemStats() {
        Map<String, Object> stats = new HashMap<>();

        // Executando contagens dinâmicas nas tabelas do Postgres
        long usersCount = countTableRows("users");
        long showcaseCount = countTableRows("showcase_sessions");
        long feedbackCount = countTableRows("feedbacks");
        long kanbanCount = countTableRows("user_kanban_cards");
        long releasesCount = countTableRows("app_releases");
        long pokerRoomsCount = countTableRows("poker_rooms");
        long retroBoardsCount = countTableRows("retro_boards");
        long sprintPlanningsCount = countTableRows("sprint_plannings");
        long healthCheckBoardsCount = countTableRows("health_check_boards");
        long brainstormingBoardsCount = countTableRows("brainstorming_boards");

        stats.put("totalUsers", usersCount);
        stats.put("totalShowcaseSessions", showcaseCount);
        stats.put("totalFeedbacks", feedbackCount);
        stats.put("totalKanbanCards", kanbanCount);
        stats.put("totalReleases", releasesCount);
        stats.put("totalPokerRooms", pokerRoomsCount);
        stats.put("totalRetroBoards", retroBoardsCount);
        stats.put("totalSprintPlannings", sprintPlanningsCount);
        stats.put("totalHealthCheckBoards", healthCheckBoardsCount);
        stats.put("totalBrainstormingBoards", brainstormingBoardsCount);

        // Total de cerimônias em grupo (exclui kanban, que é individual, não uma
        // "sessão" com participantes) — número que o admin usa pra "uso do sistema".
        stats.put("totalSessions", pokerRoomsCount + retroBoardsCount + sprintPlanningsCount
                + healthCheckBoardsCount + brainstormingBoardsCount + showcaseCount);
        stats.put("totalParticipations", countTotalParticipations());

        Map<String, Object> duration = computeAverageSessionDuration();
        stats.put("avgSessionDurationMinutes", duration.get("avgMinutes"));
        stats.put("sessionDurationSampleSize", duration.get("sampleSize"));

        return stats;
    }

    /**
     * Tempo médio de uso (minutos) = média de (updated_at - created_at) das cerimônias
     * que têm timestamp de atividade real: retro_boards e showcase_sessions (as únicas
     * com @UpdateTimestamp hoje — poker/health/brainstorm ainda guardam created_at como
     * String solta, sem coluna de última atividade, ver histórico de auditoria). Filtra
     * duração entre 1 min e 7 dias pra cortar ruído (sessão criada e nunca mais tocada
     * cai fora, não deveria contar como "1 semana de uso"). updated_at só populado a
     * partir de agora (coluna nova) — enquanto não houver atividade real pós-deploy,
     * sampleSize vem 0 e o frontend mostra "Em breve" em vez de inventar minuto zero.
     */
    private Map<String, Object> computeAverageSessionDuration() {
        String sql =
                "SELECT AVG(duration_minutes) AS avg_minutes, COUNT(*) AS sample_size FROM (" +
                "  SELECT EXTRACT(EPOCH FROM (updated_at - created_at)) / 60 AS duration_minutes " +
                "  FROM retro_boards WHERE updated_at IS NOT NULL AND updated_at > created_at " +
                "  UNION ALL " +
                "  SELECT EXTRACT(EPOCH FROM (updated_at - created_at)) / 60 " +
                "  FROM showcase_sessions WHERE updated_at IS NOT NULL AND updated_at > created_at " +
                ") d WHERE duration_minutes BETWEEN 1 AND 10080";

        Map<String, Object> result = new HashMap<>();
        try {
            jdbcTemplate.queryForMap(sql).forEach((k, v) -> {
                if ("avg_minutes".equals(k)) result.put("avgMinutes", v == null ? null : ((Number) v).doubleValue());
                if ("sample_size".equals(k)) result.put("sampleSize", ((Number) v).longValue());
            });
        } catch (Exception e) {
            result.put("avgMinutes", null);
            result.put("sampleSize", 0L);
        }
        return result;
    }

    /**
     * Soma o tamanho do array de participantes/membros em cada tipo de cerimônia que
     * de fato rastreia isso. retro_boards fica de fora: a entidade RetroBoard não tem
     * nenhuma coluna de participantes hoje (getSessions() já hardcoda 0 pra esse tipo),
     * então incluir daria uma soma artificialmente baixa sem deixar isso óbvio — melhor
     * omitir do que fingir que é zero de verdade.
     */
    /** Uma consulta por origem: uma tabela que mudou de forma zera só a parcela dela (e fica no log), não o total. */
    static final List<String> PARTICIPATION_QUERIES = List.of(
            "SELECT COALESCE(SUM(jsonb_array_length(participant_ids)), 0) FROM poker_rooms WHERE jsonb_typeof(participant_ids) = 'array'",
            "SELECT COALESCE(SUM(jsonb_array_length(participant_ids)), 0) FROM health_check_boards WHERE jsonb_typeof(participant_ids) = 'array'",
            "SELECT COALESCE(SUM(jsonb_array_length(participant_ids)), 0) FROM brainstorming_boards WHERE jsonb_typeof(participant_ids) = 'array'",
            // Desde a V19 e a V20 as pessoas do Planning e do Review ficam em tabelas próprias (a coluna members JSONB saiu).
            "SELECT COUNT(*) FROM sprint_planning_members",
            "SELECT COUNT(*) FROM showcase_members");

    private long countTotalParticipations() {
        long total = 0;
        for (String sql : PARTICIPATION_QUERIES) {
            try {
                Long n = jdbcTemplate.queryForObject(sql, Long.class);
                total += n != null ? n : 0L;
            } catch (Exception e) {
                log.warn("[admin-stats] participações: uma origem ficou fora do total: {}", e.getMessage());
            }
        }
        return total;
    }

    private long countTableRows(String tableName) {
        try {
            Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName, Long.class);
            return count != null ? count : 0L;
        } catch (Exception e) {
            // Tabela pode não existir ainda se a inicialização for preguiçosa
            return 0L;
        }
    }

    /** Uma consulta por tipo de sessão: se uma tabela mudar de forma, só aquele tipo some (e fica no log), não a lista inteira. */
    static final Map<String, String> SESSION_QUERIES = new LinkedHashMap<>();
    static {
        SESSION_QUERIES.put("poker", "SELECT id, title, creator_id, CAST(created_at AS VARCHAR) AS created_at, " +
                "jsonb_array_length(CASE WHEN jsonb_typeof(participant_ids) = 'array' THEN participant_ids ELSE '[]'::jsonb END) AS participant_count " +
                "FROM poker_rooms ORDER BY created_at DESC NULLS LAST LIMIT ?");
        SESSION_QUERIES.put("retro", "SELECT id, title, creator_id, CAST(created_at AS VARCHAR) AS created_at, 0 AS participant_count " +
                "FROM retro_boards ORDER BY created_at DESC NULLS LAST LIMIT ?");
        SESSION_QUERIES.put("health", "SELECT id, sprint_name AS title, creator_id, CAST(created_at AS VARCHAR) AS created_at, " +
                "jsonb_array_length(CASE WHEN jsonb_typeof(participant_ids) = 'array' THEN participant_ids ELSE '[]'::jsonb END) AS participant_count " +
                "FROM health_check_boards ORDER BY created_at DESC NULLS LAST LIMIT ?");
        SESSION_QUERIES.put("brainstorm", "SELECT id, title, creator_id, CAST(created_at AS VARCHAR) AS created_at, " +
                "jsonb_array_length(CASE WHEN jsonb_typeof(participant_ids) = 'array' THEN participant_ids ELSE '[]'::jsonb END) AS participant_count " +
                "FROM brainstorming_boards ORDER BY created_at DESC NULLS LAST LIMIT ?");
        // Review (showcase): as pessoas ficam em showcase_members desde a V20.
        SESSION_QUERIES.put("showcase", "SELECT s.id, s.name AS title, s.created_by AS creator_id, CAST(s.created_at AS VARCHAR) AS created_at, " +
                "(SELECT COUNT(*) FROM showcase_members m WHERE m.session_id = s.id) AS participant_count " +
                "FROM showcase_sessions s ORDER BY s.created_at DESC NULLS LAST LIMIT ?");
        // Desde a V19 as pessoas do planning ficam em sprint_planning_members (a coluna members JSONB não existe mais).
        SESSION_QUERIES.put("sprint_planning", "SELECT sp.id, sp.title, sp.created_by AS creator_id, CAST(sp.created_at AS VARCHAR) AS created_at, " +
                "(SELECT COUNT(*) FROM sprint_planning_members m WHERE m.planning_id = sp.id) AS participant_count " +
                "FROM sprint_plannings sp ORDER BY sp.created_at DESC NULLS LAST LIMIT ?");
    }

    // Sem @Transactional de propósito: no Postgres, um erro numa transação aborta as consultas seguintes, e a ideia
    // aqui é justamente que um tipo quebrado não esconda os outros. Cada consulta roda isolada (só leitura).
    public List<UnifiedSessionDto> getSessions(int limite) {
        int teto = Math.max(1, Math.min(limite, 5_000));
        List<UnifiedSessionDto> out = new ArrayList<>();
        for (Map.Entry<String, String> q : SESSION_QUERIES.entrySet()) {
            try {
                out.addAll(jdbcTemplate.query(q.getValue(), (rs, rowNum) -> UnifiedSessionDto.builder()
                        .id(rs.getString("id"))
                        .type(q.getKey())
                        .title(rs.getString("title"))
                        .creatorId(rs.getString("creator_id"))
                        .createdAt(rs.getString("created_at"))
                        .participantCount(rs.getInt("participant_count"))
                        .build(), teto));
            } catch (Exception e) {
                // Antes um erro aqui esvaziava a lista inteira sem aviso (foi o que escondeu o Histórico depois da V19).
                log.warn("[admin-sessoes] {} ficou fora do histórico: {}", q.getKey(), e.getMessage());
            }
        }
        // Datas vêm em formatos diferentes (ISO com T, timestamp com espaço): ordena pelo começo AAAA-MM-DD HH:MM.
        out.sort(Comparator.comparing((UnifiedSessionDto d) -> ordemData(d.getCreatedAt())).reversed());
        List<UnifiedSessionDto> recortado = out.size() > teto ? new ArrayList<>(out.subList(0, teto)) : out;
        preencherNomes(recortado);
        return recortado;
    }

    /** O autor da sessão vem como id da conta ou como e-mail (depende da ferramenta): troca por nome para a tela. */
    private void preencherNomes(List<UnifiedSessionDto> sessoes) {
        Set<String> chaves = new LinkedHashSet<>();
        for (UnifiedSessionDto s : sessoes) {
            if (s.getCreatorId() != null && !s.getCreatorId().isBlank()) chaves.add(s.getCreatorId().trim());
        }
        if (chaves.isEmpty()) return;
        Map<String, String> nomes = new HashMap<>();
        try {
            String[] ids = chaves.toArray(new String[0]);
            String[] emails = chaves.stream().map(c -> c.toLowerCase(Locale.ROOT)).toArray(String[]::new);
            jdbcTemplate.query("SELECT id, email, name FROM users WHERE id = ANY (?) OR lower(email) = ANY (?)", ps -> {
                ps.setArray(1, ps.getConnection().createArrayOf("varchar", ids));
                ps.setArray(2, ps.getConnection().createArrayOf("varchar", emails));
            }, rs -> {
                String nome = rs.getString("name");
                if (nome == null || nome.isBlank()) return;
                nomes.put(rs.getString("id"), nome.trim());
                String email = rs.getString("email");
                if (email != null) nomes.put(email.toLowerCase(Locale.ROOT), nome.trim());
            });
        } catch (Exception e) {
            log.warn("[admin-sessoes] nomes dos autores indisponíveis: {}", e.getMessage());
            return;
        }
        for (UnifiedSessionDto s : sessoes) {
            String c = s.getCreatorId();
            if (c == null) continue;
            String nome = nomes.get(c.trim());
            if (nome == null) nome = nomes.get(c.trim().toLowerCase(Locale.ROOT));
            s.setCreatorName(nome);
        }
    }

    static String ordemData(String createdAt) {
        if (createdAt == null) return "";
        String s = createdAt.replace('T', ' ');
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    /**
     * O que apagar por tipo de sessão, na ordem (filhas antes da sala). Só Planning e Review têm cascata no banco; as outras
     * deixariam votos, cards e participantes órfãos, e a Retro nem saía: retro_board_columns tem chave estrangeira sem cascata.
     */
    static final Map<String, List<String>> SESSION_DELETES = Map.of(
            "poker", List.of(
                    "DELETE FROM poker_votes WHERE room_id = ?",
                    "DELETE FROM poker_rounds WHERE room_id = ?",
                    "DELETE FROM poker_chat_messages WHERE room_id = ?",
                    "DELETE FROM poker_participants WHERE room_id = ?",
                    "DELETE FROM poker_rooms WHERE id = ?"),
            "retro", List.of(
                    "DELETE FROM retro_card_votes WHERE card_id IN (SELECT id FROM retro_cards WHERE board_id = ?)",
                    "DELETE FROM retro_card_original_texts WHERE card_id IN (SELECT id FROM retro_cards WHERE board_id = ?)",
                    "DELETE FROM retro_cards WHERE board_id = ?",
                    "DELETE FROM retro_participants WHERE board_id = ?",
                    "DELETE FROM retro_chat_messages WHERE board_id = ?",
                    "DELETE FROM retro_board_columns WHERE board_id = ?",
                    "DELETE FROM retro_boards WHERE id = ?"),
            "health", List.of(
                    "DELETE FROM health_check_votes WHERE board_id = ?",
                    "DELETE FROM health_check_participants WHERE board_id = ?",
                    "DELETE FROM health_check_boards WHERE id = ?"),
            "brainstorm", List.of(
                    "DELETE FROM brainstorming_ideas WHERE board_id = ?",
                    "DELETE FROM brainstorming_groups WHERE board_id = ?",
                    "DELETE FROM brainstorming_participants WHERE board_id = ?",
                    "DELETE FROM brainstorming_boards WHERE id = ?"),
            "sprint_planning", List.of("DELETE FROM sprint_plannings WHERE id = ?"),
            "showcase", List.of("DELETE FROM showcase_sessions WHERE id = ?"));

    /** Apaga a sessão e o que depende dela, tudo ou nada. Tipo desconhecido é 400; sessão que não existe mais é 404. */
    @Transactional
    public void deleteSession(String id, String type) {
        List<String> deletes = type == null ? null : SESSION_DELETES.get(type.trim().toLowerCase(Locale.ROOT));
        if (id == null || id.isBlank() || deletes == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tipo de sessão inválido.");
        }
        int removed = 0;
        for (String sql : deletes) removed = jdbcTemplate.update(sql, id); // o último é a própria sessão
        if (removed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Esta sessão não existe mais.");
        log.info("[admin-sessoes] {} {} apagada", type, id);
    }
}
