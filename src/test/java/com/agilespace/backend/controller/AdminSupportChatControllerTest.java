package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.SupportChatService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminSupportChatControllerTest {

    final SupportChatService chat = mock(SupportChatService.class);
    final AdminSupportChatController controller = new AdminSupportChatController(chat);

    private static HttpServletRequest as(String role) {
        HttpServletRequest r = mock(HttpServletRequest.class);
        when(r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn(role);
        when(r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("admin1");
        return r;
    }

    private static int statusOf(Runnable r) {
        return assertThrows(ResponseStatusException.class, r::run).getStatusCode().value();
    }

    @Test
    void soAdministradorLeOuMuda() {
        HttpServletRequest member = as("MEMBER");
        assertEquals(403, statusOf(() -> controller.status(member)));
        assertEquals(403, statusOf(() -> controller.save(new AdminSupportChatController.WebhookRequest("u"), member)));
        assertEquals(403, statusOf(() -> controller.remove(member)));
        assertEquals(403, statusOf(() -> controller.test(member)));
        verifyNoInteractions(chat);
    }

    @Test
    void salvaComQuemConfigurouEUrlRuimViraErro400() {
        var on = new SupportChatService.Status(true, "1234", null, null);
        when(chat.save("u", "admin1")).thenReturn(on);
        var resp = controller.save(new AdminSupportChatController.WebhookRequest("u"), as("ADMIN"));
        assertEquals(on, resp.getBody());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
        when(chat.save("x", "admin1")).thenThrow(new IllegalArgumentException("não serve"));
        assertEquals(400, statusOf(() -> controller.save(new AdminSupportChatController.WebhookRequest("x"), as("ADMIN"))));
    }

    @Test
    void testeTemIntervaloEMostraOMotivoDaFalha() {
        when(chat.sendTest()).thenReturn(Optional.of(new GoogleChatClient.Result(false, 404, "sem espaço")));
        assertEquals(424, statusOf(() -> controller.test(as("ADMIN"))));
        assertEquals(429, statusOf(() -> controller.test(as("ADMIN"))));
    }
}
