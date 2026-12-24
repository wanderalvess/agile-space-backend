package com.agilespace.backend.service;

import com.agilespace.backend.domain.PushPreference;
import com.agilespace.backend.domain.PushSubscription;
import com.agilespace.backend.repository.PushPreferenceRepository;
import com.agilespace.backend.repository.PushSubscriptionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Avisos no aparelho: leva ao celular ou computador, mesmo com o portal fechado, o que já chegou no sino. Sai sempre
 * depois do commit e numa fila própria: serviço de push lento ou fora do ar nunca atrasa nem derruba quem gerou o aviso.
 *
 * <p>O texto aparece na tela bloqueada, então é fixo por tipo ({@link NotificationCatalog.Aparelho}): nunca leva nome de
 * pessoa, horas nem título de item. O detalhe fica no portal.
 */
@Service
@Slf4j
public class PushService {

    static final int MAX_APARELHOS = 10;
    private static final int FILA = 1000;

    private final PushSubscriptionRepository subscriptions;
    private final PushPreferenceRepository preferences;
    private final WebPushClient client;
    private final ObjectMapper json;
    private final Executor executor;

    public record Aparelho(String id, String nome, LocalDateTime criadoEm, LocalDateTime ultimoEnvio, String ultimoErro) {}

    /** {@code disponivel=false}: o servidor não tem as chaves e a tela não oferece o recurso. */
    public record Situacao(boolean disponivel, String chavePublica, List<Aparelho> aparelhos) {}

    public record Teste(boolean ok, String mensagem) {}

    @Autowired
    public PushService(PushSubscriptionRepository subscriptions, PushPreferenceRepository preferences, WebPushClient client,
                       ObjectMapper json) {
        this(subscriptions, preferences, client, json, novaFila());
    }

    PushService(PushSubscriptionRepository subscriptions, PushPreferenceRepository preferences, WebPushClient client,
                ObjectMapper json, Executor executor) {
        this.subscriptions = subscriptions;
        this.preferences = preferences;
        this.client = client;
        this.json = json;
        this.executor = executor;
    }

