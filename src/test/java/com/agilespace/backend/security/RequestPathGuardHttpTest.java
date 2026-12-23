package com.agilespace.backend.security;

import com.agilespace.backend.config.ErrorMessageAdvice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Servidor HTTP de verdade (Tomcat) com os filtros reais: o texto cru do endereço só pode ser testado assim, porque
 * MockMvc e os clientes HTTP normalizam o caminho antes de enviar. Prova que nenhuma grafia alternativa de /api/...
 * alcança um controller sem login, nem /api/admin/... com papel comum.
 */
@SpringBootTest(classes = RequestPathGuardHttpTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.main.web-application-type=servlet", "spring.flyway.enabled=false"})
class RequestPathGuardHttpTest {

    private static final JwtTokenUtil JWT = new JwtTokenUtil("segredo-de-teste-com-mais-de-32-bytes!!", 3600);

    @Configuration
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class,
            ErrorMvcAutoConfiguration.class})
    @Import({RequestPathGuardFilter.class, ErrorMessageAdvice.class})
    static class App {
        @Bean JwtAuthenticationFilter jwtFilter() { return new JwtAuthenticationFilter(JWT); }
        @Bean Probe probe() { return new Probe(); }
    }

    @RestController
    static class Probe {
        @GetMapping("/api/sonda") String sonda() { return "ALCANCOU"; }
        @GetMapping("/api/admin/sonda") String admin() { return "ALCANCOU"; }
        @GetMapping("/api/item/{id}") String item(@PathVariable String id) { return "item=" + id; }
    }

    @LocalServerPort int port;

    private String get(String rawPath, String token) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            String req = "GET " + rawPath + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                    + (token == null ? "" : "Authorization: Bearer " + token + "\r\n") + "\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String token(String role) {
        return JWT.generateToken("u1", "a@b.com", "A", role, null, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/sonda", "/%61pi/sonda", "/a%70i/sonda", "/api;x=1/sonda", "/;x/api/sonda", "//api/sonda", "/api//sonda",
            "/./api/sonda", "/x/../api/sonda", "/%2e/api/sonda", "/api%2Fsonda", "/%2561pi/sonda", "/api/public/..;/sonda",
            "/api/public/%2e%2e/sonda", "/%61%70%69/%73onda", "/api/changelog/..%2fsonda"})
    void nenhumaGrafiaAlcancaSemLogin(String path) throws IOException {
        String r = get(path, null);
        assertFalse(r.contains("ALCANCOU"), () -> path + " passou sem login: " + r);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/admin/sonda", "/api/%61dmin/sonda", "/api/admi%6E/sonda", "/api;a/admin/sonda", "/api/;a/admin/sonda",
            "/api//admin/sonda", "/api/x/../admin/sonda", "/api/admin;a/sonda", "/%61pi/admin/sonda"})
    void nenhumaGrafiaDaAdministracaoParaPapelComum(String path) throws IOException {
        String r = get(path, token("MEMBER"));
        assertFalse(r.contains("ALCANCOU"), () -> path + " passou com papel comum: " + r);
    }

    @Test
    @DisplayName("uso normal continua: admin entra e valores codificados chegam inteiros")
    void usoNormal() throws IOException {
        assertTrue(get("/api/admin/sonda", token("ADMIN")).contains("ALCANCOU"));
        assertTrue(get("/api/sonda?q=%61;b//c", token("MEMBER")).contains("ALCANCOU"));
        assertTrue(get("/api/item/a%40b.com%3A1%20x%C3%A7", token("MEMBER")).contains("item=a@b.com:1 xç"));
        assertTrue(get("/%61pi/sonda", null).startsWith("HTTP/1.1 400"));
    }
}
