package com.agilespace.backend.service;

import com.agilespace.backend.domain.SupportChatWebhook;
import com.agilespace.backend.domain.SupportTicket;
import com.agilespace.backend.repository.SupportChatWebhookRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Chamados do Suporte no Google Chat da equipe. Um webhook só, configurado por administrador.
 *
 * <p>O envio sai depois do commit e fora da requisição (o Chat pode demorar e é repetido): quem abre o chamado não espera
 * por ele, e uma falha só vira {@code last_error}, sem a URL. A mensagem leva protocolo, tipo, assunto, nome e link; o
 * texto do chamado fica no portal, porque todos no espaço leem.
 */
@Service
@Slf4j
public class SupportChatService {

    static final String ID = "SUPORTE";
    static final int MAX_SUBJECT = 200;
    static final String TEST_TEXT = "Teste do Portal Tech V&D: os chamados do Suporte passarão a chegar neste espaço.";

    /** Momentos em que a equipe precisa olhar o chamado. */
    public enum Event {
        CREATED("Chamado novo"), REQUESTER_REPLIED("Nova resposta no chamado"), REOPENED("Chamado reaberto");

        final String title;

        Event(String title) {
            this.title = title;
        }
    }

    private static final Map<String, String> TYPE_LABEL = Map.of(
            "support", "Suporte", "bug", "Bug/Erro", "suggestion", "Sugestão", "feedback", "Elogio");

    private final SupportChatWebhookRepository repository;
    private final GoogleChatClient client;
    private final String publicUrl;
    private final Executor executor;

    @Autowired
    public SupportChatService(SupportChatWebhookRepository repository, GoogleChatClient client,
                              @Value("${app.public-url:}") String publicUrl) {
        this(repository, client, publicUrl, newExecutor());
    }

    SupportChatService(SupportChatWebhookRepository repository, GoogleChatClient client, String publicUrl, Executor executor) {
        this.repository = repository;
        this.client = client;
        this.publicUrl = publicUrl == null ? "" : publicUrl.trim().replaceAll("/+$", "");
        this.executor = executor;
    }

    /** Uma mensagem por vez, na ordem; fila limitada para o Chat fora do ar não acumular memória. */
    private static ExecutorService newExecutor() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(200), r -> {
            Thread t = new Thread(r, "suporte-google-chat");
            t.setDaemon(true);
            return t;
        }, (r, ex) -> log.warn("[google-chat] suporte: fila cheia, aviso descartado"));
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService es) es.shutdown();
    }

    /** O que a tela pode saber: nunca a URL. */
    public record Status(boolean configured, String spaceHint, String lastError, LocalDateTime lastErrorAt) {
        static Status none() {
            return new Status(false, null, null, null);
        }
    }

    public Status status() {
        return repository.findById(ID).map(SupportChatService::toStatus).orElse(Status.none());
    }

    /** Valida e grava (ou troca) o webhook. {@link IllegalArgumentException} com texto em português se a URL não serve. */
    public Status save(String url, String userId) {
        String spaceId = client.validate(url);
        SupportChatWebhook w = SupportChatWebhook.builder()
                .id(ID)
                .webhookUrl(url.trim())
                .spaceHint(GoogleChatClient.tail(spaceId))
                .configuredBy(userId)
                .configuredAt(LocalDateTime.now())
                .build();
        repository.save(w);
        log.info("[google-chat] suporte: webhook configurado (espaço ...{})", w.getSpaceHint());
        return toStatus(w);
    }

    public void remove() {
        if (repository.existsById(ID)) {
            repository.deleteById(ID);
            log.info("[google-chat] suporte: webhook removido");
        }
    }

    /** Frase fixa, na hora, para conferir o espaço. Vazio = sem webhook. */
    public Optional<GoogleChatClient.Result> sendTest() {
        return repository.findById(ID).map(w -> post(w, TEST_TEXT));
    }

    /** Avisa a equipe depois do commit. Nunca lança: o chamado não depende do Chat. */
    public void notifyTeam(Event event, SupportTicket ticket) {
        try {
            String text = textFor(event, ticket);
            AfterCommit.run(() -> enqueue(text));
        } catch (RuntimeException e) {
            log.error("[google-chat] suporte: aviso não preparado: {}", e.getClass().getSimpleName());
        }
    }

    private void enqueue(String text) {
        try {
            executor.execute(() -> {
                try {
                    repository.findById(ID).ifPresent(w -> post(w, text));
                } catch (RuntimeException e) {
                    log.error("[google-chat] suporte: envio falhou: {}", e.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException e) {
            log.error("[google-chat] suporte: envio não enfileirado: {}", e.getClass().getSimpleName());
        }
    }

    private GoogleChatClient.Result post(SupportChatWebhook w, String text) {
        GoogleChatClient.Result r = client.send(w.getWebhookUrl(), text);
        String error = null;
        if (!r.ok()) {
            error = r.error() == null ? "Falha ao enviar." : r.error();
            if (error.length() > 300) error = error.substring(0, 300);
        }
        repository.recordResult(ID, error, error == null ? null : LocalDateTime.now());
        return r;
    }

    String textFor(Event event, SupportTicket t) {
        StringBuilder sb = new StringBuilder("*").append(event.title).append("* ").append(t.getProtocol());
        String type = t.getType() == null ? null : TYPE_LABEL.get(t.getType());
        if (type != null) sb.append(" · ").append(type);
        String subject = plain(t.getSubject());
        if (subject.length() > MAX_SUBJECT) subject = subject.substring(0, MAX_SUBJECT) + "…";
        sb.append('\n').append(subject);
        String who = plain(t.getRequesterName());
        if (!who.isEmpty()) sb.append("\nDe: ").append(who);
        if (!publicUrl.isEmpty() && t.getId() != null) {
            sb.append("\n<").append(publicUrl).append("/admin?tab=chamados&chamado=").append(t.getId()).append("|Abrir o chamado>");
        }
        return sb.toString();
    }

    /** Texto da pessoa numa linha e sem {@code < >}: no Chat eles viram link ou menção (ex.: {@code <users/all>} avisa todos). */
    static String plain(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").replace('<', '‹').replace('>', '›').trim();
    }

    private static Status toStatus(SupportChatWebhook w) {
        return new Status(true, w.getSpaceHint(), w.getLastError(), w.getLastErrorAt());
    }
}