    private static ExecutorService novaFila() {
        return new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(FILA), r -> {
            Thread t = new Thread(r, "web-push");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void parar() {
        if (executor instanceof ExecutorService es) es.shutdown();
    }

    // ---------------------------------------------------------------- aparelhos da pessoa

    @Transactional(readOnly = true)
    public Situacao situacao(String userId) {
        return new Situacao(client.disponivel(), client.chavePublica(),
                subscriptions.findByUserIdOrderByCriadoEmDesc(userId).stream().map(PushService::resumo).toList());
    }

    /** Liga este navegador para a pessoa. O mesmo navegador passa a ser de quem ligou por último. */
    @Transactional
    public Aparelho ligar(String userId, String endpoint, String p256dh, String auth, String nome) {
        if (!client.disponivel()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Os avisos no aparelho ainda não estão ligados no servidor.");
        }
        try {
            client.validar(endpoint, p256dh, auth);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        PushSubscription s = subscriptions.findByEndpoint(endpoint).orElse(null);
        if (s == null || !userId.equals(s.getUserId())) {
            List<PushSubscription> atuais = subscriptions.findByUserIdOrderByCriadoEmDesc(userId);
            // No limite sai o mais antigo: quase sempre um navegador que a pessoa nem usa mais.
            for (int i = MAX_APARELHOS - 1; i < atuais.size(); i++) subscriptions.delete(atuais.get(i));
        }
        if (s == null) s = PushSubscription.builder().id(UUID.randomUUID().toString()).endpoint(endpoint).build();
        if (!userId.equals(s.getUserId())) {
            s.setUserId(userId);
            s.setCriadoEm(ServerTime.now());
            s.setUltimoEnvio(null);
        }
        s.setP256dh(p256dh.trim());
        s.setAuth(auth.trim());
        s.setAparelho(nomeLimpo(nome));
        s.setUltimoErro(null);
        return resumo(subscriptions.save(s));
    }

    @Transactional
    public void desligar(String userId, String id) {
        subscriptions.delete(daPessoa(userId, id));
    }

    /** Saiu da conta: a sessão cai em todos os aparelhos, e os avisos também. */
    public void desligarTodos(String userId) {
        subscriptions.apagarDaPessoa(userId);
    }

    /** Envia na hora e espera a resposta: a pessoa está olhando para a tela. */
    public Teste testar(String userId, String id) {
        PushSubscription s = daPessoa(userId, id);
        WebPushClient.Resposta r = entregar(s, corpo("Avisos ligados neste aparelho",
                "É assim que os avisos do portal vão chegar.", "/workspace?aba=conta&sub=notificacoes", "teste"));
        return new Teste(r.resultado() == WebPushClient.Resultado.ENTREGUE,
                r.resultado() == WebPushClient.Resultado.ENTREGUE ? "Aviso enviado. Ele deve aparecer em alguns segundos."
                        : r.resultado() == WebPushClient.Resultado.EXPIRADO
                        ? "Este aparelho não recebe mais avisos e saiu da lista. Ligue de novo nele." : r.erro());
    }

    private PushSubscription daPessoa(String userId, String id) {
        return subscriptions.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Aparelho não encontrado."));
    }

    // ---------------------------------------------------------------- envio

    /** Chamado por {@link NotificationService#notifyUsers} com quem acabou de receber o aviso no sino. */
    public void avisar(Collection<String> userIds, String dedupeKey, String link) {
        if (userIds == null || userIds.isEmpty() || !client.disponivel()) return;
        NotificationCatalog.Aparelho texto = NotificationCatalog.aparelhoPorDedupeKey(dedupeKey).orElse(null);
        if (texto == null) return;
        List<String> alvos = List.copyOf(userIds);
        AfterCommit.run(() -> {
            try {
                executor.execute(() -> distribuir(alvos, texto, dedupeKey, link));
            } catch (RejectedExecutionException e) {
                log.warn("[push] fila cheia: aviso {} ficou só no sino", texto.tipo());
            }
        });
    }

    private void distribuir(List<String> alvos, NotificationCatalog.Aparelho texto, String dedupeKey, String link) {
        try {
            Set<String> querem = quemQuer(alvos, texto);
            if (querem.isEmpty()) return;
            byte[] corpo = corpo(texto.titulo(), texto.corpo(), link, UUID.nameUUIDFromBytes(dedupeKey.getBytes(StandardCharsets.UTF_8)).toString());
            for (PushSubscription s : subscriptions.findDeContasAtivas(querem)) {
                try {
                    executor.execute(() -> entregar(s, corpo));
                } catch (RejectedExecutionException e) {
                    log.warn("[push] fila cheia: um aparelho ficou sem o aviso {}", texto.tipo());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[push] aviso {} não saiu: {}", texto.tipo(), e.getClass().getSimpleName());
        }
    }

    private Set<String> quemQuer(List<String> alvos, NotificationCatalog.Aparelho texto) {
        Set<String> out = new LinkedHashSet<>(alvos);
        if (!texto.escolhivel()) return out;
        Map<String, Boolean> escolhas = new HashMap<>();
        for (PushPreference p : preferences.findByTipoAndUserIdIn(texto.tipo(), alvos)) escolhas.put(p.getUserId(), p.isAtivo());
        out.removeIf(u -> !escolhas.getOrDefault(u, texto.padrao()));
        return out;
    }

    private WebPushClient.Resposta entregar(PushSubscription s, byte[] corpo) {
        WebPushClient.Resposta r = client.enviar(s.getEndpoint(), s.getP256dh(), s.getAuth(), corpo);
        try {
            switch (r.resultado()) {
                case ENTREGUE -> subscriptions.registrar(s.getId(), ServerTime.now(), null);
                case EXPIRADO -> subscriptions.apagarExpirado(s.getId(), s.getEndpoint());
                case FALHOU -> {
                    log.warn("[push] aparelho {}: {}", s.getId(), r.erro());
                    subscriptions.registrar(s.getId(), null, r.erro());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[push] aparelho {}: resultado não gravado ({})", s.getId(), e.getClass().getSimpleName());
        }
        return r;
    }

    private byte[] corpo(String titulo, String texto, String link, String tag) {
        // Só caminho do próprio portal: o toque no aviso nunca leva a outro site.
        String url = link != null && link.startsWith("/") && !link.startsWith("//") && !link.contains("\\") ? link : "/";
        try {
            return json.writeValueAsBytes(Map.of("titulo", titulo, "corpo", texto, "url", url, "tag", tag));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nomeLimpo(String nome) {
        String n = nome == null ? "" : nome.replaceAll("[\\p{Cntrl}<>]", " ").trim();
        if (n.isEmpty()) return "Aparelho";
        return n.length() > 80 ? n.substring(0, 80) : n;
    }

    private static Aparelho resumo(PushSubscription s) {
        return new Aparelho(s.getId(), s.getAparelho(), s.getCriadoEm(), s.getUltimoEnvio(), s.getUltimoErro());
    }
}
