package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.UserChatService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("UserChatController - Meu Google Chat: cada pessoa só mexe no próprio webhook")
class UserChatControllerTest {

    @Mock UserChatService chatService;
    UserChatController controller;
    HttpServletRequest request;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        controller = new UserChatController(chatService);
        request = mock(HttpServletRequest.class);
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("ana");
    }

    private static int statusOf(Runnable r) {
        return assertThrows(ResponseStatusException.class, r::run).getStatusCode().value();
    }

    private static UserChatService.Status on() {
        return new UserChatService.Status(true, "1234", null, null);
    }

    @Test
    @DisplayName("Tudo usa o id de quem chama e nunca guarda cache")
    void usaQuemChama() {
        when(chatService.status("ana")).thenReturn(on());
        var resp = controller.status(request);
        assertTrue(resp.getBody().configured());
        assertEquals("no-store", resp.getHeaders().getCacheControl());

        when(chatService.save("ana", "u")).thenReturn(on());
        controller.save(new UserChatController.WebhookRequest("u"), request);
        controller.remove(request);
        verify(chatService).save("ana", "u");
        verify(chatService).remove("ana");
    }

    @Test
    @DisplayName("Sem sessão: 401; URL inválida: 400 com o motivo")
    void erros() {
        HttpServletRequest anon = mock(HttpServletRequest.class);
        assertEquals(401, statusOf(() -> controller.status(anon)));

        when(chatService.save(any(), any())).thenThrow(new IllegalArgumentException("Cole a URL do webhook."));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.save(new UserChatController.WebhookRequest("x"), request));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("Cole a URL do webhook.", ex.getReason());
        assertEquals(400, statusOf(() -> controller.save(new UserChatController.WebhookRequest("x"), request)));
    }

    @Test
    @DisplayName("Teste: sem webhook 404, Chat recusou 424 com o motivo, segundo clique seguido 429")
    void teste() {
        when(chatService.sendTest("ana")).thenReturn(Optional.empty());
        assertEquals(404, statusOf(() -> controller.test(request)));

        // o 404 acima ja gastou o intervalo: usa outra pessoa para os proximos casos
        HttpServletRequest bob = mock(HttpServletRequest.class);
        when(bob.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("bob");
        when(chatService.sendTest("bob")).thenReturn(Optional.of(new GoogleChatClient.Result(false, 404, "Espaço não encontrado.")));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> controller.test(bob));
        assertEquals(424, ex.getStatusCode().value());
        assertEquals("Espaço não encontrado.", ex.getReason());
        assertEquals(429, statusOf(() -> controller.test(bob)));
    }

    @Test
    @DisplayName("Teste que dá certo devolve o status")
    void testeOk() {
        HttpServletRequest cris = mock(HttpServletRequest.class);
        when(cris.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("cris");
        when(chatService.sendTest("cris")).thenReturn(Optional.of(new GoogleChatClient.Result(true, 200, null)));
        when(chatService.status("cris")).thenReturn(on());
        assertTrue(controller.test(cris).getBody().configured());
    }
}
