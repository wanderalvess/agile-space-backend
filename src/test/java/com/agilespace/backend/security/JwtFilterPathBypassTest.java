package com.agilespace.backend.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * O filtro lê o caminho cru e o Spring roteia pelo caminho decodificado e sem ";parâmetros": escrever a mesma rota de
 * outro jeito não pode pular a exigência de login nem a de administrador.
 */
class JwtFilterPathBypassTest {

    @RestController
    static class Rotas {
        @GetMapping("/api/admin/segredo")
        String admin() { return "so-admin"; }

        @GetMapping("/api/notes/{nome}")
        String nota(@PathVariable String nome) { return nome; }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        JwtTokenUtil jwt = mock(JwtTokenUtil.class);
        when(jwt.validateAndExtractClaims(any())).thenReturn(
                new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"sub\":\"u1\",\"role\":\"MEMBER\"}"));
        mvc = MockMvcBuilders.standaloneSetup(new Rotas()).addFilters(new JwtAuthenticationFilter(jwt)).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/%61dmin/segredo", "/%61pi/admin/segredo", "/api;x=1/admin/segredo", "/api/admin;x/segredo",
            "/api/;x/admin/segredo", "//api/admin/segredo", "/api//admin/segredo", "/api/%41dmin/segredo",
            "/api/public/../admin/segredo", "/api/admin/segredo"})
    void membroNaoChegaNaRotaDeAdministrador(String uri) throws Exception {
        var semLogin = mvc.perform(get(URI.create("http://localhost" + uri))).andReturn().getResponse();
        assertNotEquals(200, semLogin.getStatus(), "sem login: " + uri);
        var membro = mvc.perform(get(URI.create("http://localhost" + uri)).header("Authorization", "Bearer t")).andReturn().getResponse();
        assertNotEquals(200, membro.getStatus(), "membro: " + uri);
    }

    /** O que o encodeURIComponent do navegador produz continua passando. */
    @ParameterizedTest
    @ValueSource(strings = {"ana%40x.com", "Time%20Azul", "a%2Bb", "a%3Bb", "caf%C3%A9", "a-b_c~d"})
    void valorCodificadoNormalContinuaPassando(String valor) throws Exception {
        assertEquals(200, mvc.perform(get(URI.create("http://localhost/api/notes/" + valor)).header("Authorization", "Bearer t"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void semTokenContinua401() throws Exception {
        assertEquals(401, mvc.perform(get(URI.create("http://localhost/api/notes/a"))).andReturn().getResponse().getStatus());
    }
}
