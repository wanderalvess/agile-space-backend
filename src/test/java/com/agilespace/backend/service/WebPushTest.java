package com.agilespace.backend.service;

import com.agilespace.backend.domain.PushPreference;
import com.agilespace.backend.domain.PushSubscription;
import com.agilespace.backend.repository.PushPreferenceRepository;
import com.agilespace.backend.repository.PushSubscriptionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Avisos no aparelho: criptografia, endereços permitidos, quem recebe e limpeza")
class WebPushTest {

    static final String UA_PUBLIC = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    static final String AUTH = "BTBZMqHH6r4Tts7J_aSIgg";
    static String pub;
    static String priv;

    @BeforeAll
    static void chaves() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair k = g.generateKeyPair();
        pub = WebPushCrypto.encode(WebPushCrypto.raw((ECPublicKey) k.getPublic()));
        byte[] s = ((ECPrivateKey) k.getPrivate()).getS().toByteArray();
        byte[] d = new byte[32];
        int n = Math.min(32, s.length);
        System.arraycopy(s, s.length - n, d, 32 - n, n);
        priv = WebPushCrypto.encode(d);
    }

    static WebPushClient client(String hosts) {
        return new WebPushClient(pub, priv, "", "https://portal.example.com", hosts);
    }

    @Test
    @DisplayName("Cifra igual ao exemplo oficial da RFC 8291")
    void exemploDaRfc() throws Exception {
        byte[] out = WebPushCrypto.encrypt("When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8),
                WebPushCrypto.decode(UA_PUBLIC), WebPushCrypto.decode(AUTH),
                WebPushCrypto.privateKey(WebPushCrypto.decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")),
                WebPushCrypto.decode("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"),
                WebPushCrypto.decode("DGv6ra1nlYgDCS1FRnbzlw"));
        assertEquals("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8w"
                + "EqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN", WebPushCrypto.encode(out));
    }

    @Test
    @DisplayName("Assinatura do servidor confere com a chave pública e leva o destino certo")
    void vapid() throws Exception {
        String h = WebPushCrypto.vapidHeader("https://fcm.googleapis.com", "https://portal.example.com", 99L,
                WebPushCrypto.privateKey(WebPushCrypto.decode(priv)), WebPushCrypto.decode(pub));
        String[] jwt = h.substring("vapid t=".length(), h.indexOf(", k=")).split("\\.");
        assertTrue(new String(WebPushCrypto.decode(jwt[1])).contains("\"aud\":\"https://fcm.googleapis.com\",\"exp\":99"));
        Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initVerify(WebPushCrypto.publicKey(WebPushCrypto.decode(pub)));
        s.update((jwt[0] + "." + jwt[1]).getBytes());
        assertTrue(s.verify(WebPushCrypto.decode(jwt[2])));
    }

    @Test
    @DisplayName("Só fala com os serviços de push conhecidos, por https")
    void enderecos() {
        WebPushClient c = client("fcm.googleapis.com,*.push.apple.com");
        assertTrue(c.enderecoPermitido("https://fcm.googleapis.com/fcm/send/abc"));
        assertTrue(c.enderecoPermitido("https://web.push.apple.com/abc"));
        for (String bad : new String[]{null, "", "http://fcm.googleapis.com/x", "https://fcm.googleapis.com.evil.com/x", "https://evil.com/x",
                "https://push.apple.com.evil.com/", "https://evilpush.apple.com/x", "https://169.254.169.254/", "http://localhost:8002/x",
                "https://u@fcm.googleapis.com/x", "https://fcm.googleapis.com:8443/x", "file:///etc/passwd", "https://a b"}) {
            assertFalse(c.enderecoPermitido(bad), String.valueOf(bad));
        }
        assertThrows(IllegalArgumentException.class, () -> c.validar("https://fcm.googleapis.com/x", "AAAA", AUTH));
        assertThrows(IllegalArgumentException.class, () -> c.validar("https://fcm.googleapis.com/x", UA_PUBLIC, "AAAA"));
        String foraDaCurva = UA_PUBLIC.substring(0, 80) + "AAAAAA0";
        assertThrows(IllegalArgumentException.class, () -> c.validar("https://fcm.googleapis.com/x", foraDaCurva, AUTH));
        assertDoesNotThrow(() -> c.validar("https://fcm.googleapis.com/x", UA_PUBLIC, AUTH));
    }

    @Test
    @DisplayName("Sem chaves, com par trocado ou sem contato: desligado, sem derrubar o servidor")
    void desligado() {
        assertFalse(new WebPushClient("", "", "", "https://x.com", "").disponivel());
        assertFalse(new WebPushClient(UA_PUBLIC, priv, "", "https://x.com", "").disponivel());
        assertFalse(new WebPushClient("lixo", "lixo!", "", "https://x.com", "").disponivel());
        assertFalse(new WebPushClient(pub, priv, "", "", "").disponivel());
        assertTrue(client("").disponivel());
    }

    @Test
    @DisplayName("Entrega com os cabeçalhos do protocolo; 410 vira expirado; 500 tenta de novo; 302 não é seguido")
    void entrega() throws Exception {
        AtomicInteger falhas = new AtomicInteger();
        Map<String, String> visto = new HashMap<>();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            String p = ex.getRequestURI().getPath();
            for (String h : List.of("Content-encoding", "Ttl", "Authorization")) visto.put(h, ex.getRequestHeaders().getFirst(h));
            int code = switch (p) {
                case "/ok" -> 201;
                case "/fim" -> 410;
                case "/instavel" -> falhas.getAndIncrement() == 0 ? 500 : 201;
                case "/desvio" -> 302;
                default -> 403;
            };
            if (code == 302) ex.getResponseHeaders().add("Location", "/ok");
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        srv.start();
        try {
            WebPushClient c = client("127.0.0.1");
            String base = "http://127.0.0.1:" + srv.getAddress().getPort();
            byte[] corpo = "{}".getBytes();
            assertEquals(WebPushClient.Resultado.ENTREGUE, c.enviar(base + "/ok", UA_PUBLIC, AUTH, corpo).resultado());
            assertEquals("aes128gcm", visto.get("Content-encoding"));
            assertEquals("86400", visto.get("Ttl"));
            assertTrue(visto.get("Authorization").startsWith("vapid t="));
            assertEquals(WebPushClient.Resultado.EXPIRADO, c.enviar(base + "/fim", UA_PUBLIC, AUTH, corpo).resultado());
            assertEquals(WebPushClient.Resultado.ENTREGUE, c.enviar(base + "/instavel", UA_PUBLIC, AUTH, corpo).resultado());
            assertEquals(WebPushClient.Resultado.FALHOU, c.enviar(base + "/desvio", UA_PUBLIC, AUTH, corpo).resultado());
            assertEquals(WebPushClient.Resultado.FALHOU, c.enviar(base + "/outro", UA_PUBLIC, AUTH, corpo).resultado());
        } finally {
            srv.stop(0);
        }
    }

    // ------------------------------------------------------------ PushService

    final PushSubscriptionRepository subs = mock(PushSubscriptionRepository.class);
    final PushPreferenceRepository prefs = mock(PushPreferenceRepository.class);
    final WebPushClient envio = mock(WebPushClient.class);
    final PushService service = new PushService(subs, prefs, envio, new ObjectMapper(), Runnable::run);

    static PushSubscription sub(String id, String user) {
        return PushSubscription.builder().id(id).userId(user).endpoint("https://fcm.googleapis.com/" + id).p256dh("p").auth("a").aparelho("x").build();
    }

    @Test
    @DisplayName("Tipo ligado por padrão vai a todos menos quem desligou; o texto não leva nada além do fixo")
    void quemRecebe() throws Exception {
        when(envio.disponivel()).thenReturn(true);
        when(prefs.findByTipoAndUserIdIn(eq("CONVITE"), any())).thenReturn(List.of(PushPreference.builder().userId("bob").tipo("CONVITE").ativo(false).build()));
        when(subs.findDeContasAtivas(Set.of("ana"))).thenReturn(List.of(sub("s1", "ana")));
        List<byte[]> corpos = new ArrayList<>();
        when(envio.enviar(any(), any(), any(), any())).thenAnswer(i -> {
            corpos.add(i.getArgument(3));
            return new WebPushClient.Resposta(WebPushClient.Resultado.ENTREGUE, null);
        });
        service.avisar(List.of("ana", "bob"), "INVITE:tok", "//evil.com");
        assertEquals(1, corpos.size());
        var j = new ObjectMapper().readTree(corpos.get(0));
        assertEquals("Você recebeu um convite", j.get("titulo").asText());
        assertEquals("/", j.get("url").asText());
        assertFalse(j.toString().contains("tok\""));
        verify(subs).registrar(eq("s1"), notNull(), isNull());
    }

    @Test
    @DisplayName("Tipo desligado por padrão só vai a quem ligou; lembrete pessoal vai sempre; desconhecido fica no sino")
    void padroes() {
        when(envio.disponivel()).thenReturn(true);
        service.avisar(List.of("ana"), "ANNOUNCEMENT:1", "/");
        service.avisar(List.of("ana"), "OUTRA:1", "/");
        service.avisar(List.of("ana"), null, "/");
        verify(subs, never()).findDeContasAtivas(any());
        service.avisar(List.of("ana"), "AVISO_PESSOAL:HORAS:2026-12-23:ana", "/workspace");
        verify(subs).findDeContasAtivas(Set.of("ana"));
        for (NotificationCatalog.Tipo t : NotificationCatalog.TIPOS) assertTrue(NotificationCatalog.aparelho(t.chave()).isPresent(), t.chave());
    }

    @Test
    @DisplayName("Aparelho expirado sai da lista; erro de um não impede o outro")
    void expirado() {
        when(envio.disponivel()).thenReturn(true);
        when(subs.findDeContasAtivas(any())).thenReturn(List.of(sub("s1", "ana"), sub("s2", "ana")));
        when(envio.enviar(contains("s1"), any(), any(), any())).thenReturn(new WebPushClient.Resposta(WebPushClient.Resultado.EXPIRADO, "x"));
        when(envio.enviar(contains("s2"), any(), any(), any())).thenReturn(new WebPushClient.Resposta(WebPushClient.Resultado.ENTREGUE, null));
        when(subs.apagarExpirado(any(), any())).thenThrow(new RuntimeException("banco"));
        service.avisar(List.of("ana"), "INVITE:t", "/invite/t");
        verify(subs).apagarExpirado("s1", "https://fcm.googleapis.com/s1");
        verify(subs).registrar(eq("s2"), notNull(), isNull());
    }

    @Test
    @DisplayName("Mesmo navegador muda de dono; no limite sai o mais antigo; aparelho de outra pessoa é 404")
    void aparelhos() {
        when(envio.disponivel()).thenReturn(true);
        when(subs.save(any())).thenAnswer(i -> i.getArgument(0));
        PushSubscription deBob = sub("s9", "bob");
        when(subs.findByEndpoint("e")).thenReturn(Optional.of(deBob));
        List<PushSubscription> dez = new ArrayList<>();
        for (int i = 0; i < 10; i++) dez.add(sub("d" + i, "ana"));
        when(subs.findByUserIdOrderByCriadoEmDesc("ana")).thenReturn(dez);
        assertEquals("s9", service.ligar("ana", "e", "p", "a", " Chrome <b>\n ").id());
        assertEquals("ana", deBob.getUserId());
        verify(subs).delete(dez.get(9));
        verify(subs, times(1)).delete(any());
        assertThrows(ResponseStatusException.class, () -> service.desligar("ana", "s-de-outro"));
        assertThrows(ResponseStatusException.class, () -> service.testar("ana", "s-de-outro"));
    }
}
