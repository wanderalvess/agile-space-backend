package com.agilespace.backend.controller;

import com.agilespace.backend.domain.ApiKey;
import com.agilespace.backend.repository.ApiKeyRepository;
import com.agilespace.backend.security.ApiKeyLifecycle;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ApiKeyAdminControllerTest {

    private final ApiKeyRepository repository = mock(ApiKeyRepository.class);
    private final ApiKeyAdminController controller = new ApiKeyAdminController(repository, mock(ApiKeyLifecycle.class));

    @Test
    void nomeLongoDemaisE400() {
        assertEquals(400, controller.createKey(Map.of("name", "x".repeat(101)), new MockHttpServletRequest()).getStatusCode().value());
        verify(repository, never()).save(any());
    }

    @Test
    void revogarDeNovoMantemAPrimeiraData() {
        UUID id = UUID.randomUUID();
        LocalDateTime antes = LocalDateTime.of(2026, 1, 2, 3, 4);
        ApiKey key = ApiKey.builder().name("k").build();
        key.setRevokedAt(antes);
        when(repository.findById(id)).thenReturn(Optional.of(key));

        assertEquals(200, controller.revokeKey(id).getStatusCode().value());

        assertEquals(antes, key.getRevokedAt());
        verify(repository, never()).save(any());
    }
}
