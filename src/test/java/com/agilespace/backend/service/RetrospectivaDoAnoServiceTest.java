package com.agilespace.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("RetrospectivaDoAnoService - números do ano da pessoa")
class RetrospectivaDoAnoServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final RetrospectivaDoAnoService service = new RetrospectivaDoAnoService(jdbc);

    @Test
    @DisplayName("consulta só a pessoa que chamou, com a virada do ano no horário de Brasília")
    void numeros() {
        String de = "2025-01-01T03:00:00Z", ate = "2026-01-01T03:00:00Z";
        LocalDateTime d = LocalDateTime.of(2025, 1, 1, 0, 0), a = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(jdbc.queryForMap(RetrospectivaDoAnoService.SQL_POKER, de, ate, "u1")).thenReturn(Map.of("salas", 3L, "tarefas", 40L, "consensos", 12L));
        when(jdbc.queryForObject(eq(RetrospectivaDoAnoService.SQL_RETROS), eq(Long.class), eq("u1"), eq(d), eq(a))).thenReturn(5L);
        when(jdbc.queryForMap(RetrospectivaDoAnoService.SQL_CARTOES, "u1", d, a)).thenReturn(Map.of("cartoes", 18L, "votos", 9L));
        when(jdbc.queryForObject(eq(RetrospectivaDoAnoService.SQL_IDEIAS), eq(Long.class), eq("u1"), eq(de), eq(ate))).thenReturn(2L);

        assertEquals(new RetrospectivaDoAnoService.Numeros(2025, 3, 40, 12, 5, 18, 9, 2), service.numeros("u1", 2025));
    }

    @Test
    @DisplayName("recusa ano futuro ou anterior ao Portal, sem consultar o banco")
    void anoInvalido() {
        assertThrows(ResponseStatusException.class, () -> service.numeros("u1", LocalDate.now().getYear() + 2));
        assertThrows(ResponseStatusException.class, () -> service.numeros("u1", 1999));
        verifyNoInteractions(jdbc);
    }
}
