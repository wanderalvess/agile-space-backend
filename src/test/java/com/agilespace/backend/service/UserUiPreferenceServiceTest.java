package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserUiPreference;
import com.agilespace.backend.repository.UserUiPreferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserUiPreferenceServiceTest {

    private final UserUiPreferenceRepository repo = mock(UserUiPreferenceRepository.class);
    private final UserUiPreferenceService service = new UserUiPreferenceService(repo);
    private final ObjectMapper mapper = new ObjectMapper();
    private static final String KEY = UserUiPreferenceService.SQUAD_SUMMARY_PANELS;

    @Test
    void semEscolhaDevolveNulo() {
        when(repo.findById(new UserUiPreference.Key("u1", KEY))).thenReturn(Optional.empty());
        assertNull(service.get("u1", KEY));
    }

    @Test
    void gravaELeOValorDaPropriaPessoa() throws Exception {
        JsonNode value = mapper.readTree("[\"burndown\",\"velocity\"]");
        service.put("u1", KEY, value);
        ArgumentCaptor<UserUiPreference> saved = ArgumentCaptor.forClass(UserUiPreference.class);
        verify(repo).save(saved.capture());
        assertEquals("u1", saved.getValue().getUserId());
        assertEquals("[\"burndown\",\"velocity\"]", saved.getValue().getPrefValue());
        assertNotNull(saved.getValue().getUpdatedAt());

        when(repo.findById(new UserUiPreference.Key("u1", KEY))).thenReturn(Optional.of(saved.getValue()));
        assertEquals(value, service.get("u1", KEY));
    }

    @Test
    void recusaChaveDesconhecidaValorVazioEValorEnorme() throws Exception {
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.put("u1", "outra", mapper.readTree("1"))).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.put("u1", KEY, null)).getStatusCode());
        JsonNode big = mapper.readTree("\"" + "x".repeat(5000) + "\"");
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.put("u1", KEY, big)).getStatusCode());
        verify(repo, never()).save(any());
    }
}
