package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserChatWebhook;
import com.agilespace.backend.repository.UserChatWebhookRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * "Meu Google Chat": o webhook que cada pessoa configura para receber os proprios avisos num espaco do Chat. So a
 * propria pessoa le ou muda o dela. Os envios nunca lancam: falha do Chat vira {@code last_error} (sem a URL) e nao
 * atrapalha o sino.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserChatService {

    private final UserChatWebhookRepository repository;
    private final GoogleChatClient client;

    /** O que a tela pode saber: nunca a URL, so se ha webhook e qual espaco. */
    public record Status(boolean configured, String spaceHint, String lastError, LocalDateTime lastErrorAt) {
        static Status none() {
            return new Status(false, null, null, null);
        }
    }

    public Status status(String userId) {
        return repository.findById(userId).map(UserChatService::toStatus).orElse(Status.none());
    }

    /** Valida e grava (ou troca) o webhook da pessoa. {@link IllegalArgumentException} com texto em portugues se a URL nao serve. */
    public Status save(String userId, String url) {
        String spaceId = client.validate(url);
        UserChatWebhook w = repository.findById(userId).orElseGet(UserChatWebhook::new);
        w.setUserId(userId);
        w.setWebhookUrl(url.trim());
        w.setSpaceHint(GoogleChatClient.tail(spaceId));
        w.setConfiguredAt(LocalDateTime.now());
        w.setLastError(null);
        w.setLastErrorAt(null);
        repository.save(w);
        log.info("[google-chat] pessoa {}: webhook pessoal configurado (espaco ...{})", userId, w.getSpaceHint());
        return toStatus(w);
    }

    public void remove(String userId) {
        if (repository.existsById(userId)) {
            repository.deleteById(userId);
            log.info("[google-chat] pessoa {}: webhook pessoal removido", userId);
        }
    }

    /** Frase fixa para a pessoa conferir que o espaco certo foi ligado. Vazio = sem webhook. */
    static final String TEST_TEXT = "Teste do Portal Tech V&D: os seus avisos pessoais (lembretes pessoais, discrepâncias da sprint e o seu resumo do ano) "
            + "passarão a chegar neste espaço.";

    public Optional<GoogleChatClient.Result> sendTest(String userId) {
        return send(userId, TEST_TEXT);
    }

    /** Envia o texto ao Chat da pessoa. Vazio = sem webhook. Nunca lanca. */
    public Optional<GoogleChatClient.Result> send(String userId, String text) {
        try {
            Optional<UserChatWebhook> found = repository.findById(userId);
            if (found.isEmpty()) return Optional.empty();
            UserChatWebhook w = found.get();
            GoogleChatClient.Result r = client.send(w.getWebhookUrl(), text);
            if (r.ok()) {
                w.setLastError(null);
                w.setLastErrorAt(null);
            } else {
                String msg = r.error() == null ? "Falha ao enviar." : r.error();
                w.setLastError(msg.length() > 300 ? msg.substring(0, 300) : msg);
                w.setLastErrorAt(LocalDateTime.now());
            }
            repository.save(w);
            return Optional.of(r);
        } catch (RuntimeException e) {
            log.error("[google-chat] pessoa {}: envio falhou: {}", userId, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Status toStatus(UserChatWebhook w) {
        return new Status(true, w.getSpaceHint(), w.getLastError(), w.getLastErrorAt());
    }
}
