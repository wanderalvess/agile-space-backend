package com.agilespace.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("RetrospectivaDoAnoAvisoService - convite para o resumo do ano")
class RetrospectivaDoAnoAvisoServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NotificationService sino = mock(NotificationService.class);
    private final UserChatService chat = mock(UserChatService.class);
    private final RetrospectivaDoAnoAvisoService service = new RetrospectivaDoAnoAvisoService(jdbc, sino, chat);

    @BeforeEach
    void setup() {
        when(chat.send(any(), any())).thenReturn(Optional.empty());
        when(jdbc.queryForList(eq(RetrospectivaDoAnoAvisoService.SQL_QUEM), eq(String.class), any(Object[].class))).thenReturn(List.of("u1", "u2", "u3"));
    }

    @Test
    @DisplayName("período: 15/12 a 5/1; em janeiro ainda é o ano que acabou")
    void periodo() {
        assertNull(RetrospectivaDoAnoAvisoService.anoEmPauta(LocalDate.of(2026, 12, 14)));
        assertEquals(2026, RetrospectivaDoAnoAvisoService.anoEmPauta(LocalDate.of(2026, 12, 15)));
        assertEquals(2026, RetrospectivaDoAnoAvisoService.anoEmPauta(LocalDate.of(2027, 1, 5)));
        assertNull(RetrospectivaDoAnoAvisoService.anoEmPauta(LocalDate.of(2027, 1, 6)));
    }

    @Test
    @DisplayName("fora do período não consulta nem avisa")
    void foraDoPeriodo() {
        assertEquals(0, service.avisar(LocalDate.of(2026, 6, 1)));
        verifyNoInteractions(jdbc, sino, chat);
    }

    @Test
    @DisplayName("o Chat só vai para quem o sino acabou de avisar")
    void chatSegueOSino() {
        when(sino.notifyUsers(anyCollection(), any(), any())).thenReturn(Set.of("u2"));
        assertEquals(1, service.avisar(LocalDate.of(2027, 1, 4)));
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(sino).notifyUsers(eq(List.of("u1", "u2", "u3")), draft.capture(), any());
        assertEquals("RETROSPECTIVA_ANO:2026", draft.getValue().dedupeKey());
        assertEquals("/?retrospectiva=2026", draft.getValue().link());
        assertEquals("RETROSPECTIVA_ANO", NotificationCatalog.porDedupeKey(draft.getValue().dedupeKey()).orElseThrow().chave());
        verify(chat).send(eq("u2"), contains("2026"));
        verifyNoMoreInteractions(chat);
    }

    @Test
    @DisplayName("texto do Chat: com link quando há endereço do portal, e nunca com números da pessoa")
    void textoDoChat() {
        assertTrue(RetrospectivaDoAnoAvisoService.textoDoChat(2026, "https://portal.exemplo/ ").endsWith("<https://portal.exemplo/?retrospectiva=2026|Ver o meu 2026>"));
        assertFalse(RetrospectivaDoAnoAvisoService.textoDoChat(2026, "").contains("<"));
    }
}
