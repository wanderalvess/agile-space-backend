package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserStickyNote;
import com.agilespace.backend.repository.UserStickyNoteRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("NotaLembreteService - lembrete da nota no sino")
class NotaLembreteServiceTest {

    final UserStickyNoteRepository repo = mock(UserStickyNoteRepository.class);
    final NotificationService sino = mock(NotificationService.class);
    final NotaLembreteService service = new NotaLembreteService(repo, sino);
    final LocalDateTime hora = LocalDateTime.of(2026, 12, 24, 9, 0);

    @Test
    @DisplayName("avisa só o dono, com a primeira linha, e só quando conseguiu marcar como enviado")
    void rodar() {
        UserStickyNote a = UserStickyNote.builder().id("a").userId("u1").content("Primeira\nSegunda").reminderAt(hora).build();
        UserStickyNote b = UserStickyNote.builder().id("b").userId("u2").content("x").reminderAt(hora).build();
        when(repo.findLembretesVencidos(any(), any())).thenReturn(List.of(a, b));
        when(repo.marcarLembreteEnviado(eq("a"), eq(hora), any())).thenReturn(1);
        assertEquals(1, service.rodar(hora));
        verify(sino).notifyUsers(eq(List.of("u1")), argThat(d -> "Primeira".equals(d.text())), any());
        verifyNoMoreInteractions(sino);
    }
}
