package com.agilespace.backend.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Posta texto num espaço do Google Chat por webhook de entrada
 * ({@code https://chat.googleapis.com/v1/spaces/ESPACO/messages?key=...&token=...}). Comunicação de mão única: não lê
 * nada do espaço.
 *
 * <p>A URL leva {@code key} e {@code token}, então é segredo: nada aqui a coloca em log, em mensagem de erro ou em
 * resposta. Como quem configura é liderança de squad (não admin), o servidor só posta em hosts liberados
 * ({@code app.google-chat.allowed-hosts}, padrão {@code chat.googleapis.com}) e nunca segue redirecionamento: sem isso,
 * qualquer líder faria o servidor chamar um endereço qualquer.
 *
 * <p>O Chat aceita cerca de 1 mensagem por segundo por espaço; os envios ao mesmo espaço esperam esse intervalo. Falha de
 * cota (429), do servidor (5xx) ou de rede é repetida com espera crescente; erro do cliente (4xx) não é repetido.
 */
@Component
@Slf4j
public class GoogleChatClient {

    static final int MAX_URL_LENGTH = 800;
    static final int MAX_ATTEMPTS = 3;
    private static final Pattern PATH = Pattern.compile("^/v1/spaces/([A-Za-z0-9_-]{3,64})/messages$");

    /** Resultado de um envio. {@code error} é texto seguro para mostrar (sem URL). */
    public record Result(boolean ok, Integer status, String error) {
        static Result success(int status) { return new Result(true, status, null); }
        static Result failure(Integer status, String error) { return new Result(false, status, error); }
    }

    private final RestTemplate http;
    private final Set<String> allowedHosts;
    private final long minIntervalMillis;
    private final long retryDelayMillis;
    private final Map<String, Long> lastSendBySpace = new ConcurrentHashMap<>();

    @Autowired
    public GoogleChatClient(@Value("${app.google-chat.allowed-hosts:chat.googleapis.com}") String allowedHosts) {
        this(newRestTemplate(), parseHosts(allowedHosts), 1100L, 1000L);
    }

    GoogleChatClient(RestTemplate http, Set<String> allowedHosts, long minIntervalMillis, long retryDelayMillis) {
        this.http = http;
        this.allowedHosts = allowedHosts;
        this.minIntervalMillis = minIntervalMillis;
        this.retryDelayMillis = retryDelayMillis;
    }

    private static RestTemplate newRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws java.io.IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(10_000);
        return new RestTemplate(factory);
    }

    static Set<String> parseHosts(String csv) {
        Set<String> hosts = new HashSet<>();
        if (csv != null) {
            Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                    .forEach(h -> hosts.add(h.toLowerCase(Locale.ROOT)));
        }
        return hosts;
    }

    private static boolean isLocal(String host) {
        return "localhost".equals(host) || "127.0.0.1".equals(host);
    }

    /**
     * Confere a URL do webhook e devolve o id do espaço. Lança {@link IllegalArgumentException} com texto em português,
     * sem repetir a URL, quando não serve.
     */
    public String validate(String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) throw new IllegalArgumentException("Cole a URL do webhook do Google Chat.");
        if (url.length() > MAX_URL_LENGTH) throw new IllegalArgumentException("A URL do webhook é grande demais.");
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Isso não parece uma URL de webhook do Google Chat.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean local = isLocal(host);
        boolean schemeOk = "https".equalsIgnoreCase(uri.getScheme()) || (local && "http".equalsIgnoreCase(uri.getScheme()));
        if (!schemeOk || !allowedHosts.contains(host) || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Use a URL copiada do webhook do Google Chat (começa com https://chat.googleapis.com/).");
        }
        if (!local && uri.getPort() != -1 && uri.getPort() != 443) {
            throw new IllegalArgumentException("Use a URL copiada do webhook do Google Chat (começa com https://chat.googleapis.com/).");
        }
        Matcher m = PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
        if (!m.matches()) {
            throw new IllegalArgumentException("A URL não tem o formato de um webhook do Google Chat (.../v1/spaces/ESPACO/messages?key=...&token=...).");
        }
        boolean hasKey = false;
        boolean hasToken = false;
        String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0 || eq == pair.length() - 1) continue;
            String name = pair.substring(0, eq);
            if (name.equals("key")) hasKey = true;
            if (name.equals("token")) hasToken = true;
        }
        if (!hasKey || !hasToken) {
            throw new IllegalArgumentException("A URL está incompleta: copie o link inteiro do webhook, com key e token.");
        }
        return m.group(1);
    }

    /** Posta {@code text} no espaço do webhook. Nunca lança: o resultado diz se deu certo. */
    public Result send(String webhookUrl, String text) {
        String spaceId;
        try {
            spaceId = validate(webhookUrl);
        } catch (IllegalArgumentException e) {
            return Result.failure(null, e.getMessage());
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("application", "json", StandardCharsets.UTF_8));
        HttpEntity<Map<String, String>> entity = new HttpEntity<>(Map.of("text", text), headers);
        URI uri = URI.create(webhookUrl.trim());

        Result last = Result.failure(null, "Não consegui falar com o Google Chat.");
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            throttle(spaceId);
            boolean retryable;
            try {
                ResponseEntity<String> resp = http.exchange(uri, HttpMethod.POST, entity, String.class);
                int code = resp.getStatusCode().value();
                if (resp.getStatusCode().is2xxSuccessful()) return Result.success(code);
                // 3xx: não seguimos redirecionamento de propósito.
                return Result.failure(code, "O Google Chat respondeu com código " + code + ".");
            } catch (HttpStatusCodeException e) {
                int code = e.getStatusCode().value();
                retryable = code == 429 || code >= 500;
                last = Result.failure(code, messageFor(code));
            } catch (ResourceAccessException e) {
                retryable = true;
                last = Result.failure(null, "Não consegui falar com o Google Chat (sem conexão ou demorou demais).");
            } catch (RestClientException e) {
                retryable = false;
                last = Result.failure(null, "Não consegui enviar ao Google Chat.");
            }
            // Só o código vai ao log: a mensagem da exceção traz a URL com key e token.
            log.warn("[google-chat] espaço ...{} falhou (tentativa {}/{}): {}", tail(spaceId), attempt, MAX_ATTEMPTS,
                    last.status() != null ? last.status() : "rede");
            if (!retryable || attempt == MAX_ATTEMPTS) break;
            sleep(retryDelayMillis * attempt);
        }
        return last;
    }

    static String messageFor(int code) {
        return switch (code) {
            case 400 -> "O Google Chat recusou a mensagem (código 400).";
            case 401, 403 -> "O Google Chat não aceitou o webhook (código " + code + "). Ele pode ter sido removido ou desativado.";
            case 404 -> "O Google Chat não encontrou o espaço (código 404). O webhook pode ter sido removido.";
            case 429 -> "O Google Chat pediu para esperar (código 429).";
            default -> "O Google Chat respondeu com código " + code + ".";
        };
    }

    /** Últimos caracteres do id do espaço, para reconhecer o espaço na tela e no log (não é segredo). */
    public static String tail(String spaceId) {
        if (spaceId == null) return "";
        return spaceId.length() <= 4 ? spaceId : spaceId.substring(spaceId.length() - 4);
    }

    private void throttle(String spaceId) {
        if (minIntervalMillis <= 0) return;
        synchronized (lastSendBySpace) {
            long now = System.currentTimeMillis();
            long wait = lastSendBySpace.getOrDefault(spaceId, 0L) + minIntervalMillis - now;
            if (wait > 0) sleep(wait);
            lastSendBySpace.put(spaceId, System.currentTimeMillis());
        }
    }

    private static void sleep(long millis) {
        if (millis <= 0) return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
