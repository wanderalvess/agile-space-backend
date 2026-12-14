package com.agilespace.backend.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Fala com um servidor HTTP de verdade (local) para provar o que o RestTemplate simulado não mostra: corpo, cabeçalho e redirecionamento. */
@DisplayName("GoogleChatClient - contra um servidor HTTP local")
class GoogleChatClientHttpTest {

    HttpServer server;
    int port;
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final List<String> contentTypes = new CopyOnWriteArrayList<>();
    final AtomicInteger evilHits = new AtomicInteger();
    volatile int status = 200;
    volatile String location;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/spaces/", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            contentTypes.add(ex.getRequestHeaders().getFirst("Content-Type"));
            if (location != null) ex.getResponseHeaders().add("Location", location);
            byte[] out = "{\"name\":\"spaces/A/messages/B\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.createContext("/evil", ex -> {
            evilHits.incrementAndGet();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private GoogleChatClient client() {
        return new GoogleChatClient("localhost,127.0.0.1");
    }

    private String url() {
        return "http://127.0.0.1:" + port + "/v1/spaces/AAAAxyz1234/messages?key=KEYKEY123&token=SECRETTOKEN";
    }

    @Test
    @DisplayName("Posta o texto em JSON UTF-8 com acentos preservados")
    void postsJsonUtf8() {
        GoogleChatClient.Result r = client().send(url(), "*Horas no Jira — DDW* · João 6h");

        assertTrue(r.ok(), String.valueOf(r.error()));
        assertEquals(1, bodies.size());
        assertTrue(bodies.get(0).contains("João 6h"), bodies.get(0));
        assertTrue(bodies.get(0).contains("\"text\""), bodies.get(0));
        assertTrue(contentTypes.get(0).toLowerCase().contains("application/json"), contentTypes.get(0));
    }

    @Test
    @DisplayName("Não segue redirecionamento: um webhook que redireciona não faz o servidor chamar outro endereço")
    void doesNotFollowRedirect() {
        status = 302;
        location = "http://127.0.0.1:" + port + "/evil";

        GoogleChatClient.Result r = client().send(url(), "x");

        assertFalse(r.ok());
        assertEquals(0, evilHits.get(), "o destino do redirecionamento não pode ser chamado");
    }
}
