package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Admin › apagar conta inativa")
class AdminUserDeletionServiceTest {

    UserRepository users;
    JdbcTemplate jdbc;
    AdminUserDeletionService service;

    @BeforeEach
    void setup() {
        users = mock(UserRepository.class);
        jdbc = mock(JdbcTemplate.class);
        service = new AdminUserDeletionService(users, jdbc);
    }

    User conta(boolean ativa) {
        User u = new User();
        u.setId("u1");
        u.setEmail("pessoa@totvs.com.br");
        u.setActive(ativa);
        return u;
    }

    @Test
    @DisplayName("Conta inativa: apaga o que é dela, libera a linha do time e por último a conta")
    void apagaInativa() {
        when(users.findById("u1")).thenReturn(Optional.of(conta(false)));
        when(jdbc.update(startsWith("DELETE FROM project_member_roles"), eq("u1"))).thenReturn(2);
        when(jdbc.update(startsWith("DELETE FROM api_keys"), eq("u1"))).thenReturn(1);
        when(jdbc.update(startsWith("UPDATE squad_members"), eq("u1"))).thenReturn(1);
        when(jdbc.update(startsWith("DELETE FROM users"), eq("u1"))).thenReturn(1);

        AdminUserDeletionService.Resultado r = service.apagar("u1", "admin");

        assertEquals(2, r.removidos().get("project_member_roles"));
        assertEquals(1, r.removidos().get("api_keys"));
        assertEquals(1, r.removidos().get("squad_members (reivindicação desfeita)"));
        assertFalse(r.removidos().containsKey("user_snippets"), "só lista o que tinha linha");
        var ordem = inOrder(jdbc);
        ordem.verify(jdbc).update(startsWith("DELETE FROM link_requests WHERE requester_user_id"), eq("u1"));
        ordem.verify(jdbc).update(eq("DELETE FROM users WHERE id = ? AND is_active = false"), eq("u1"));
        // histórico coletivo fica
        verify(jdbc, never()).update(contains("retro_card_votes"), any(Object[].class));
        verify(jdbc, never()).update(contains("user_worklogs"), anyString());
        verify(jdbc, never()).update(contains("poker_participants"), anyString());
    }

    @Test
    @DisplayName("Conta ativa: 409 e nada é apagado")
    void ativaNao() {
        when(users.findById("u1")).thenReturn(Optional.of(conta(true)));
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.apagar("u1", "admin"));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        assertTrue(e.getReason().contains("Desative"));
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("A própria conta e conta inexistente são recusadas")
    void recusas() {
        when(users.findById("u1")).thenReturn(Optional.of(conta(false)));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.apagar("u1", "u1")).getStatusCode());
        when(users.findById("x")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> service.apagar("x", "admin")).getStatusCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("Reativada no meio do caminho: lança para a transação desfazer tudo")
    void reativadaNoMeio() {
        when(users.findById("u1")).thenReturn(Optional.of(conta(false)));
        when(jdbc.update(startsWith("DELETE FROM users"), eq("u1"))).thenReturn(0);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class, () -> service.apagar("u1", "admin")).getStatusCode());
    }

    @Test
    @DisplayName("Todas as tabelas da lista existem nas migrações (com a coluna certa)")
    void tabelasExistem() throws Exception {
        StringBuilder sql = new StringBuilder();
        try (var files = java.nio.file.Files.list(java.nio.file.Path.of("src/main/resources/db/migration"))) {
            for (var p : files.toList()) sql.append(java.nio.file.Files.readString(p).toLowerCase()).append('\n');
        }
        String tudo = sql.toString();
        for (String[] t : AdminUserDeletionService.PESSOAIS) {
            assertTrue(tudo.matches("(?s).*create table (if not exists )?(public\\.)?" + t[0] + " \\(.*"), "tabela " + t[0]);
            assertTrue(tudo.contains(t[1]), "coluna " + t[1]);
        }
    }
}
