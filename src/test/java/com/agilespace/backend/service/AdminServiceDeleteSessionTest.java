package com.agilespace.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Admin › Sessões: excluir uma sala")
class AdminServiceDeleteSessionTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminService service = new AdminService();

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(service, "jdbcTemplate", jdbc);
    }

    @Test
    @DisplayName("Retro: as colunas (chave estrangeira sem cascata) saem antes do board, e nada fica órfão")
    void retro() {
        when(jdbc.update(eq("DELETE FROM retro_boards WHERE id = ?"), eq("r1"))).thenReturn(1);

        service.deleteSession("r1", "RETRO");

        var ordem = inOrder(jdbc);
        ordem.verify(jdbc).update(startsWith("DELETE FROM retro_card_votes"), eq("r1"));
        ordem.verify(jdbc).update(startsWith("DELETE FROM retro_card_original_texts"), eq("r1"));
        ordem.verify(jdbc).update(eq("DELETE FROM retro_cards WHERE board_id = ?"), eq("r1"));
        ordem.verify(jdbc).update(eq("DELETE FROM retro_board_columns WHERE board_id = ?"), eq("r1"));
        ordem.verify(jdbc).update(eq("DELETE FROM retro_boards WHERE id = ?"), eq("r1"));
    }

    @Test
    @DisplayName("Todo tipo listado no histórico tem exclusão, e a última linha é a da própria sessão")
    void todosOsTipos() {
        assertEquals(AdminService.SESSION_QUERIES.keySet(), AdminService.SESSION_DELETES.keySet());
        AdminService.SESSION_DELETES.values().forEach(l -> assertTrue(l.get(l.size() - 1).endsWith(" WHERE id = ?")));
    }

    @Test
    @DisplayName("Sem tipo ou tipo desconhecido é 400; sessão que já saiu é 404 (antes respondia como se tivesse apagado)")
    void recusas() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.deleteSession("x", null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.deleteSession("x", "users")).getStatusCode());
        verifyNoInteractions(jdbc);
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> service.deleteSession("x", "poker")).getStatusCode());
    }
}
