package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Prompt;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.ApiKeyAccess;
import com.agilespace.backend.service.PromptService;
import com.agilespace.backend.service.SquadAccessService;
import jakarta.validation.Validation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("PromptHubApiV1Controller - gravação por chave de API")
class PromptHubApiV1ControllerTest {

    private final PromptService service = mock(PromptService.class);
    private PromptHubApiV1Controller controller;

    @BeforeEach
    void setUp() {
        controller = new PromptHubApiV1Controller(service, mock(UserRepository.class), mock(SquadAccessService.class),
                Validation.buildDefaultValidatorFactory().getValidator());
        when(service.saveOrUpdateSkill(any(Prompt.class))).thenAnswer(i -> i.getArgument(0));
    }

    private void post(Map<String, Object> body) {
        try (MockedStatic<ApiKeyAccess> access = mockStatic(ApiKeyAccess.class)) {
            access.when(() -> ApiKeyAccess.ownerUserIdOrFallback(any(), any())).thenReturn("u1");
            controller.createOrUpdateItem(body, new MockHttpServletRequest());
        }
    }

    @Test
    @DisplayName("Sem visibilidade no corpo nada é decidido aqui: o serviço mantém a do item existente")
    void omittedVisibilityStaysNull() {
        post(Map.of("title", "skill", "content", "x"));
        ArgumentCaptor<Prompt> sent = ArgumentCaptor.forClass(Prompt.class);
        verify(service).saveOrUpdateSkill(sent.capture());
        assertNull(sent.getValue().getVisibility());
    }

    @Test
    @DisplayName("Tipo errado ou texto grande demais é 400, não 500")
    void invalidBodyIs400() {
        for (Map<String, Object> body : List.<Map<String, Object>>of(
                Map.of("title", 5), Map.of("title", "t", "content", List.of("x")), Map.of("title", "t".repeat(256)),
                Map.of("title", "t", "content", "c".repeat(200_001)))) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> post(body));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        }
        verify(service, never()).saveOrUpdateSkill(any(Prompt.class));
    }
}
