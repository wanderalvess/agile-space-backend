package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoConfig;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.DiscrepanciaAvisoConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("DiscrepanciaAvisoService - configuração por squad e envio agendado")
class DiscrepanciaAvisoServiceTest {

    @Mock DiscrepanciaAvisoConfigRepository repository;
    @Mock com.agilespace.backend.repository.DiscrepanciaAvisoPessoalRepository pessoalRepository;
    @Mock SquadAccessService accessService;
    @Mock SquadService squadService;
    @Mock SquadDiscrepanciasService discrepanciasService;
    @Mock SquadChatService chatService;
    @Mock NotificationService notificationService;
    @Mock SquadHoursService squadHoursService;
    DiscrepanciaAvisoService service;

    static final String SQ = "SQ1";
    Squad squad = Squad.builder().id(SQ).name("Squad Um").jiraProjectKey("ABC").build();

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new DiscrepanciaAvisoService(repository, pessoalRepository, accessService, squadService, discrepanciasService, chatService,
                notificationService, squadHoursService);
        ReflectionTestUtils.setField(service, "publicUrl", "https://portal.exemplo.com.br/");
        when(accessService.hasLeadershipLink(eq("lider"), eq(SQ))).thenReturn(true);
        when(repository.findById(SQ)).thenReturn(Optional.empty());
        when(chatService.status(SQ)).thenReturn(new SquadChatService.Status(SQ, true, "1234", null, null, null));
        when(squadService.getSquad(SQ)).thenReturn(Optional.of(squad));
        when(squadHoursService.leadershipUserIds(squad)).thenReturn(Set.of("lider"));
        when(notificationService.notifyUsers(any(), any(), any())).thenReturn(Set.of("lider"));
    }

    // dezembro/2026: dia 7 = segunda, 9 = quarta, 12 = sábado
    private static ZonedDateTime at(int day, int h, int m) {
        return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, DiscrepanciaAvisoService.ZONE);
    }

    private DiscrepanciaAvisoService.AvisoRequest req(Boolean ativo, String freq, List<Integer> dias, String hora,
                                                      List<String> tipos, Boolean chat, Boolean sino) {
        return new DiscrepanciaAvisoService.AvisoRequest(ativo, freq, dias, hora, tipos, chat, sino);
    }

    private ResponseStatusException salvarErro(DiscrepanciaAvisoService.AvisoRequest r) {
        return assertThrows(ResponseStatusException.class, () -> service.salvar(SQ, "lider", "USER", r, at(9, 7, 0)));
    }

    private DiscrepanciaAvisoConfig cfg(String freq, String dias, String hora, boolean chat, boolean sino) {
        return DiscrepanciaAvisoConfig.builder().squadId(SQ).ativo(true).frequencia(freq).diasSemana(dias).hora(hora)
                .tipos("SEM_ESTIMATIVA,SEM_RESPONSAVEL").canalChat(chat).canalSino(sino).build();
    }

    private SquadDiscrepanciasService.Resultado resultado(int semEst, int semResp) {
        List<SquadDiscrepanciasService.Resumo> resumo = List.of(
                new SquadDiscrepanciasService.Resumo("SEM_ESTIMATIVA", "Sem estimativa", semEst, ""),
                new SquadDiscrepanciasService.Resumo("SEM_RESPONSAVEL", "Sem responsável", semResp, ""),
                new SquadDiscrepanciasService.Resumo("HORAS_ACIMA_DO_ESTIMADO", "Horas acima do estimado", 2, ""));
        List<SquadDiscrepanciasService.Item> itens = new java.util.ArrayList<>();
        for (int i = 1; i <= semEst; i++) {
            itens.add(new SquadDiscrepanciasService.Item("ABC-" + i, "Tarefa " + i, "SEM_ESTIMATIVA", "To Do", "u1", "Maria Silva",
                    "detalhe", null, null, 12.5, null));
        }
        for (int i = 1; i <= semResp; i++) {
            itens.add(new SquadDiscrepanciasService.Item("XYZ-" + i, "Outra " + i, "SEM_RESPONSAVEL", "To Do", null, null,
                    "detalhe", null, null, null, null));
        }
        itens.add(new SquadDiscrepanciasService.Item("ABC-99", "Estourou", "HORAS_ACIMA_DO_ESTIMADO", "Doing", "u2", "João Souza",
                "d", null, 4.0, 9.0, null));
        return new SquadDiscrepanciasService.Resultado("1", "Sprint 7", "2026-12-09T10:00:00Z", resumo, itens);
    }

    // ------------------------------------------------------------ default e autorização

    @Test
    @DisplayName("Sem configuração: devolve o padrão (desligado, diária, 08:00, todos os tipos, ambos os canais)")
    void defaults() {
        DiscrepanciaAvisoService.Aviso a = service.get(SQ, "lider", "USER");
        assertFalse(a.ativo());
        assertEquals("DIARIA", a.frequencia());
        assertEquals(List.of(1, 2, 3, 4, 5), a.diasSemana());
        assertEquals("08:00", a.hora());
        assertEquals(5, a.tipos().size());
        assertTrue(a.canalChat());
        assertTrue(a.canalSino());
        assertTrue(a.chatConfigurado());
        assertNull(a.ultimoEnvioEm());
        assertNull(a.proximoEnvioEm());
    }

    @Test
    @DisplayName("Quem não é liderança recebe 403 nos três endpoints")
    void forbidden() {
        for (Runnable r : List.<Runnable>of(
                () -> service.get(SQ, "membro", "USER"),
                () -> service.salvar(SQ, "membro", "USER", req(true, null, null, null, null, null, null)),
                () -> service.testar(SQ, "membro", "USER"))) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, r::run);
            assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        }
        verify(repository, never()).save(any());
        verifyNoInteractions(chatService);
    }

    @Test
    @DisplayName("Administrador sem vínculo de liderança e liderança de OUTRA squad também recebem 403 (sem passe de ADMIN)")
    void adminSemVinculoELiderDeOutra() {
        when(accessService.isSquadLeadership(eq(SQ), anyString(), any())).thenReturn(true); // a regra antiga deixaria passar
        when(accessService.hasLeadershipLink("liderOutra", "OUTRA")).thenReturn(true);
        for (String[] quem : new String[][]{{"adm", "ADMIN"}, {"liderOutra", "USER"}}) {
            for (Runnable r : List.<Runnable>of(
                    () -> service.get(SQ, quem[0], quem[1]),
                    () -> service.salvar(SQ, quem[0], quem[1], req(true, null, null, null, null, null, null)),
                    () -> service.testar(SQ, quem[0], quem[1]))) {
                ResponseStatusException e = assertThrows(ResponseStatusException.class, r::run);
                assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
                assertEquals("Só a liderança desta squad configura os avisos da squad.", e.getReason());
            }
        }
        verify(repository, never()).save(any());
        verifyNoInteractions(chatService);
    }

    @Test
    @DisplayName("Liderança da squad lê a configuração (200)")
    void liderLe() {
        when(chatService.status(SQ)).thenReturn(new SquadChatService.Status(SQ, false, null, null, null, null));
        assertNotNull(service.get(SQ, "lider", "USER"));
    }

    @Test
    @DisplayName("Link do aviso leva a squad (codificada)")
    void linkComSquad() {
        assertEquals("/squad/metricas?pergunta=discrepancias&squadId=SQ1", DiscrepanciaAvisoService.link("SQ1"));
        assertEquals("/squad/metricas?pergunta=discrepancias&squadId=A%2FB", DiscrepanciaAvisoService.link("A/B"));
        assertEquals("/squad/metricas?pergunta=discrepancias", DiscrepanciaAvisoService.link(null));
    }

    // ------------------------------------------------------------ validações do PUT

    @Test
    @DisplayName("Hora fora de 06:00-20:00 ou em formato errado = 400")
    void horaInvalida() {
        for (String h : new String[]{"05:59", "20:01", "8:00", "25:00", "abc", "08:60"}) {
            assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, null, null, h, null, null, null)).getStatusCode(), h);
        }
        assertDoesNotThrow(() -> service.salvar(SQ, "lider", "USER", req(false, null, null, "06:00", null, null, null), at(9, 7, 0)));
        assertDoesNotThrow(() -> service.salvar(SQ, "lider", "USER", req(false, null, null, "20:00", null, null, null), at(9, 7, 0)));
    }

    @Test
    @DisplayName("Semanal sem dias = 400; sábado/domingo = 400; diária ignora os dias")
    void dias() {
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, "SEMANAL", List.of(), null, null, null, null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, "SEMANAL", List.of(6), null, null, null, null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, "SEMANAL", List.of(0), null, null, null, null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, "MENSAL", null, null, null, null, null)).getStatusCode());
        DiscrepanciaAvisoService.Aviso a = service.salvar(SQ, "lider", "USER", req(false, "DIARIA", List.of(), null, null, null, null), at(9, 7, 0));
        assertEquals("DIARIA", a.frequencia());
        DiscrepanciaAvisoService.Aviso s = service.salvar(SQ, "lider", "USER", req(false, "SEMANAL", List.of(3, 1, 3), null, null, null, null), at(9, 7, 0));
        assertEquals(List.of(1, 3), s.diasSemana());
    }

    @Test
    @DisplayName("Tipos vazios ou desconhecidos = 400")
    void tipos() {
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, null, null, null, List.of(), null, null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(false, null, null, null, List.of("OUTRO"), null, null)).getStatusCode());
        DiscrepanciaAvisoService.Aviso a = service.salvar(SQ, "lider", "USER", req(false, null, null, null, List.of("SEM_ESTIMATIVA"), null, null), at(9, 7, 0));
        assertEquals(List.of("SEM_ESTIMATIVA"), a.tipos());
    }

    @Test
    @DisplayName("Ligar o Chat sem webhook = 409 com a mensagem; só o sino pode ser ligado sem webhook")
    void semWebhook() {
        when(chatService.status(SQ)).thenReturn(new SquadChatService.Status(SQ, false, null, null, null, null));
        ResponseStatusException e = salvarErro(req(true, null, null, null, null, true, true));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        assertEquals("Cadastre o espaço do Google Chat da squad antes de ligar o aviso no Chat.", e.getReason());
        verify(repository, never()).save(any());

        DiscrepanciaAvisoService.Aviso a = service.salvar(SQ, "lider", "USER", req(true, null, null, null, null, false, true), at(9, 7, 0));
        assertTrue(a.ativo());
        assertFalse(a.chatConfigurado());
    }

    @Test
    @DisplayName("Ativo sem nenhum canal = 400")
    void semCanal() {
        assertEquals(HttpStatus.BAD_REQUEST, salvarErro(req(true, null, null, null, null, false, false)).getStatusCode());
    }

    @Test
    @DisplayName("Salvar guarda quem configurou e devolve o próximo envio; ligar depois do horário não dispara na hora")
    void salvarGrava() {
        ArgumentCaptor<DiscrepanciaAvisoConfig> cap = ArgumentCaptor.forClass(DiscrepanciaAvisoConfig.class);
        DiscrepanciaAvisoService.Aviso a = service.salvar(SQ, "lider", "USER", req(true, "DIARIA", null, "08:00", null, true, true), at(9, 10, 0));
        verify(repository).save(cap.capture());
        assertEquals("lider", cap.getValue().getConfiguradoPor());
        assertNotNull(cap.getValue().getConfiguradoEm());
        assertEquals(LocalDate.of(2026, 12, 9), cap.getValue().getUltimoDiaProcessado());
        assertEquals(at(10, 8, 0).toInstant().toString(), a.proximoEnvioEm());
        assertFalse(DiscrepanciaAvisoService.isDevido(cap.getValue(), at(9, 10, 1)));
    }

    // ------------------------------------------------------------ é dia de enviar

    @Test
    @DisplayName("Diária: só dia útil, só depois do horário, uma vez por dia")
    void devidoDiaria() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(9, 7, 59)));
        assertTrue(DiscrepanciaAvisoService.isDevido(c, at(9, 8, 0)));
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(12, 9, 0)), "sábado");
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(13, 9, 0)), "domingo");
        c.setUltimoDiaProcessado(LocalDate.of(2026, 12, 9));
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(9, 12, 0)), "já processado hoje");
        assertTrue(DiscrepanciaAvisoService.isDevido(c, at(10, 8, 0)), "dia seguinte");
        c.setAtivo(false);
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(10, 8, 0)));
    }

    @Test
    @DisplayName("Semanal: só nos dias escolhidos")
    void devidoSemanal() {
        DiscrepanciaAvisoConfig c = cfg("SEMANAL", "1,3", "08:00", true, true);
        assertTrue(DiscrepanciaAvisoService.isDevido(c, at(7, 9, 0)), "segunda");
        assertFalse(DiscrepanciaAvisoService.isDevido(c, at(8, 9, 0)), "terça");
        assertTrue(DiscrepanciaAvisoService.isDevido(c, at(9, 9, 0)), "quarta");
        assertEquals(at(9, 8, 0).toInstant().toString(), DiscrepanciaAvisoService.proximoEnvio(c, at(8, 9, 0)));
    }

    // ------------------------------------------------------------ envio

    @Test
    @DisplayName("Sem discrepância nos tipos escolhidos: não envia nada e marca o dia como processado")
    void naoEnviaVazio() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        // só há HORAS_ACIMA_DO_ESTIMADO, que a squad não escolheu
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(0, 0));

        assertEquals(1, service.rodar(at(9, 8, 5)));

        verify(chatService, never()).postNow(anyString(), anyString());
        assertEquals(LocalDate.of(2026, 12, 9), c.getUltimoDiaProcessado());
        assertNull(c.getUltimoEnvioEm());
        // próximo minuto: não reavalia
        assertEquals(0, service.rodar(at(9, 8, 6)));
        verify(discrepanciasService, times(1)).resumoParaAviso(any(), any());
    }

    @Test
    @DisplayName("Envia no Chat e no sino, grava o último envio e não repete no mesmo dia")
    void enviaUmaVez() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(2, 1));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.SENT);

        assertEquals(1, service.rodar(at(9, 8, 0)));
        assertEquals(0, service.rodar(at(9, 8, 1)));

        verify(chatService, times(1)).postNow(eq(SQ), anyString());
        ArgumentCaptor<NotificationService.Draft> d = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService, times(1)).notifyUsers(eq(Set.of("lider")), d.capture(), any());
        assertEquals("DISCREPANCIA_AVISO:SQ1:2026-12-09", d.getValue().dedupeKey());
        assertEquals("/squad/metricas?pergunta=discrepancias&squadId=SQ1", d.getValue().link());
        assertNotNull(c.getUltimoEnvioEm());
    }

    @Test
    @DisplayName("Chat falhou: o sino ainda é feito; a janela fica processada")
    void chatFalhaSinoSegue() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(2, 1));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.FAILED);

        service.rodar(at(9, 8, 0));

        verify(notificationService).notifyUsers(any(), any(), any());
        assertTrue(c.getUltimoResultado().contains("FAILED"));
        assertEquals(LocalDate.of(2026, 12, 9), c.getUltimoDiaProcessado());
    }

    @Test
    @DisplayName("Sino falhou: o Chat já foi enviado e a falha não derruba o ciclo")
    void sinoFalhaChatSegue() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(2, 1));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.SENT);
        when(notificationService.notifyUsers(any(), any(), any())).thenThrow(new IllegalStateException("boom"));

        assertDoesNotThrow(() -> service.rodar(at(9, 8, 0)));
        assertNotNull(c.getUltimoEnvioEm());
    }

    @Test
    @DisplayName("Falha em uma squad não impede as outras")
    void umaSquadFalha() {
        DiscrepanciaAvisoConfig ruim = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        ruim.setSquadId("RUIM");
        DiscrepanciaAvisoConfig boa = cfg("DIARIA", "1,2,3,4,5", "08:00", true, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(ruim, boa));
        when(squadService.getSquad("RUIM")).thenThrow(new IllegalStateException("x"));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(1, 0));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.SENT);

        assertEquals(1, service.rodar(at(9, 8, 0)));
        verify(chatService).postNow(eq(SQ), anyString());
    }

    @Test
    @DisplayName("Só o sino ligado: não posta no Chat")
    void soSino() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", false, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(1, 0));
        service.rodar(at(9, 8, 0));
        verify(chatService, never()).postNow(anyString(), anyString());
        verify(notificationService).notifyUsers(any(), any(), any());
    }

    @Test
    @DisplayName("Quem ligou o panorama da squad no proprio aviso não recebe o sino da squad em duplicidade")
    void liderComAvisoPessoalNaoRecebeEmDuplicidade() {
        DiscrepanciaAvisoConfig c = cfg("DIARIA", "1,2,3,4,5", "08:00", false, true);
        when(repository.findByAtivoTrue()).thenReturn(List.of(c));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(1, 0));
        when(squadHoursService.leadershipUserIds(squad)).thenReturn(Set.of("lider", "outro"));
        when(pessoalRepository.findBySquadIdAndAtivoTrueAndEscopo(SQ, "SQUAD")).thenReturn(List.of(
                com.agilespace.backend.domain.DiscrepanciaAvisoPessoal.builder().squadId(SQ).userId("lider").ativo(true).escopo("SQUAD").build()));
        service.rodar(at(9, 8, 0));
        ArgumentCaptor<java.util.Collection<String>> dest = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(notificationService).notifyUsers(dest.capture(), any(), any());
        assertEquals(Set.of("outro"), Set.copyOf(dest.getValue()));
    }

    // ------------------------------------------------------------ conteúdo

    @Test
    @DisplayName("Mensagem: contagem por tipo, até 5 itens com chave e título, link; sem nomes de pessoas nem horas")
    void mensagemPrivada() {
        String t = DiscrepanciaAvisoService.composeChatBody(squad, resultado(8, 1),
                List.of("SEM_ESTIMATIVA", "SEM_RESPONSAVEL"), "https://portal.exemplo.com.br/");
        assertTrue(t.contains("Sem estimativa*: 8"));
        assertTrue(t.contains("ABC-5 — Tarefa 5"));
        assertFalse(t.contains("ABC-6"), "no máximo 5 por tipo");
        assertTrue(t.contains("… e mais 3"));
        assertTrue(t.contains("XYZ-1"));
        assertFalse(t.contains("ABC-99"), "tipo não escolhido fica de fora");
        assertTrue(t.contains("Abrir no portal: https://portal.exemplo.com.br/squad/metricas?pergunta=discrepancias&squadId=SQ1"), t);
        assertFalse(t.contains("Maria"));
        assertFalse(t.contains("João"));
        assertFalse(t.contains("12,5"));
        assertFalse(t.contains("12.5"));
        assertFalse(t.contains("9.0"));

        String sino = DiscrepanciaAvisoService.composeSinoText(resultado(8, 1), List.of("SEM_ESTIMATIVA"));
        assertEquals("8 discrepância(s) na sprint — Sem estimativa: 8.", sino);
    }

    @Test
    @DisplayName("Sem URL pública: mensagem sai sem link")
    void semLink() {
        String t = DiscrepanciaAvisoService.composeChatBody(squad, resultado(1, 0), List.of("SEM_ESTIMATIVA"), "");
        assertFalse(t.contains("Abrir no portal"));
    }

    // ------------------------------------------------------------ teste manual

    @Test
    @DisplayName("Teste manual: diz que é teste, não grava último envio nem marca o dia")
    void testeManual() {
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(2, 0));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.SENT);

        DiscrepanciaAvisoService.TesteResposta r = service.testar(SQ, "lider", "USER");

        assertEquals("ENVIADO", r.resultado());
        ArgumentCaptor<String> txt = ArgumentCaptor.forClass(String.class);
        verify(chatService).postNow(eq(SQ), txt.capture());
        assertTrue(txt.getValue().contains("TESTE"));
        assertTrue(txt.getValue().contains("ABC-1"));
        verify(repository, never()).save(any());
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("Teste manual: SEM_CHAT e FALHOU")
    void testeResultados() {
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado(1, 0));
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.NOT_CONFIGURED);
        assertEquals("SEM_CHAT", service.testar(SQ, "lider", "USER").resultado());
        when(chatService.postNow(eq(SQ), anyString())).thenReturn(SquadChatService.Delivery.FAILED);
        assertEquals("FALHOU", service.testar(SQ, "lider", "USER").resultado());
    }
}
