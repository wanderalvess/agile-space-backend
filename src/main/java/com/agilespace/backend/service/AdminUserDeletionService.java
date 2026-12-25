package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin › Usuários › Apagar: remove de vez uma conta INATIVA (é preciso desativar antes). Some o que é da pessoa
 * (vínculos, chaves de API, tokens do Jira/TDN, preferências, notas, notificações); o histórico coletivo (votos,
 * participação em salas, horas lançadas, feedbacks) fica, com autor desconhecido. A linha do time que ela reivindicou
 * volta a ficar livre. Tudo numa transação: ou apaga tudo, ou nada.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminUserDeletionService {

    /** Tabela -> coluna com o id da pessoa. Dados só dela (ou que travam a exclusão, como link_requests). */
    static final List<String[]> PESSOAIS = List.of(
            new String[]{"project_member_roles", "user_id"},
            new String[]{"user_permissions", "user_id"},
            new String[]{"api_keys", "owner_user_id"},
            new String[]{"user_jira_configs", "user_id"},
            new String[]{"user_tdn_configs", "user_id"},
            new String[]{"knowledge_user_ai_settings", "user_id"},
            new String[]{"knowledge_conversations", "user_id"},
            new String[]{"user_kanban_cards", "user_id"},
            new String[]{"user_quick_links", "user_id"},
            new String[]{"user_snippets", "user_id"},
            new String[]{"user_sticky_notes", "user_id"},
            new String[]{"user_focus_sessions", "user_id"},
            new String[]{"meu_trabalho_manual", "user_id"},
            new String[]{"meu_trabalho_nota", "user_id"},
            new String[]{"personal_alert", "user_id"},
            new String[]{"user_ui_preferences", "user_id"},
            new String[]{"nosso_ano_frase", "user_id"},
            new String[]{"nosso_ano_reacao", "user_id"},
            new String[]{"nosso_ano_recado", "user_id"},
            new String[]{"user_acompanhamento_pref", "user_id"},
            new String[]{"user_acompanhamento_setting", "user_id"},
            new String[]{"acompanhamento_designee", "user_id"},
            new String[]{"discrepancia_aviso_pessoal", "user_id"},
            new String[]{"notification_preference", "user_id"},
            new String[]{"user_chat_webhook", "user_id"},
            new String[]{"push_subscription", "user_id"},
            new String[]{"push_preference", "user_id"},
            new String[]{"notifications", "user_id"},
            new String[]{"announcement_dismissals", "user_id"},
            new String[]{"prompt_favorites", "user_id"},
            new String[]{"link_requests", "requester_user_id"});

    private final UserRepository userRepository;
    private final JdbcTemplate jdbc;

    public record Resultado(String id, String email, Map<String, Integer> removidos) {}

    @Transactional
    public Resultado apagar(String alvoId, String quemPede) {
        User u = userRepository.findById(alvoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada."));
        if (alvoId.equals(quemPede)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Você não pode apagar a sua própria conta.");
        }
        if (u.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Desative a conta antes de apagar.");
        }
        Map<String, Integer> removidos = new LinkedHashMap<>();
        for (String[] t : PESSOAIS) {
            int n = jdbc.update("DELETE FROM " + t[0] + " WHERE " + t[1] + " = ?", alvoId);
            if (n > 0) removidos.put(t[0], n);
        }
        int livres = jdbc.update("UPDATE squad_members SET claimed_by_uid = NULL WHERE claimed_by_uid = ?", alvoId);
        if (livres > 0) removidos.put("squad_members (reivindicação desfeita)", livres);
        int apagou = jdbc.update("DELETE FROM users WHERE id = ? AND is_active = false", alvoId);
        if (apagou != 1) {
            // Alguém reativou a conta entre a leitura e agora: desfaz tudo.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A conta foi reativada: nada foi apagado.");
        }
        log.info("[admin] conta {} ({}) apagada por {}: {}", alvoId, u.getEmail(), quemPede, removidos);
        return new Resultado(alvoId, u.getEmail(), removidos);
    }
}
