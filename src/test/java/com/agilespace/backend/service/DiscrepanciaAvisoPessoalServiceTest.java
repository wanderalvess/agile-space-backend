package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoPessoal;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.DiscrepanciaAvisoPessoalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("DiscrepanciaAvisoPessoalService - cada pessoa escolhe o proprio aviso")
class DiscrepanciaAvisoPessoalServiceTest {

    static final String SQ = "SQ1";
    @Mock DiscrepanciaAvisoPessoalRepository repository;
    @Mock SquadAccessService accessService;
    @Mock SquadService squadService;
    @Mock SquadDiscrepanciasService discrepanciasService;
    @Mock NotificationService notificationService;
    @Mock JiraIdentityService jiraIdentityService;
    @Mock UserChatService userChatService;

    Squad squad = Squad.builder().id(SQ).name("Squad Um").jiraProjectKey("ABC").build();
    DiscrepanciaAvisoPessoalService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new DiscrepanciaAvisoPessoalService(repository, accessService, squadService, discrepanciasService,
                notificationService, userChatService, jiraIdentityService);
        when(accessService.hasMembershipLink(anyString(), eq(SQ))).thenReturn(true);
        when(accessService.hasLeadershipLink(eq("lider"), eq(SQ))).thenReturn(true);
        when(repository.findBySquadIdAndUserId(anyString(), anyString())).thenReturn(Optional.empty());
        when(squadService.getSquad(SQ)).thenReturn(Optional.of(squad));
        // conta do Jira de cada pessoa NESTA squad (regra única do JiraIdentityService)
        when(jiraIdentityService.contaNaSquad("dev", SQ)).thenReturn("acc-dev");
        when(jiraIdentityService.contaNaSquad("lider", SQ)).thenReturn("acc-lider");
        when(notificationService.notifyUsers(any(), any(), any())).thenAnswer(i -> Set.copyOf((Collection<String>) i.getArgument(0)));
    }

    // dezembro/2026: dia 9 = quarta, 12 = sabado
    private static ZonedDateTime at(int day, int h, int m) {
        return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, DiscrepanciaAvisoService.ZONE);
    }

    private static DiscrepanciaAvisoPessoalService.AvisoRequest req(Boolean ativo, String escopo, String freq, List<Integer> dias,
                                                                    String hora, List<String> tipos) {
        return new DiscrepanciaAvisoPessoalService.AvisoRequest(ativo, escopo, freq, dias, hora, tipos);
    }

    private DiscrepanciaAvisoPessoal pref(String userId, String escopo, String freq, String dias, String hora, String tipos) {
        return DiscrepanciaAvisoPessoal.builder().squadId(SQ).userId(userId).ativo(true).escopo(escopo).frequencia(freq)
                .diasSemana(dias).hora(hora).tipos(tipos).build();
    }

    private SquadDiscrepanciasService.Resultado resultado() {
        List<SquadDiscrepanciasService.Item> itens = new ArrayList<>();
        itens.add(new SquadDiscrepanciasService.Item("ABC-1", "Minha 1", "SEM_ESTIMATIVA", "To Do", "acc-dev", "Dev", "d", null, null, null, null));
        itens.add(new SquadDiscrepanciasService.Item("ABC-2", "Minha 2", "SEM_ESTIMATIVA", "To Do", "ACC-DEV", "Dev", "d", null, null, null, null));
        itens.add(new SquadDiscrepanciasService.Item("ABC-3", "Do colega", "SEM_ESTIMATIVA", "To Do", "acc-outro", "Outro", "d", null, null, null, null));
        itens.add(new SquadDiscrepanciasService.Item("ABC-4", "Estourou", "HORAS_ACIMA_DO_ESTIMADO", "Doing", "acc-dev", "Dev", "d", null, 4.0, 9.0, null));
        itens.add(new SquadDiscrepanciasService.Item("ABC-5", "Sem dono", "SEM_RESPONSAVEL", "Doing", null, null, "d", null, null, null, null));
        List<SquadDiscrepanciasService.Resumo> resumo = List.of(
                new SquadDiscrepanciasService.Resumo("SEM_ESTIMATIVA", "Sem estimativa", 3, ""),
                new SquadDiscrepanciasService.Resumo("HORAS_ACIMA_DO_ESTIMADO", "Horas acima do estimado", 1, ""),
                new SquadDiscrepanciasService.Resumo("SEM_RESPONSAVEL", "Sem responsável", 1, ""));
        return new SquadDiscrepanciasService.Resultado("1", "Sprint 7", "2026-12-09T10:00:00Z", resumo, itens);
    }

    // ------------------------------------------------------------ padrão e autorização

    @Test
    @DisplayName("Sem preferência: padrão desligado, escopo meus, sem o tipo 'sem responsável'")
    void padrao() {
        DiscrepanciaAvisoPessoalService.Aviso a = service.get(SQ, "dev", "USER");
        assertFalse(a.ativo());
        assertEquals("MEUS", a.escopo());
        assertEquals("DIARIA", a.frequencia());
        assertEquals("08:00", a.hora());
        assertEquals(4, a.tipos().size());
        assertFalse(a.tipos().contains("SEM_RESPONSAVEL"));
        assertFalse(a.podeEscopoSquad());
        assertTrue(a.contaJiraCadastrada());
        assertNull(a.proximoEnvioEm());
    }

    @Test
    @DisplayName("Quem não é da squad não vê nem salva")
    void foraDaSquad() {
        when(accessService.hasMembershipLink("intruso", SQ)).thenReturn(false);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.get(SQ, "intruso", "USER")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.salvar(SQ, "intruso", "USER", req(true, null, null, null, null, null), at(9, 7, 0))).getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Administrador sem vínculo na squad não vê nem salva o aviso pessoal dela (sem passe de ADMIN)")
    void adminSemVinculo() {
        when(accessService.hasMembershipLink("adm", SQ)).thenReturn(false);
        when(accessService.matchesSquad(eq(SQ), eq("adm"), any())).thenReturn(true); // a regra antiga deixaria passar
        when(accessService.isSquadLeadership(eq(SQ), eq("adm"), any())).thenReturn(true);
        var e = assertThrows(ResponseStatusException.class, () -> service.get(SQ, "adm", "ADMIN"));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        assertEquals(DiscrepanciaAvisoPessoalService.MSG_SEM_VINCULO, e.getReason());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.salvar(SQ, "adm", "ADMIN", req(true, "SQUAD", null, null, null, null), at(9, 7, 0))).getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Panorama: membro, administrador com vínculo comum e liderança de OUTRA squad recebem 403")
    void panoramaSoLiderancaDestaSquad() {
        when(accessService.isSquadLeadership(eq(SQ), anyString(), any())).thenReturn(true); // a regra antiga deixaria passar
        for (String quem : List.of("dev", "adm", "liderOutra")) {
            var e = assertThrows(ResponseStatusException.class,
                    () -> service.salvar(SQ, quem, "ADMIN", req(true, "SQUAD", null, null, null, null), at(9, 7, 0)));
            assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode(), quem);
            assertEquals(DiscrepanciaAvisoPessoalService.MSG_PANORAMA, e.getReason());
        }
        assertDoesNotThrow(() -> service.salvar(SQ, "lider", "USER", req(true, "SQUAD", null, null, null, null), at(9, 7, 0)));
    }

    @Test
    @DisplayName("A conta do Jira é a da pessoa NESTA squad: sem ela, 409 ao ligar os meus itens e contaJiraCadastrada falso")
    void contaPorSquad() {
        when(jiraIdentityService.contaNaSquad("ana", SQ)).thenReturn(null);
        when(jiraIdentityService.contaNaSquad("ana", "OUTRA")).thenReturn("acc-ana");
        assertFalse(service.get(SQ, "ana", "USER").contaJiraCadastrada());
        var e = assertThrows(ResponseStatusException.class,
                () -> service.salvar(SQ, "ana", "USER", req(true, "MEUS", null, null, null, null), at(9, 7, 0)));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        assertEquals(DiscrepanciaAvisoPessoalService.MSG_SEM_JIRA, e.getReason());
    }

    @Test
    @DisplayName("Liderança enxerga que pode escolher o panorama; membro comum não")
    void podeEscopoSquad() {
        assertTrue(service.get(SQ, "lider", "USER").podeEscopoSquad());
        assertFalse(service.get(SQ, "dev", "USER").podeEscopoSquad());
    }

    // ------------------------------------------------------------ salvar

    @Test
    @DisplayName("Dev liga o aviso dos próprios itens: salva só os campos da pessoa, com a chave dele")
    void devLiga() {
        ArgumentCaptor<DiscrepanciaAvisoPessoal> cap = ArgumentCaptor.forClass(DiscrepanciaAvisoPessoal.class);
        DiscrepanciaAvisoPessoalService.Aviso a = service.salvar(SQ, "dev", "USER",
                req(true, "MEUS", "SEMANAL", List.of(5, 1, 1), "09:30", List.of("SEM_ESTIMATIVA")), at(9, 7, 0));
        verify(repository).save(cap.capture());
        assertEquals("dev", cap.getValue().getUserId());
        assertEquals(SQ, cap.getValue().getSquadId());
        assertEquals("1,5", cap.getValue().getDiasSemana());
        assertTrue(a.ativo());
        assertEquals(List.of("SEM_ESTIMATIVA"), a.tipos());
        assertNotNull(a.proximoEnvioEm());
    }

    @Test
    @DisplayName("Dev não pode escolher o panorama da squad (403)")
    void devNaoEscolhePanorama() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.salvar(SQ, "dev", "USER", req(true, "SQUAD", null, null, null, null), at(9, 7, 0)));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Liderança escolhe o panorama da squad e mantém todos os tipos")
    void liderPanorama() {
        DiscrepanciaAvisoPessoalService.Aviso a = service.salvar(SQ, "lider", "USER",
                req(true, "SQUAD", null, null, null, List.of("SEM_RESPONSAVEL", "SEM_ESTIMATIVA")), at(9, 7, 0));
        assertEquals("SQUAD", a.escopo());
        assertEquals(List.of("SEM_RESPONSAVEL", "SEM_ESTIMATIVA"), a.tipos());
    }

    @Test
    @DisplayName("Sem conta do Jira não liga o aviso dos próprios itens (409); desligado pode salvar")
    void semJira() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.salvar(SQ, "semjira", "USER", req(true, "MEUS", null, null, null, null), at(9, 7, 0)));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        assertDoesNotThrow(() -> service.salvar(SQ, "semjira", "USER", req(false, "MEUS", null, null, "10:00", null), at(9, 7, 0)));
    }

    @Test
    @DisplayName("Validações: frequência, dia, hora, tipo desconhecido e só 'sem responsável' nos meus itens")
    void validacoes() {
        for (DiscrepanciaAvisoPessoalService.AvisoRequest r : List.of(
                req(true, null, "MENSAL", null, null, null),
                req(true, null, "SEMANAL", List.of(6), null, null),
                req(true, null, null, null, "05:00", null),
                req(true, null, null, null, "8h", null),
                req(true, null, null, null, null, List.of("INVENTADO")),
                req(true, null, null, null, null, List.of()),
                req(true, "MEUS", null, null, null, List.of("SEM_RESPONSAVEL")),
                req(true, "NADA", null, null, null, null))) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class,
                    () -> service.salvar(SQ, "dev", "USER", r, at(9, 7, 0)));
            assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        }
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Ligar depois do horário de hoje começa só amanhã (não dispara na hora)")
    void ligarDepoisDoHorario() {
        ArgumentCaptor<DiscrepanciaAvisoPessoal> cap = ArgumentCaptor.forClass(DiscrepanciaAvisoPessoal.class);
        service.salvar(SQ, "dev", "USER", req(true, "MEUS", "DIARIA", null, "08:00", null), at(9, 15, 0));
        verify(repository).save(cap.capture());
        assertEquals(at(9, 0, 0).toLocalDate(), cap.getValue().getUltimoDiaProcessado());
    }

    // ------------------------------------------------------------ envio

    @Test
    @DisplayName("Meu Google Chat: com webhook pessoal o mesmo aviso vai ao espaço da pessoa; falha do Chat não desfaz o sino")
    void enviaTambemAoChatPessoal() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        doReturn(java.util.Set.of("dev")).when(notificationService).notifyUsers(any(), any(), any());
        when(userChatService.send(eq("dev"), anyString())).thenReturn(Optional.of(new GoogleChatClient.Result(false, 500, "falhou")));

        assertEquals(1, service.rodar(at(9, 8, 0)));

        ArgumentCaptor<String> texto = ArgumentCaptor.forClass(String.class);
        verify(userChatService).send(eq("dev"), texto.capture());
        assertTrue(texto.getValue().contains("ABC-1"), texto.getValue());
        assertFalse(texto.getValue().contains("ABC-3"), "item do colega não vai ao Chat dele");
        assertNotNull(p.getUltimoEnvioEm());
        assertTrue(p.getUltimoResultado().contains("Meu Chat: FALHOU"), p.getUltimoResultado());
    }

    @Test
    @DisplayName("Meu Google Chat: sem sino enviado (já recebeu hoje) não repete no Chat")
    void naoRepeteNoChat() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        doReturn(java.util.Set.of()).when(notificationService).notifyUsers(any(), any(), any());
        service.rodar(at(9, 8, 0));
        verifyNoInteractions(userChatService);
    }

    @Test
    @DisplayName("Meus itens: avisa só o dono, só com os itens dele (chave sem diferenciar maiúsculas), sem nomes e sem horas")
    void enviaSoOsItensDoDono() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA,HORAS_ACIMA_DO_ESTIMADO");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        assertEquals(1, service.rodar(at(9, 8, 0)));

        ArgumentCaptor<Collection<String>> dest = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(dest.capture(), draft.capture(), any());
        assertEquals(List.of("dev"), List.copyOf(dest.getValue()));
        String texto = draft.getValue().text();
        assertTrue(texto.startsWith("3 itens seus precisam de atenção"), texto);
        assertTrue(texto.contains("ABC-1") && texto.contains("ABC-2") && texto.contains("ABC-4"), texto);
        assertFalse(texto.contains("ABC-3"), "item do colega não entra");
        assertFalse(texto.contains("Outro"));
        assertFalse(texto.contains("9"), "sem horas lançadas: " + texto);
        assertTrue(draft.getValue().dedupeKey().startsWith("DISCREPANCIA_PESSOAL:SQ1:dev:"));
        assertEquals("/squad/metricas?pergunta=discrepancias&squadId=SQ1", draft.getValue().link());
        assertNotNull(p.getUltimoEnvioEm());
        assertEquals(at(9, 0, 0).toLocalDate(), p.getUltimoDiaProcessado());
    }

    @Test
    @DisplayName("Não repete no mesmo dia, não envia antes da hora, nem no fim de semana")
    void naoRepete() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        assertEquals(0, service.rodar(at(9, 7, 59)));
        assertEquals(0, service.rodar(at(12, 8, 30)));
        assertEquals(1, service.rodar(at(9, 8, 0)));
        assertEquals(0, service.rodar(at(9, 8, 5)));
        verify(notificationService, times(1)).notifyUsers(any(), any(), any());
    }

    @Test
    @DisplayName("Semanal só nos dias escolhidos")
    void semanal() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "SEMANAL", "1,5", "08:00", "SEM_ESTIMATIVA"); // seg e sex
        assertFalse(DiscrepanciaAvisoPessoalService.isDevido(p, at(9, 9, 0)));  // quarta
        assertTrue(DiscrepanciaAvisoPessoalService.isDevido(p, at(11, 9, 0)));  // sexta
    }

    @Test
    @DisplayName("Dev sem discrepâncias: nada enviado, janela fechada")
    void semDiscrepancias() {
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "PARADO_ALEM_DO_NORMAL");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        service.rodar(at(9, 8, 0));
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        assertEquals(at(9, 0, 0).toLocalDate(), p.getUltimoDiaProcessado());
        assertNull(p.getUltimoEnvioEm());
    }

    @Test
    @DisplayName("Panorama da squad: só liderança recebe; leva todos os itens, não só os da pessoa")
    void panorama() {
        DiscrepanciaAvisoPessoal p = pref("lider", "SQUAD", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA,SEM_RESPONSAVEL");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        service.rodar(at(9, 8, 0));
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(any(), draft.capture(), any());
        assertTrue(draft.getValue().text().startsWith("4 discrepância(s) na sprint"), draft.getValue().text());
    }

    @Test
    @DisplayName("Perdeu a liderança: panorama não é enviado")
    void perdeuLideranca() {
        DiscrepanciaAvisoPessoal p = pref("dev", "SQUAD", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenReturn(resultado());
        service.rodar(at(9, 8, 0));
        verify(notificationService, never()).notifyUsers(any(), any(), any());
    }

    @Test
    @DisplayName("Saiu da squad: não avisa mais, sem erro")
    void saiuDaSquad() {
        when(accessService.hasMembershipLink("dev", SQ)).thenReturn(false);
        DiscrepanciaAvisoPessoal p = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(p));
        service.rodar(at(9, 8, 0));
        verify(notificationService, never()).notifyUsers(any(), any(), any());
        verify(discrepanciasService, never()).resumoParaAviso(any(), any());
    }

    @Test
    @DisplayName("Falha em uma pessoa não derruba as outras")
    void falhaIsolada() {
        DiscrepanciaAvisoPessoal a = pref("dev", "MEUS", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        DiscrepanciaAvisoPessoal b = pref("lider", "SQUAD", "DIARIA", "1,2,3,4,5", "08:00", "SEM_ESTIMATIVA");
        when(repository.findByAtivoTrue()).thenReturn(List.of(a, b));
        when(discrepanciasService.resumoParaAviso(any(), any())).thenThrow(new IllegalStateException("x")).thenReturn(resultado());
        assertEquals(1, service.rodar(at(9, 8, 0)));
        assertNotNull(b.getUltimoEnvioEm());
    }
}
