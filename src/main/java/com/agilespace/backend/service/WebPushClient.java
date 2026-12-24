package com.agilespace.backend.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.interfaces.ECPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;

/**
 * Entrega uma mensagem ao serviço de push do navegador. O endereço vem do navegador da pessoa, então o servidor só fala
 * com os serviços conhecidos ({@code app.push.allowed-hosts}), por https, e nunca segue redirecionamento: sem isso,
 * qualquer conta faria o servidor chamar um endereço qualquer. O endereço é segredo e não vai para o log.
 *
 * <p>Sem as chaves VAPID no ambiente o recurso fica desligado e a tela não o oferece.
 */
@Component
@Slf4j
public class WebPushClient {

    static final int MAX_ENDPOINT = 1000;
    private static final Duration TTL = Duration.ofHours(24);

    public enum Resultado { ENTREGUE, EXPIRADO, FALHOU }

    /** {@code erro} é texto seguro para mostrar. */
    public record Resposta(Resultado resultado, String erro) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Set<String> allowedHosts;
    private final String subject;
    private final byte[] publicKey;
    private final ECPrivateKey privateKey;

    @Autowired
    public WebPushClient(@Value("${app.push.vapid-public-key:}") String publicKey,
                         @Value("${app.push.vapid-private-key:}") String privateKey,
                         @Value("${app.push.subject:}") String subject,
                         @Value("${app.public-url:}") String publicUrl,
                         @Value("${app.push.allowed-hosts:}") String allowedHosts) {
        this.allowedHosts = GoogleChatClient.parseHosts(allowedHosts);
        String s = subject == null || subject.isBlank() ? publicUrl : subject;
        this.subject = s == null ? "" : s.trim();
        byte[] pub = null;
        ECPrivateKey priv = null;
        if (publicKey != null && !publicKey.isBlank() && privateKey != null && !privateKey.isBlank()) {
            try {
                pub = WebPushCrypto.decode(publicKey);
                priv = WebPushCrypto.privateKey(WebPushCrypto.decode(privateKey));
                conferirPar(pub, priv);
                if (!this.subject.matches("(https://|mailto:)[^\\s\"\\\\]+")) {
                    throw new GeneralSecurityException("PUSH_SUBJECT (ou APP_PUBLIC_URL) precisa começar com https:// ou mailto:");
                }
            } catch (GeneralSecurityException | IllegalArgumentException e) {
                log.error("[push] desligado: configuração inválida ({})", e.getMessage());
                pub = null;
                priv = null;
            }
        }
        this.publicKey = pub;
        this.privateKey = priv;
        log.info("[push] avisos no aparelho: {}", disponivel() ? "ATIVO" : "desligado");
    }

    private static void conferirPar(byte[] pub, ECPrivateKey priv) throws GeneralSecurityException {
        byte[] prova = {1, 2, 3};
        var s = java.security.Signature.getInstance("SHA256withECDSA");
        s.initSign(priv);
        s.update(prova);
        byte[] assinatura = s.sign();
        s.initVerify(WebPushCrypto.publicKey(pub));
        s.update(prova);
        if (!s.verify(assinatura)) throw new GeneralSecurityException("as chaves VAPID não formam um par");
    }

    public boolean disponivel() {
        return privateKey != null;
    }

    public String chavePublica() {
        return publicKey == null ? null : WebPushCrypto.encode(publicKey);
    }

    /** Confere o que o navegador mandou. {@link IllegalArgumentException} com texto em português se não serve. */
    public void validar(String endpoint, String p256dh, String auth) {
        if (!enderecoPermitido(endpoint)) {
            throw new IllegalArgumentException("Este navegador usa um serviço de avisos que o portal não reconhece.");
        }
        try {
            WebPushCrypto.publicKey(WebPushCrypto.decode(p256dh));
            if (WebPushCrypto.decode(auth).length != 16) throw new IllegalArgumentException();
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("O navegador mandou uma chave inválida. Desligue e ligue de novo.");
        }
    }

    boolean enderecoPermitido(String endpoint) {
        if (endpoint == null || endpoint.length() > MAX_ENDPOINT) return false;
        URI u;
        try {
            u = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (u.getHost() == null || u.getUserInfo() != null || u.getFragment() != null) return false;
        String host = u.getHost().toLowerCase(Locale.ROOT);
        boolean local = "localhost".equals(host) || "127.0.0.1".equals(host);
        boolean esquema = "https".equalsIgnoreCase(u.getScheme()) || (local && "http".equalsIgnoreCase(u.getScheme()));
        if (!esquema || (!local && u.getPort() != -1 && u.getPort() != 443)) return false;
        for (String h : allowedHosts) {
            if (h.startsWith("*.") ? host.endsWith(h.substring(1)) : host.equals(h)) return true;
        }
        return false;
    }

    /** Envia. Nunca lança: o resultado diz o que houve. Falha passageira é tentada mais uma vez. */
    public Resposta enviar(String endpoint, String p256dh, String auth, byte[] json) {
        if (!disponivel()) return new Resposta(Resultado.FALHOU, "Os avisos no aparelho estão desligados no servidor.");
        if (!enderecoPermitido(endpoint)) return new Resposta(Resultado.FALHOU, "Serviço de avisos não reconhecido.");
        HttpRequest pedido;
        try {
            URI u = URI.create(endpoint);
            String origem = u.getScheme() + "://" + u.getRawAuthority();
            byte[] corpo = WebPushCrypto.encrypt(json, WebPushCrypto.decode(p256dh), WebPushCrypto.decode(auth));
            pedido = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(10))
                    .header("Authorization", WebPushCrypto.vapidHeader(origem, subject,
                            Instant.now().plus(Duration.ofHours(12)).getEpochSecond(), privateKey, publicKey))
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("TTL", String.valueOf(TTL.toSeconds()))
                    .header("Urgency", "high")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(corpo)).build();
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return new Resposta(Resultado.FALHOU, "Não foi possível preparar o aviso para este aparelho.");
        }
        Resposta ultima = null;
        for (int tentativa = 1; tentativa <= 2; tentativa++) {
            try {
                int code = http.send(pedido, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (code >= 200 && code < 300) return new Resposta(Resultado.ENTREGUE, null);
                if (code == 404 || code == 410) return new Resposta(Resultado.EXPIRADO, "Este aparelho não recebe mais avisos.");
                ultima = new Resposta(Resultado.FALHOU, "O serviço de avisos respondeu com código " + code + ".");
                if (code != 429 && code < 500) return ultima;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Resposta(Resultado.FALHOU, "Envio interrompido.");
            } catch (java.io.IOException e) {
                ultima = new Resposta(Resultado.FALHOU, "Não consegui falar com o serviço de avisos.");
            }
            if (tentativa == 1) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return ultima;
                }
            }
        }
        return ultima;
    }
}
