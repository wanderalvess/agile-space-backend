package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadChatWebhook;
import com.agilespace.backend.repository.SquadChatWebhookRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("SquadChatService - webhook do Google Chat por squad")
class SquadChatServiceTest {

    static final String URL = "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=KEYKEY123&token=SECRETTOKEN";

    @Mock SquadChatWebhookRepository repository;
    @Mock GoogleChatClient client;
    SquadChatService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new SquadChatService(repository, client);
        when(client.validate(any())).thenReturn("AAAAxyz1234");
    }

    private SquadChatWebhook existing() {
        return SquadChatWebhook.builder().squadId("SQ1").webhookUrl(URL).spaceHint("1234").build();
    }

    @Test
    @DisplayName("Sem webhook: status 'não configurado' e nenhum envio")
    void noWebhook() {
        when(repository.findById("SQ1")).thenReturn(Optional.empty());

        assertFalse(service.status("SQ1").configured());
        assertFalse(service.postDigest("SQ1", LocalDate.of(2026, 12, 9), "x"));
        assertFalse(service.postRisk("SQ1", "k", "x"));
        assertTrue(service.sendTest("SQ1", "Squad").isEmpty());
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("Salvar valida a URL, guarda só o final do espaço no status e recomeça o controle de envio")
    void saveResetsControl() {
        SquadChatWebhook old = existing();
        old.setLastDigestDay(LocalDate.of(2026, 12, 8));
        old.setLastRiskKey("antigo");
        old.setLastError("falhou");
        when(repository.findById("SQ1")).thenReturn(Optional.of(old));

        SquadChatService.Status s = service.save("SQ1", "  " + URL + " ", "ana");

        assertTrue(s.configured());
        assertEquals("1234", s.spaceHint());
        assertNull(s.lastDigestDay());
        assertNull(s.lastError());
        ArgumentCaptor<SquadChatWebhook> saved = ArgumentCaptor.forClass(SquadChatWebhook.class);
        verify(repository).save(saved.capture());
        assertEquals(URL, saved.getValue().getWebhookUrl());
        assertEquals("ana", saved.getValue().getConfiguredBy());
        assertNull(saved.getValue().getLastRiskKey());
        assertFalse(s.toString().contains("SECRETTOKEN"), "o status não pode carregar a URL");
    }

    @Test
    @DisplayName("URL inválida não grava nada")
    void invalidUrlNotSaved() {
        when(client.validate(any())).thenThrow(new IllegalArgumentException("URL ruim"));

        assertThrows(IllegalArgumentException.class, () -> service.save("SQ1", "x", "ana"));
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("O aviso de horas de um dia vai uma vez só, mesmo se rodar de novo (reinício do backend)")
    void digestOncePerDay() {
        SquadChatWebhook w = existing();
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(eq(URL), any())).thenReturn(new GoogleChatClient.Result(true, 200, null));
        LocalDate day = LocalDate.of(2026, 12, 9);

        assertTrue(service.postDigest("SQ1", day, "texto"));
        assertEquals(day, w.getLastDigestDay());
        assertFalse(service.postDigest("SQ1", day, "texto"));
        assertTrue(service.postDigest("SQ1", day.plusDays(1), "texto"));
        verify(client, times(2)).send(eq(URL), any());
    }

    @Test
    @DisplayName("Falha do Chat guarda o erro (sem URL), não marca o dia como enviado e não lança")
    void digestFailureRecorded() {
        SquadChatWebhook w = existing();
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(any(), any())).thenReturn(new GoogleChatClient.Result(false, 404, "O Google Chat não encontrou o espaço (código 404)."));

        assertFalse(service.postDigest("SQ1", LocalDate.of(2026, 12, 9), "texto"));

        assertNull(w.getLastDigestDay());
        assertTrue(w.getLastError().contains("404"));
        assertNotNull(w.getLastErrorAt());
        assertFalse(w.getLastError().contains("SECRETTOKEN"));
    }

    @Test
    @DisplayName("Erro inesperado no envio não escapa do serviço")
    void unexpectedErrorSwallowed() {
        when(repository.findById("SQ1")).thenReturn(Optional.of(existing()));
        when(client.send(any(), any())).thenThrow(new IllegalStateException("boom"));

        assertFalse(service.postDigest("SQ1", LocalDate.of(2026, 12, 9), "texto"));
        assertFalse(service.postRisk("SQ1", "k", "texto"));
    }

    @Test
    @DisplayName("O aviso de entregas com dono único vai uma vez por conjunto de entregas")
    void riskOncePerKey() {
        SquadChatWebhook w = existing();
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(any(), any())).thenReturn(new GoogleChatClient.Result(true, 200, null));

        assertTrue(service.postRisk("SQ1", "SPRINT_RISK:SQ1:77:abc", "t"));
        assertFalse(service.postRisk("SQ1", "SPRINT_RISK:SQ1:77:abc", "t"));
        assertTrue(service.postRisk("SQ1", "SPRINT_RISK:SQ1:77:def", "t"));
        verify(client, times(2)).send(any(), any());
    }

    @Test
    @DisplayName("Teste devolve o resultado e guarda o erro quando o Chat recusa")
    void testSend() {
        SquadChatWebhook w = existing();
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(eq(URL), any())).thenReturn(new GoogleChatClient.Result(false, 403, "recusou"));

        var r = service.sendTest("SQ1", "Missão");

        assertTrue(r.isPresent());
        assertFalse(r.get().ok());
        assertEquals("recusou", w.getLastError());
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(client).send(eq(URL), text.capture());
        assertTrue(text.getValue().contains("Missão"));
    }

    @Test
    @DisplayName("Remover apaga a linha só se existir")
    void remove() {
        when(repository.existsById("SQ1")).thenReturn(true);
        when(repository.existsById("SQ2")).thenReturn(false);

        service.remove("SQ1");
        service.remove("SQ2");

        verify(repository).deleteById("SQ1");
        verify(repository, never()).deleteById("SQ2");
    }

    @Test
    @DisplayName("Envio imediato: manda mesmo depois do aviso do dia, sem gastar o controle de uma vez por dia")
    void postNowBypassesDailyControl() {
        SquadChatWebhook w = existing();
        w.setLastDigestDay(LocalDate.of(2026, 12, 9));
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(eq(URL), any())).thenReturn(GoogleChatClient.Result.success(200));

        assertEquals(SquadChatService.Delivery.SENT, service.postNow("SQ1", "texto"));

        verify(client).send(URL, "texto");
        assertEquals(LocalDate.of(2026, 12, 9), w.getLastDigestDay()); // inalterado
    }

    @Test
    @DisplayName("Envio imediato: sem webhook não envia; com falha, guarda o motivo sem a URL e diz FAILED")
    void postNowWithoutWebhookOrWithFailure() {
        when(repository.findById("SQ1")).thenReturn(Optional.empty());
        assertEquals(SquadChatService.Delivery.NOT_CONFIGURED, service.postNow("SQ1", "texto"));
        verifyNoInteractions(client);

        SquadChatWebhook w = existing();
        when(repository.findById("SQ1")).thenReturn(Optional.of(w));
        when(client.send(any(), any())).thenReturn(GoogleChatClient.Result.failure(400, "O Google Chat recusou."));

        assertEquals(SquadChatService.Delivery.FAILED, service.postNow("SQ1", "texto"));
        assertEquals("O Google Chat recusou.", w.getLastError());
        assertFalse(w.getLastError().contains("SECRETTOKEN"));
    }

    @Test
    @DisplayName("Texto do teste diz quais avisos da squad chegam ao espaço, sem repetir 'squad Squad'")
    void testText() {
        assertEquals("Teste do Portal Tech V&D: os avisos da squad Missão (horas, entregas de dono único, discrepâncias e ações da sprint) "
                + "passarão a chegar neste espaço.", SquadChatService.testText("SQ1", "Missão"));
        assertTrue(SquadChatService.testText("SQ1", "Squad Missão").contains("os avisos da Squad Missão ("));
        assertFalse(SquadChatService.testText("SQ1", "Squad Missão").contains("squad Squad"));
        assertTrue(SquadChatService.testText("SQ1", null).contains("da squad SQ1"));
    }
}
