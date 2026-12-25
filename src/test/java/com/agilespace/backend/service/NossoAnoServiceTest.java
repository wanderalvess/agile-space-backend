package com.agilespace.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("NossoAnoService - história da squad e Mural da Virada")
class NossoAnoServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NossoAnoService service = new NossoAnoService(jdbc, mock(NossoAnoNumerosService.class),
            mock(NotificationService.class), mock(SquadChatService.class));

    @Test
    @DisplayName("aberto de 1/12 a 15/1")
    void periodo() {
        assertFalse(NossoAnoService.aberto(2026, LocalDate.of(2026, 11, 30)));
        assertTrue(NossoAnoService.aberto(2026, LocalDate.of(2026, 12, 1)));
        assertTrue(NossoAnoService.aberto(2026, LocalDate.of(2027, 1, 15)));
        assertFalse(NossoAnoService.aberto(2026, LocalDate.of(2027, 1, 16)));
    }

    @Test
    @DisplayName("ano encerrado não aceita mudança e ano inválido não consulta o banco")
    void encerrado() {
        // 2025 fecha em 15/1/2026, sempre no passado para este teste.
        for (org.junit.jupiter.api.function.Executable x : List.<org.junit.jupiter.api.function.Executable>of(
                () -> service.montar("A", 2025, new NossoAnoService.Montagem(List.of(), null, null, List.of())),
                () -> service.compartilhar("A", 2025, "u"), () -> service.tirarDoMural("A", 2025),
                () -> service.mandarNoChat("A", 2025), () -> service.minhaFrase("A", 2025, "u", "MOMENTO", "x"),
                () -> service.reagir("A", 2025, "u", "AMEI", true), () -> service.deixarRecado("A", 2025, "u", "x"))) {
            assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class, x).getStatusCode());
        }
        assertThrows(ResponseStatusException.class, () -> service.mural(1999, "u"));
        assertThrows(ResponseStatusException.class, () -> service.mural(LocalDate.now().getYear() + 2, "u"));
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("cartão escondido não sai nem na resposta da API")
    void ocultos() {
        var cheio = new NossoAnoNumerosService.Numeros(9, List.of("AF"), 214, "2026-03-02", 96, 61, 18,
                new NossoAnoNumerosService.Cartao("Avisar cedo", 7, 3), 47);
        assertEquals(cheio, NossoAnoService.semOsOcultos(cheio, List.of("abertura")));
        var limpo = NossoAnoService.semOsOcultos(cheio, List.of("entregamos", "decidimos", "aprendemos"));
        assertEquals(new NossoAnoNumerosService.Numeros(9, List.of("AF"), 0, null, 0, 0, 0, null, 47), limpo);
    }

    @Test
    @DisplayName("chave sem alias, primeiro nome e siglas")
    void textos() {
        assertEquals("DDWMISSI", NossoAnoService.canonica(" missi "));
        assertEquals("FISCAL", NossoAnoService.canonica("Fiscal"));
        assertEquals("Ana", NossoAnoService.primeiroNome("Ana Facilita"));
        assertEquals("Alguém do time", NossoAnoService.primeiroNome(null));
        assertEquals("AF", NossoAnoNumerosService.sigla("Ana de Fátima"));
        assertEquals("A", NossoAnoNumerosService.sigla("ana"));
        assertEquals("?", NossoAnoNumerosService.sigla(" "));
    }

    @Test
    @DisplayName("mensagem do Google Chat: nome da squad não vira link e, sem endereço, sai sem link")
    void chat() {
        assertEquals("Nosso 2026: a história da squad http://xruim está no Mural da Virada.",
                NossoAnoService.textoDoChat("<http://x|ruim>", "A", 2026, " "));
        assertTrue(NossoAnoService.textoDoChat("A", "A B&C", 2026, "https://p/").endsWith("<https://p/nosso-ano?ano=2026&squad=A+B%26C|Ver a história>"));
    }

    @Test
    @DisplayName("o tipo de aviso está no catálogo e no aparelho")
    void catalogo() {
        assertEquals("NOSSO_ANO", NotificationCatalog.porDedupeKey("NOSSO_ANO:2026:A").orElseThrow().chave());
        assertTrue(NotificationCatalog.aparelho("NOSSO_ANO").isPresent());
    }

    @Test
    @DisplayName("montagem: cartão desconhecido e frases demais são recusados antes de gravar")
    void montagemInvalida() {
        int ano = anoAberto();
        if (ano == 0) return; // fora de dezembro e janeiro o período já recusa (coberto acima)
        assertThrows(ResponseStatusException.class, () -> service.montar("A", ano, new NossoAnoService.Montagem(List.of("horas"), null, null, null)));
        List<String> muitas = IntStream.range(0, 7).mapToObj(String::valueOf).toList();
        assertThrows(ResponseStatusException.class, () -> service.montar("A", ano, new NossoAnoService.Montagem(null, null, null, muitas)));
        assertThrows(ResponseStatusException.class, () -> service.minhaFrase("A", ano, "u", "OUTRO", "x"));
        assertThrows(ResponseStatusException.class, () -> service.reagir("A", ano, "u", "ODIEI", true));
        verifyNoInteractions(jdbc);
    }

    private static int anoAberto() {
        LocalDate h = NossoAnoService.hoje();
        return NossoAnoService.aberto(h.getYear(), h) ? h.getYear() : NossoAnoService.aberto(h.getYear() - 1, h) ? h.getYear() - 1 : 0;
    }
}
