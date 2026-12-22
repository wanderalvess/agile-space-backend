package com.agilespace.backend.service;

import com.agilespace.backend.domain.SupportChatWebhook;
import com.agilespace.backend.domain.SupportTicket;
import com.agilespace.backend.repository.SupportChatWebhookRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupportChatServiceTest {

    static final String URL = "https://chat.googleapis.com/v1/spaces/AAAAxyz1234/messages?key=K&token=SEGREDO";
    static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    SupportChatWebhookRepository repo;
    GoogleChatClient client;
    SupportChatService service;

    @BeforeEach
    void setup() {
        repo = mock(SupportChatWebhookRepository.class);
        client = mock(GoogleChatClient.class);
        service = new SupportChatService(repo, client, "https://portal.exemplo/", Runnable::run);
    }

    private void ligado() {
        when(repo.findById(SupportChatService.ID)).thenReturn(Optional.of(
                SupportChatWebhook.builder().id(SupportChatService.ID).webhookUrl(URL).spaceHint("1234").build()));
    }

    private static SupportTicket ticket(String subject) {
        return SupportTicket.builder().id(ID).protocol("SUP-0042").type("bug").subject(subject)
                .message("texto particular").requesterName("Ana Silva").requesterEmail("ana@exemplo.com").build();
    }

    @Test
    void mensagemLevaOEssencialELinkSemOTextoDoChamado() {
        String text = service.textFor(SupportChatService.Event.CREATED, ticket("Erro no Poker"));
        assertEquals("*Chamado novo* SUP-0042 · Bug/Erro\nErro no Poker\nDe: Ana Silva\n"
                + "<https://portal.exemplo/admin?tab=chamados&chamado=" + ID + "|Abrir o chamado>", text);
        assertFalse(text.contains("particular"));
        assertFalse(text.contains("ana@exemplo.com"));
    }

    @Test
    void assuntoNaoViraMencaoNemLink() {
        String text = service.textFor(SupportChatService.Event.CREATED, ticket("oi <users/all>\n<https://x.y|clique>"));
        assertFalse(text.contains("<users/all>"));
        assertFalse(text.contains("<https://x.y"));
        assertTrue(text.contains("oi ‹users/all› ‹https://x.y|clique›"));
    }

    @Test
    void semEnderecoPublicoNaoHaLink() {
        SupportChatService s = new SupportChatService(repo, client, "", Runnable::run);
        assertFalse(s.textFor(SupportChatService.Event.REOPENED, ticket("x")).contains("Abrir o chamado"));
    }

    @Test
    void semWebhookNaoEnvia() {
        when(repo.findById(SupportChatService.ID)).thenReturn(Optional.empty());
        service.notifyTeam(SupportChatService.Event.CREATED, ticket("x"));
        verifyNoInteractions(client);
        assertTrue(service.sendTest().isEmpty());
        assertFalse(service.status().configured());
    }

    @Test
    void falhaGuardaOMotivoESucessoLimpa() {
        ligado();
        when(client.send(eq(URL), anyString())).thenReturn(new GoogleChatClient.Result(false, 404, "não encontrou o espaço"));
        service.notifyTeam(SupportChatService.Event.CREATED, ticket("x"));
        verify(repo).recordResult(eq(SupportChatService.ID), eq("não encontrou o espaço"), notNull());

        when(client.send(eq(URL), anyString())).thenReturn(new GoogleChatClient.Result(true, 200, null));
        service.notifyTeam(SupportChatService.Event.CREATED, ticket("x"));
        verify(repo).recordResult(SupportChatService.ID, null, null);
        // Nunca regrava a linha inteira ao enviar: isso ressuscitaria um webhook removido no meio do envio.
        verify(repo, never()).save(any());
    }

    @Test
    void erroInesperadoNaoChegaAQuemAbriuOChamado() {
        ligado();
        when(client.send(any(), any())).thenThrow(new IllegalStateException("x"));
        assertDoesNotThrow(() -> service.notifyTeam(SupportChatService.Event.CREATED, ticket("x")));
        SupportChatService cheio = new SupportChatService(repo, client, "", r -> { throw new RejectedExecutionException(); });
        assertDoesNotThrow(() -> cheio.notifyTeam(SupportChatService.Event.CREATED, ticket("x")));
        assertDoesNotThrow(() -> service.notifyTeam(SupportChatService.Event.CREATED, null));
    }

    @Test
    void envioNaoAconteceNaThreadDeQuemPediu() {
        List<Runnable> fila = new ArrayList<>();
        SupportChatService s = new SupportChatService(repo, client, "", fila::add);
        s.notifyTeam(SupportChatService.Event.CREATED, ticket("x"));
        assertEquals(1, fila.size());
        verifyNoInteractions(client);
    }

    @Test
    void salvarValidaEStatusNaoTrazAUrl() {
        when(client.validate(URL + " ")).thenReturn("AAAAxyz1234");
        SupportChatService.Status st = service.save(URL + " ", "admin1");
        assertTrue(st.configured());
        assertFalse(st.toString().contains("SEGREDO"));
        ArgumentCaptor<SupportChatWebhook> c = ArgumentCaptor.forClass(SupportChatWebhook.class);
        verify(repo).save(c.capture());
        assertEquals(URL, c.getValue().getWebhookUrl());
        assertEquals("admin1", c.getValue().getConfiguredBy());

        when(client.validate("lixo")).thenThrow(new IllegalArgumentException("não serve"));
        assertThrows(IllegalArgumentException.class, () -> service.save("lixo", "admin1"));
        verify(repo, times(1)).save(any());
    }
}
