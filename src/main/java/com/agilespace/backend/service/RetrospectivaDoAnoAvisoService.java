package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/**
 * Convida cada pessoa a ver a janela "Obrigado por (ano)", uma vez por ano: no sino e, para quem ligou, no Google Chat
 * dela. A mensagem não leva números, porque o espaço do Chat pode ter mais gente e os números são só da pessoa.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RetrospectivaDoAnoAvisoService {

    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String DEDUPE = "RETROSPECTIVA_ANO:";

    /** Contas ativas com alguma participação no ano, a mesma regra da janela: sem número, não há o que ver. */
    static final String SQL_QUEM = """
            SELECT u.id FROM users u
             WHERE coalesce(u.is_active, true) AND NOT coalesce(u.is_guest, false)
               AND u.id IN (
                   SELECT v.voto ->> 'participantId'
                     FROM poker_rounds r
                     CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(r.votes) = 'array' THEN r.votes ELSE '[]'::jsonb END) AS v(voto)
                    WHERE r.round_timestamp >= ? AND r.round_timestamp < ?
                      AND NOT coalesce(r.skipped, false) AND NOT coalesce(r.cancelled, false)
                   UNION
                   SELECT p.user_id FROM retro_participants p JOIN retro_boards b ON b.id = p.board_id
                    WHERE b.created_at >= ? AND b.created_at < ?
                   UNION
                   SELECT i.author_id FROM brainstorming_ideas i WHERE i.created_at >= ? AND i.created_at < ?)
             ORDER BY u.id
            """;

    private final JdbcTemplate jdbc;
    private final NotificationService notificationService;
    private final UserChatService userChatService;

    /** Endereço do portal para o link no Google Chat. Vazio = a mensagem sai sem link. */
    @Value("${app.public-url:}")
    private String publicUrl;

    /** Ano em pauta: de 15/12 a 5/1 (em janeiro ainda é o que acabou). Null fora do período. Igual ao da tela. */
    static Integer anoEmPauta(LocalDate hoje) {
        if (hoje.getMonthValue() == 12 && hoje.getDayOfMonth() >= 15) return hoje.getYear();
        return hoje.getMonthValue() == 1 && hoje.getDayOfMonth() <= 5 ? Integer.valueOf(hoje.getYear() - 1) : null;
    }

    /**
     * Avisa quem ainda não recebeu o convite deste ano. O sino guarda quem já recebeu, então rodar de novo não repete, e o
     * Chat só vai para quem o sino acabou de avisar (quem desligou este tipo de aviso não recebe em lugar nenhum).
     */
    public int avisar(LocalDate hoje) {
        Integer ano = anoEmPauta(hoje);
        if (ano == null) return 0;
        LocalDate de = LocalDate.of(ano, 1, 1);
        LocalDate ate = de.plusYears(1);
        String deIso = de.atStartOfDay(ZONE).toInstant().toString();
        String ateIso = ate.atStartOfDay(ZONE).toInstant().toString();
        List<String> quem = jdbc.queryForList(SQL_QUEM, String.class, deIso, ateIso, de.atStartOfDay(), ate.atStartOfDay(), deIso, ateIso);
        if (quem.isEmpty()) return 0;

        Set<String> avisados = notificationService.notifyUsers(quem, new NotificationService.Draft(Notification.REMINDER,
                "Obrigado por " + ano, "Veja o que você fez no ano: Poker, retros, ideias e horas no Jira. Só você vê os seus números.",
                link(ano), null, null, DEDUPE + ano), UserSignalService.NOTIFICATION);
        int noChat = 0;
        for (String id : avisados) {
            if (userChatService.send(id, textoDoChat(ano, publicUrl)).filter(GoogleChatClient.Result::ok).isPresent()) noChat++;
        }
        if (!avisados.isEmpty()) log.info("[retrospectiva-ano] {}: {} pessoa(s) avisada(s), {} também no Google Chat", ano, avisados.size(), noChat);
        return avisados.size();
    }

    static String link(int ano) {
        return "/?retrospectiva=" + ano;
    }

    static String textoDoChat(int ano, String publicUrl) {
        String texto = "Obrigado por " + ano + "! O seu ano no Portal Tech V&D está pronto: Poker, retros, ideias e horas no Jira. "
                + "Os números aparecem só para você, no portal.";
        if (publicUrl == null || publicUrl.isBlank()) return texto;
        return texto + "\n<" + publicUrl.trim().replaceAll("/+$", "") + link(ano) + "|Ver o meu " + ano + ">";
    }
}
