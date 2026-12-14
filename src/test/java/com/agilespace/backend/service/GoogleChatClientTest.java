package com.agilespace.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("GoogleChatClient - webhook de entrada do Google Chat")
class GoogleChatClientTest {

    static final String URL = "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=KEYKEY123&token=SECRETTOKEN%3D";

    RestTemplate rest;
    MockRestServiceServer server;
    GoogleChatClient client;

    @BeforeEach
    void setup() {
        rest = new RestTemplate();
        server = MockRestServiceServer.bindTo(rest).build();
        client = new GoogleChatClient(rest, Set.of("chat.googleapis.com"), 0, 0);
    }

    @Test
    @DisplayName("Aceita a URL copiada do Chat e devolve o id do espaço")
    void acceptsRealUrl() {
        assertEquals("AAAAxyz1234", client.validate(URL));
        assertEquals("AAAAxyz1234", client.validate("  " + URL + "  "));
    }

    @Test
    @DisplayName("Recusa host que não é o do Google Chat, http, usuário na URL, porta estranha e caminho diferente")
    void rejectsOtherTargets() {
        String[] bad = {
                "",
                "   ",
                "https://evil.example.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "http://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "https://user:pw@chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "https://chat.googleapis.com:8443/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "https://chat.googleapis.com.evil.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/members?key=k&token=t",
                "https://chat.googleapis.com/v1/spaces/../messages?key=k&token=t",
                "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t#frag",
                "https://localhost/v1/spaces/AAAAxyz1234/messages?key=k&token=t",
                "não é url",
        };
        for (String u : bad) {
            assertThrows(IllegalArgumentException.class, () -> client.validate(u), u);
        }
    }

    @Test
    @DisplayName("Exige key e token na URL")
    void requiresKeyAndToken() {
        assertThrows(IllegalArgumentException.class, () -> client.validate("https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages"));
        assertThrows(IllegalArgumentException.class, () -> client.validate("https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=k"));
        assertThrows(IllegalArgumentException.class, () -> client.validate("https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=k&token="));
    }

    @Test
    @DisplayName("A mensagem de erro de validação não repete a URL (key e token são segredo)")
    void validationErrorDoesNotEchoUrl() {
        String bad = "https://evil.example.com/v1/spaces/AAAAxyz1234/messages?key=KEYKEY123&token=SECRETTOKEN";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> client.validate(bad));
        assertFalse(e.getMessage().contains("SECRETTOKEN"));
        assertFalse(e.getMessage().contains("evil"));
    }

    @Test
    @DisplayName("Host liberado por configuração (servidor de teste local) aceita http e porta")
    void localHostWhenAllowed() {
        GoogleChatClient local = new GoogleChatClient(rest, Set.of("localhost"), 0, 0);
        assertEquals("AAAAxyz1234", local.validate("http://localhost:8099/v1/spaces/AAAAxyz1234/messages?key=k&token=t"));
        assertThrows(IllegalArgumentException.class, () -> client.validate("http://localhost:8099/v1/spaces/AAAAxyz1234/messages?key=k&token=t"));
    }

    @Test
    @DisplayName("Envia POST com JSON {\"text\": ...}")
    void sendsText() {
        server.expect(requestTo(URL.replace("%3D", "%3D")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"text\":\"oi *time*\"}"))
                .andRespond(withSuccess("{\"name\":\"spaces/A/messages/B\"}", MediaType.APPLICATION_JSON));

        GoogleChatClient.Result r = client.send(URL, "oi *time*");

        assertTrue(r.ok());
        assertEquals(200, r.status());
        server.verify();
    }

    @Test
    @DisplayName("Erro do cliente (404) não é repetido e a mensagem não traz a URL")
    void clientErrorNoRetry() {
        server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        GoogleChatClient.Result r = client.send(URL, "x");

        assertFalse(r.ok());
        assertEquals(404, r.status());
        assertTrue(r.error().contains("404"));
        assertFalse(r.error().contains("SECRETTOKEN"));
        server.verify(); // exatamente uma chamada
    }

    @Test
    @DisplayName("503 e 429 são repetidos até dar certo")
    void retriesTransientErrors() {
        server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(method(HttpMethod.POST)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        GoogleChatClient.Result r = client.send(URL, "x");

        assertTrue(r.ok());
        server.verify();
    }

    @Test
    @DisplayName("Desiste depois de 3 tentativas e devolve o erro, sem lançar")
    void givesUpAfterMaxAttempts() {
        for (int i = 0; i < GoogleChatClient.MAX_ATTEMPTS; i++) {
            server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        }

        GoogleChatClient.Result r = client.send(URL, "x");

        assertFalse(r.ok());
        assertEquals(502, r.status());
        server.verify();
    }

    @Test
    @DisplayName("Redirecionamento (3xx) não é seguido nem tratado como sucesso")
    void redirectIsFailure() {
        server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.FOUND).header("Location", "https://evil.example.com/"));

        GoogleChatClient.Result r = client.send(URL, "x");

        assertFalse(r.ok());
        server.verify();
    }

    @Test
    @DisplayName("URL inválida não chega a abrir conexão")
    void invalidUrlNoCall() {
        GoogleChatClient.Result r = client.send("https://evil.example.com/v1/spaces/AAAAxyz1234/messages?key=k&token=t", "x");
        assertFalse(r.ok());
        server.verify();
    }

    @Test
    @DisplayName("tail devolve os 4 últimos caracteres do id do espaço")
    void tail() {
        assertEquals("1234", GoogleChatClient.tail("AAAAxyz1234"));
        assertEquals("ab", GoogleChatClient.tail("ab"));
        assertEquals("", GoogleChatClient.tail(null));
    }
}
