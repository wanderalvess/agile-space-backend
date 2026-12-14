package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.MembershipService;
import com.agilespace.backend.service.SquadChatService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoChatController - Google Chat das squads, só para liderança")
class AcompanhamentoChatControllerTest {

    @Mock UserRepository userRepository;
    @Mock MembershipService membershipService;
    @Mock SquadChatService chatService;
    @Mock SquadRepository squadRepository;
    AcompanhamentoChatController controller;
    HttpServletRequest request;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        controller = new AcompanhamentoChatController(userRepository, membershipService, chatService, squadRepository);
        request = mock(HttpServletRequest.class);
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("ana");
        User ana = new User();
        ana.setId("ana");
        when(userRepository.findById("ana")).thenReturn(Optional.of(ana));
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ1", true), membership("SQ2", false)));
    }

    private static MembershipDto membership(String squad, boolean leadership) {
        return new MembershipDto(squad, squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    private static SquadChatService.Status status(String squad) {
        return new SquadChatService.Status(squad, true, "1234", null, null, null);
    }

    private static int statusOf(Runnable r) {
        return assertThrows(ResponseStatusException.class, r::run).getStatusCode().value();
    }

    @Test
    @DisplayName("Lista só as squads que a pessoa lidera e nunca guarda cache")
    void listOnlyLed() {
        when(chatService.status("SQ1")).thenReturn(status("SQ1"));

        var resp = controller.list(request);

        assertEquals(1, resp.getBody().size());
        assertEquals("SQ1", resp.getBody().get(0).squadId());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
        verify(chatService, never()).status("SQ2");
    }

    @Test
    @DisplayName("Quem não lidera a squad não configura, remove nem testa o webhook (403)")
    void notLeaderForbidden() {
        assertEquals(403, statusOf(() -> controller.save("SQ2", new AcompanhamentoChatController.WebhookRequest("u"), request)));
        assertEquals(403, statusOf(() -> controller.remove("SQ2", request)));
        assertEquals(403, statusOf(() -> controller.test("SQ2", request)));
        assertEquals(403, statusOf(() -> controller.save("OUTRA", new AcompanhamentoChatController.WebhookRequest("u"), request)));
        verify(chatService, never()).save(any(), any(), any());
        verify(chatService, never()).remove(any());
    }

    @Test
    @DisplayName("Sem sessão válida: 401")
    void noSession() {
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn(null);
        assertEquals(401, statusOf(() -> controller.list(request)));
    }

    @Test
    @DisplayName("Líder salva o webhook e a resposta não traz a URL")
    void leaderSaves() {
        when(chatService.save("SQ1", "https://x", "ana")).thenReturn(status("SQ1"));

        var resp = controller.save("SQ1", new AcompanhamentoChatController.WebhookRequest("https://x"), request);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals("1234", resp.getBody().spaceHint());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
    }

    @Test
    @DisplayName("URL inválida volta 400 com a explicação")
    void invalidUrlIs400() {
        when(chatService.save(any(), any(), any())).thenThrow(new IllegalArgumentException("Use a URL copiada do webhook."));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> controller.save("SQ1", new AcompanhamentoChatController.WebhookRequest("x"), request));

        assertEquals(400, e.getStatusCode().value());
        assertEquals("Use a URL copiada do webhook.", e.getReason());
    }

    @Test
    @DisplayName("Líder remove o webhook")
    void leaderRemoves() {
        var resp = controller.remove("SQ1", request);
        assertEquals(HttpStatus.NO_CONTENT, resp.getStatusCode());
        verify(chatService).remove("SQ1");
    }

    @Test
    @DisplayName("Teste ok devolve o status e um segundo teste logo em seguida esfria (429)")
    void testResults() {
        Squad squad = Squad.builder().id("SQ1").name("Missão").build();
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(squad));
        when(chatService.sendTest("SQ1", "Missão")).thenReturn(Optional.of(new GoogleChatClient.Result(true, 200, null)));
        when(chatService.status("SQ1")).thenReturn(status("SQ1"));

        assertEquals(HttpStatus.OK, controller.test("SQ1", request).getStatusCode());

        // segundo teste logo em seguida: esfria
        assertEquals(429, statusOf(() -> controller.test("SQ1", request)));
    }

    @Test
    @DisplayName("Teste com o Chat recusando devolve 424 e a explicação")
    void testChatRefuses() {
        when(squadRepository.findById("SQ1")).thenReturn(Optional.empty());
        when(chatService.sendTest(eq("SQ1"), any())).thenReturn(Optional.of(new GoogleChatClient.Result(false, 404, "O Google Chat não encontrou o espaço (código 404).")));

        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> controller.test("SQ1", request));

        assertEquals(424, e.getStatusCode().value());
        assertTrue(e.getReason().contains("404"));
    }

    @Test
    @DisplayName("Teste numa squad sem webhook devolve 404")
    void testWithoutWebhook() {
        when(squadRepository.findById("SQ1")).thenReturn(Optional.empty());
        when(chatService.sendTest(eq("SQ1"), any())).thenReturn(Optional.empty());

        assertEquals(404, statusOf(() -> controller.test("SQ1", request)));
    }
}
