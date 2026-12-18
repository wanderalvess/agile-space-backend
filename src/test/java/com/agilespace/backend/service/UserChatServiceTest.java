package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserChatWebhook;
import com.agilespace.backend.repository.UserChatWebhookRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("UserChatService - Meu Google Chat (webhook por pessoa)")
class UserChatServiceTest {

    static final String URL = "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=KEYKEY123&token=SECRETTOKEN";

    @Mock UserChatWebhookRepository repository;
    @Mock GoogleChatClient client;
    UserChatService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new UserChatService(repository, client);
        when(client.validate(any())).thenReturn("AAAAxyz1234");
    }

    private static UserChatWebhook existing() {
        return UserChatWebhook.builder().userId("ana").webhookUrl(URL).spaceHint("1234").build();
    }

    @Test
    @DisplayName("Sem webhook: status 'não configurado' e nenhum envio")
    void semWebhook() {
        when(repository.findById("ana")).thenReturn(Optional.empty());
        assertFalse(service.status("ana").configured());
        assertTrue(service.send("ana", "x").isEmpty());
        assertTrue(service.sendTest("ana").isEmpty());
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Salvar valida a URL, grava na linha da própria pessoa e o status só mostra o final do espaço")
    void salvar() {
        when(repository.findById("ana")).thenReturn(Optional.empty());
        UserChatService.Status s = service.save("ana", "  " + URL + " ");

        ArgumentCaptor<UserChatWebhook> cap = ArgumentCaptor.forClass(UserChatWebhook.class);
        verify(repository).save(cap.capture());
        assertEquals("ana", cap.getValue().getUserId());
        assertEquals(URL, cap.getValue().getWebhookUrl());
        assertTrue(s.configured());
        assertEquals("1234", s.spaceHint());
        assertFalse(s.toString().contains("SECRETTOKEN"), "o status nunca leva key/token");
    }

    @Test
    @DisplayName("URL inválida: o erro da validação sobe e nada é gravado")
    void urlInvalida() {
        when(client.validate(any())).thenThrow(new IllegalArgumentException("Cole a URL do webhook do Google Chat."));
        assertThrows(IllegalArgumentException.class, () -> service.save("ana", "lixo"));
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Trocar o webhook limpa o último erro; remover apaga a linha só se ela existe")
    void trocarERemover() {
        UserChatWebhook old = existing();
        old.setLastError("falhou");
        when(repository.findById("ana")).thenReturn(Optional.of(old));
        service.save("ana", URL);
        assertNull(old.getLastError());

        when(repository.existsById("ana")).thenReturn(true);
        service.remove("ana");
        verify(repository).deleteById("ana");

        when(repository.existsById("bob")).thenReturn(false);
        service.remove("bob");
        verify(repository, never()).deleteById("bob");
    }

    @Test
    @DisplayName("Envio ok limpa o erro; envio com falha guarda o motivo (sem a URL) e devolve o resultado")
    void envio() {
        UserChatWebhook w = existing();
        w.setLastError("antigo");
        when(repository.findById("ana")).thenReturn(Optional.of(w));
        when(client.send(URL, "oi")).thenReturn(new GoogleChatClient.Result(true, 200, null));
        assertTrue(service.send("ana", "oi").orElseThrow().ok());
        assertNull(w.getLastError());

        when(client.send(URL, "oi")).thenReturn(new GoogleChatClient.Result(false, 404, "Espaço não encontrado."));
        assertFalse(service.send("ana", "oi").orElseThrow().ok());
        assertEquals("Espaço não encontrado.", w.getLastError());
        assertNotNull(w.getLastErrorAt());
        assertFalse(w.getLastError().contains("SECRETTOKEN"));
    }

    @Test
    @DisplayName("Falha inesperada no envio nunca lança")
    void nuncaLanca() {
        when(repository.findById("ana")).thenReturn(Optional.of(existing()));
        when(client.send(any(), any())).thenThrow(new RuntimeException("boom"));
        assertTrue(service.send("ana", "oi").isEmpty());
    }

    @Test
    @DisplayName("Texto do teste cita os lembretes pessoais e as discrepâncias da sprint")
    void testText() {
        assertTrue(UserChatService.TEST_TEXT.contains("lembretes pessoais"));
        assertTrue(UserChatService.TEST_TEXT.contains("discrepâncias da sprint"));
    }
}
