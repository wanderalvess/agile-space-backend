package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadChatWebhook;
import com.agilespace.backend.repository.SquadChatWebhookRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Webhook do Google Chat de cada squad e os envios dos avisos (horas do Jira e entregas com dono único) a ele.
 *
 * <p>Os envios nunca lançam: falha do Chat só vira {@code last_error} (sem a URL) e não atrapalha o sino nem as outras
 * squads. O dia (ou a assinatura de risco) enviado fica gravado, para um reinício do backend depois do horário não
 * repetir a mensagem no espaço. Quem pode configurar é decidido no controller (liderança da squad).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadChatService {

    static final int MAX_KEY = 100;

    private final SquadChatWebhookRepository repository;
    private final GoogleChatClient client;

    /** O que a tela pode saber: nunca a URL (key e token são segredo), só se há webhook e qual espaço. */
    public record Status(String squadId, boolean configured, String spaceHint, LocalDate lastDigestDay,
                         String lastError, LocalDateTime lastErrorAt) {
        static Status none(String squadId) {
            return new Status(squadId, false, null, null, null, null);
        }
    }

    public Status status(String squadId) {
        return repository.findById(squadId).map(SquadChatService::toStatus).orElse(Status.none(squadId));
    }

    /** Valida e grava (ou troca) o webhook da squad. {@link IllegalArgumentException} com texto em português se a URL não serve. */
    public Status save(String squadId, String url, String userId) {
        String spaceId = client.validate(url);
        SquadChatWebhook w = repository.findById(squadId).orElseGet(SquadChatWebhook::new);
        w.setSquadId(squadId);
        w.setWebhookUrl(url.trim());
        w.setSpaceHint(GoogleChatClient.tail(spaceId));
        w.setConfiguredBy(userId);
        w.setConfiguredAt(LocalDateTime.now());
        // Espaço novo: ainda não recebeu nada, então o controle do que já foi enviado recomeça.
        w.setLastDigestDay(null);
        w.setLastRiskKey(null);
        w.setLastError(null);
        w.setLastErrorAt(null);
        repository.save(w);
        log.info("[google-chat] squad {}: webhook configurado (espaço ...{})", squadId, w.getSpaceHint());
        return toStatus(w);
    }

    public void remove(String squadId) {
        if (repository.existsById(squadId)) {
            repository.deleteById(squadId);
            log.info("[google-chat] squad {}: webhook removido", squadId);
        }
    }

    /** Posta uma frase fixa para a liderança conferir que o espaço certo foi ligado. Vazio = squad sem webhook. */
    public Optional<GoogleChatClient.Result> sendTest(String squadId, String squadName) {
        Optional<SquadChatWebhook> found = repository.findById(squadId);
        if (found.isEmpty()) return Optional.empty();
        SquadChatWebhook w = found.get();
        GoogleChatClient.Result r = client.send(w.getWebhookUrl(), testText(squadId, squadName));
        record(w, r);
        return Optional.of(r);
    }

    /**
     * Frase do teste: diz quais avisos da squad chegam ao espaço. Nome que já começa com "Squad" não ganha o "da squad"
     * repetido ("os avisos da Squad Missão", não "da squad Squad Missão").
     */
    static String testText(String squadId, String squadName) {
        String name = squadName == null || squadName.isBlank() ? squadId : squadName.trim();
        String quem = name != null && name.toLowerCase(java.util.Locale.ROOT).startsWith("squad ") ? "da " + name : "da squad " + name;
        return "Teste do Portal Tech V&D: os avisos " + quem
                + " (horas, entregas de dono único, discrepâncias e ações da sprint) passarão a chegar neste espaço.";
    }

    /** Envia o aviso de horas de {@code day} uma vez só. Devolve true se postou agora. */
    public boolean postDigest(String squadId, LocalDate day, String text) {
        try {
            Optional<SquadChatWebhook> found = repository.findById(squadId);
            if (found.isEmpty()) return false;
            SquadChatWebhook w = found.get();
            if (w.getLastDigestDay() != null && !w.getLastDigestDay().isBefore(day)) return false;
            GoogleChatClient.Result r = client.send(w.getWebhookUrl(), text);
            if (r.ok()) w.setLastDigestDay(day);
            record(w, r);
            return r.ok();
        } catch (RuntimeException e) {
            log.error("[google-chat] squad {}: aviso de horas falhou: {}", squadId, e.getClass().getSimpleName());
            return false;
        }
    }

    /** Resultado de um envio pedido pela liderança. */
    public enum Delivery { SENT, NOT_CONFIGURED, FAILED }

    /**
     * Envia agora, a pedido da liderança, sem o controle de "uma vez por dia": serve para reenviar o status depois de
     * alguém ajustar as horas. Não mexe no dia já enviado pelo aviso das 07:30. Nunca lança.
     */
    public Delivery postNow(String squadId, String text) {
        try {
            Optional<SquadChatWebhook> found = repository.findById(squadId);
            if (found.isEmpty()) return Delivery.NOT_CONFIGURED;
            SquadChatWebhook w = found.get();
            GoogleChatClient.Result r = client.send(w.getWebhookUrl(), text);
            record(w, r);
            return r.ok() ? Delivery.SENT : Delivery.FAILED;
        } catch (RuntimeException e) {
            log.error("[google-chat] squad {}: envio imediato falhou: {}", squadId, e.getClass().getSimpleName());
            return Delivery.FAILED;
        }
    }

    /** Envia o aviso de entregas com dono único uma vez por assinatura. Devolve true se postou agora. */
    public boolean postRisk(String squadId, String key, String text) {
        try {
            Optional<SquadChatWebhook> found = repository.findById(squadId);
            if (found.isEmpty()) return false;
            SquadChatWebhook w = found.get();
            String k = key.length() > MAX_KEY ? key.substring(0, MAX_KEY) : key;
            if (k.equals(w.getLastRiskKey())) return false;
            GoogleChatClient.Result r = client.send(w.getWebhookUrl(), text);
            if (r.ok()) w.setLastRiskKey(k);
            record(w, r);
            return r.ok();
        } catch (RuntimeException e) {
            log.error("[google-chat] squad {}: aviso de risco falhou: {}", squadId, e.getClass().getSimpleName());
            return false;
        }
    }

    private void record(SquadChatWebhook w, GoogleChatClient.Result r) {
        if (r.ok()) {
            w.setLastError(null);
            w.setLastErrorAt(null);
        } else {
            String msg = r.error() == null ? "Falha ao enviar." : r.error();
            w.setLastError(msg.length() > 300 ? msg.substring(0, 300) : msg);
            w.setLastErrorAt(LocalDateTime.now());
        }
        repository.save(w);
    }

    private static Status toStatus(SquadChatWebhook w) {
        return new Status(w.getSquadId(), true, w.getSpaceHint(), w.getLastDigestDay(), w.getLastError(), w.getLastErrorAt());
    }
}
