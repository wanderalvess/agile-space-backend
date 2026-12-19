package com.agilespace.backend.service;

import com.agilespace.backend.domain.AcoesAvisoConfig;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.AcoesAvisoConfigRepository;
import com.agilespace.backend.service.SquadCockpitService.Acao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("AcoesAvisoService - aviso diário das ações da sprint, só quando há ação nova")
class AcoesAvisoServiceTest {

    @Mock AcoesAvisoConfigRepository repository;
    @Mock SquadAccessService accessService;
    @Mock SquadService squadService;
    @Mock SquadCockpitService cockpitService;
    @Mock SquadChatService chatService;
    @Mock NotificationService notificationService;
    @Mock SquadHoursService squadHoursService;
    AcoesAvisoService service;

    static final String SQ = "SQ1";
    Squad squad = Squad.builder().id(SQ).name("Squad Um").jiraProjectKey("ABC").build();

    static final Acao IMP = new Acao("impedimento:ABC-1", "Escalar o ABC-1 e destravar o item", "Sinalizado; parado há 2 dias úteis.", "Agile Master", null);
    static final Acao PREV = new Acao("previsao", "Negociar a saída de cerca de 80 h", "No ritmo de hoje sobram 80 h.", "Product Owner", null);
    static final Acao CARGA = new Acao("carga:rafa", "Redistribuir trabalho de Rafa", "Carga de 180%.", "Tech Lead", null);

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = spy(new AcoesAvisoService(repository, accessService, squadService, cockpitService, chatService, notificationService, squadHoursService));
        ReflectionTestUtils.setField(service, "publicUrl", "https://portal.exemplo.com.br/");
        when(accessService.hasLeadershipLink(eq("lider"), eq(SQ))).thenReturn(true);
        when(repository.findById(SQ)).thenReturn(Optional.empty());
        when(chatService.status(SQ)).thenReturn(new SquadChatService.Status(SQ, true, "1234", null, null, null));
        when(chatService.postNow(anyString(), anyString())).thenReturn(SquadChatService.Delivery.SENT);
        when(squadService.getSquad(SQ)).thenReturn(Optional.of(squad));
        when(squadHoursService.leadershipUserIds(squad)).thenReturn(Set.of("lider"));
        when(notificationService.notifyUsers(any(), any(), any())).thenReturn(Set.of("lider"));
    }

    // dezembro/2026: 9 = quarta, 12 = sábado
    private static ZonedDateTime at(int day, int h, int m) {
        return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, AcoesAvisoService.ZONE);
    }

    private AcoesAvisoConfig ligado(String ultimas) {
        return AcoesAvisoConfig.builder().squadId(SQ).ativo(true).hora("09:00").canalChat(true).canalSino(true).ultimasAcoes(ultimas).build();
    }

    @Test
    @DisplayName("só liderança configura; ligar com Chat sem espaço cadastrado é recusado")
    void configuracao() {
        var e = assertThrows(ResponseStatusException.class, () -> service.salvar(SQ, "outro", new AcoesAvisoService.AvisoRequest(true, "09:00", true, true), at(9, 7, 0)));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        when(chatService.status(SQ)).thenReturn(new SquadChatService.Status(SQ, false, null, null, null, null));
        var e2 = assertThrows(ResponseStatusException.class, () -> service.salvar(SQ, "lider", new AcoesAvisoService.AvisoRequest(true, "09:00", true, true), at(9, 7, 0)));
        assertEquals(HttpStatus.CONFLICT, e2.getStatusCode());
        var ok = service.salvar(SQ, "lider", new AcoesAvisoService.AvisoRequest(true, "09:00", false, true), at(9, 7, 0));
        assertTrue(ok.ativo());
        assertNotNull(ok.proximoEnvioEm());
    }

    @Test
    @DisplayName("ligar depois da hora de hoje começa amanhã, sem disparar já")
    void ligarDepoisDaHora() {
        service.salvar(SQ, "lider", new AcoesAvisoService.AvisoRequest(true, "09:00", true, true), at(9, 15, 0));
        ArgumentCaptor<AcoesAvisoConfig> c = ArgumentCaptor.forClass(AcoesAvisoConfig.class);
        verify(repository).save(c.capture());
        assertFalse(AcoesAvisoService.isDevido(c.getValue(), at(9, 15, 1)));
        assertTrue(AcoesAvisoService.isDevido(c.getValue(), at(10, 9, 0)));
    }

    @Test
    @DisplayName("devido só em dia útil, depois da hora e uma vez por dia")
    void devido() {
        AcoesAvisoConfig cfg = ligado(null);
        assertFalse(AcoesAvisoService.isDevido(cfg, at(9, 8, 59)));
        assertTrue(AcoesAvisoService.isDevido(cfg, at(9, 9, 0)));
        assertFalse(AcoesAvisoService.isDevido(cfg, at(12, 10, 0)), "sábado");
        cfg.setUltimoDiaProcessado(at(9, 9, 0).toLocalDate());
        assertFalse(AcoesAvisoService.isDevido(cfg, at(9, 10, 0)));
    }

    @Test
    @DisplayName("ação nova: avisa no Chat (sem a carga de uma pessoa) e no sino (com tudo) e guarda o que viu")
    void avisaSoONovo() {
        doReturn(List.of(IMP, PREV, CARGA)).when(service).acoesDaSquad(eq(squad), any());
        AcoesAvisoConfig cfg = ligado("previsao");
        service.processar(cfg, at(9, 9, 0));

        ArgumentCaptor<String> chat = ArgumentCaptor.forClass(String.class);
        verify(chatService).postNow(eq(SQ), chat.capture());
        assertTrue(chat.getValue().contains("1 ação nova"), chat.getValue());
        assertTrue(chat.getValue().contains("Escalar o ABC-1"));
        assertFalse(chat.getValue().contains("Rafa"), "carga de pessoa não vai para o Chat do time");
        assertFalse(chat.getValue().contains("Negociar"), "a previsão já tinha sido avisada");
        assertTrue(chat.getValue().contains("https://portal.exemplo.com.br/squad?squadId=SQ1"));

        ArgumentCaptor<NotificationService.Draft> sino = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("lider")), sino.capture(), any());
        assertTrue(sino.getValue().text().startsWith("2 ações novas (3 no total)"), sino.getValue().text());
        assertTrue(sino.getValue().text().contains("Rafa"));
        assertEquals("ACOES_AVISO:SQ1:2026-12-09", sino.getValue().dedupeKey());

        assertEquals(Set.of("impedimento:ABC-1", "previsao", "carga:rafa"), AcoesAvisoService.parseIds(cfg.getUltimasAcoes()));
        assertEquals(at(9, 9, 0).toLocalDate(), cfg.getUltimoDiaProcessado());
        assertNotNull(cfg.getUltimoEnvioEm());
    }

    @Test
    @DisplayName("nada novo: não envia, mas fecha o dia e atualiza a lista (ação resolvida que volta é nova de novo)")
    void semNovidade() {
        doReturn(List.of(PREV)).when(service).acoesDaSquad(eq(squad), any());
        AcoesAvisoConfig cfg = ligado("impedimento:ABC-1\nprevisao");
        service.processar(cfg, at(9, 9, 0));
        verify(chatService, never()).postNow(anyString(), anyString());
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        assertEquals("Nenhuma ação nova: nada enviado.", cfg.getUltimoResultado());
        assertEquals(Set.of("previsao"), AcoesAvisoService.parseIds(cfg.getUltimasAcoes()));
        assertNull(cfg.getUltimoEnvioEm());
    }

    @Test
    @DisplayName("só a carga de uma pessoa é nova: vai pelo sino e o Chat fica quieto")
    void soCargaNova() {
        doReturn(List.of(PREV, CARGA)).when(service).acoesDaSquad(eq(squad), any());
        AcoesAvisoConfig cfg = ligado("previsao");
        service.processar(cfg, at(9, 9, 0));
        verify(chatService, never()).postNow(anyString(), anyString());
        verify(notificationService).notifyUsers(any(), any(), any());
    }

    @Test
    @DisplayName("ligar de novo zera o que já foi visto: o primeiro aviso traz as ações abertas")
    void religarZera() {
        AcoesAvisoConfig antigo = AcoesAvisoConfig.builder().squadId(SQ).ativo(false).hora("09:00").canalChat(false).canalSino(true)
                .ultimasAcoes("previsao").build();
        when(repository.findById(SQ)).thenReturn(Optional.of(antigo));
        service.salvar(SQ, "lider", new AcoesAvisoService.AvisoRequest(true, null, null, null), at(9, 7, 0));
        assertNull(antigo.getUltimasAcoes());
    }
}
