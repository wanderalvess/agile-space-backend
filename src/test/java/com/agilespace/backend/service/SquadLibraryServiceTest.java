package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadLibraryItem;
import com.agilespace.backend.repository.SquadLibraryItemRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("SquadLibraryService - biblioteca da squad")
class SquadLibraryServiceTest {

    final SquadLibraryItemRepository repo = mock(SquadLibraryItemRepository.class);
    final SquadLibraryService service = new SquadLibraryService(repo);

    static SquadLibraryService.Request req(String kind, String title, String url, String content) {
        return new SquadLibraryService.Request(kind, title, null, url, content, null);
    }

    @Test
    @DisplayName("atalho exige endereço http(s); snippet exige texto; tipo desconhecido recusa")
    void valida() {
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        SquadLibraryItem a = service.create("TESTE", req("atalho", " Ambiente ", "https://x.com", "ignorado"), "u1");
        assertEquals("Ambiente", a.getTitle());
        assertNull(a.getContent());
        assertThrows(ResponseStatusException.class, () -> service.create("TESTE", req("ATALHO", "A", "javascript:alert(1)", null), "u1"));
        assertThrows(ResponseStatusException.class, () -> service.create("TESTE", req("SNIPPET", "A", null, " "), "u1"));
        assertThrows(ResponseStatusException.class, () -> service.create("TESTE", req("OUTRO", "A", null, "x"), "u1"));
    }

    @Test
    @DisplayName("item de outra squad não é achado nem apagado")
    void outraSquad() {
        when(repo.findByIdAndSquadIdIgnoreCase("i1", "OUTRA")).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class, () -> service.delete("OUTRA", "i1"));
        verify(repo, never()).delete(any());
    }
}
