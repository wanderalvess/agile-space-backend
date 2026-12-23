package com.agilespace.backend.service;

import com.agilespace.backend.domain.PersonalAlert;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.repository.PersonalAlertRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.repository.SquadWorklogSyncRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("PersonalAlertService - ligar, validar e rodar")
class PersonalAlertServiceFlowTest {

    PersonalAlertRepository repo = mock(PersonalAlertRepository.class);
    UserRepository users = mock(UserRepository.class);
    SquadMemberRepository members = mock(SquadMemberRepository.class);
    NotificationService notifications = mock(NotificationService.class);
    UserChatService chat = mock(UserChatService.class);
    SquadService squads = mock(SquadService.class);
    PersonalAlertService service;
    MeuTrabalhoService meuTrabalho = mock(MeuTrabalhoService.class);
    SquadCalendarService calendar;

    @BeforeEach
    void setUp() {
        calendar = mock(SquadCalendarService.class);
        org.mockito.Mockito.lenient().when(calendar.forSquad(any(), any(), any())).thenReturn(SquadCalendarService.Calendar.empty());
        service = new PersonalAlertService(repo, users, members, squads, calendar,
                mock(SquadWorklogDayRepository.class), mock(SquadWorklogSyncRepository.class), notifications, chat, meuTrabalho);
        when(repo.findByUserIdAndTipo(any(), any())).thenReturn(Optional.empty());
        when(repo.save(any(PersonalAlert.class))).thenAnswer(i -> i.getArgument(0));
        when(users.findById(any())).thenReturn(Optional.empty());
        when(members.findByClaimedByUid(any())).thenReturn(List.of());
    }

    void comJira() {
        when(members.findByClaimedByUid("u")).thenReturn(List.of(SquadMember.builder().squadId("S").jiraAccountId("acc").build()));
    }

    @Test
    @DisplayName("listar devolve os três avisos desligados, com os padrões")
    void listar() {
        var l = service.listar("u");
        assertEquals(List.of("LEMBRETE_HORAS", "MEUS_PARADOS", "RESUMO_SEMANAL"), l.stream().map(a -> a.tipo()).toList());
        assertTrue(l.stream().noneMatch(a -> a.ativo()));
        assertFalse(l.get(0).contaJiraCadastrada());
    }

    @Test
    @DisplayName("ligar sem conta do Jira cadastrada é recusado (409)")
    void semJira() {
        var e = assertThrows(ResponseStatusException.class, () -> service.salvar("u", "LEMBRETE_HORAS", new PersonalAlertService.Request(true, null, null, null)));
        assertEquals(409, e.getStatusCode().value());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("valida horário, dia da semana e limite de dias; tipo desconhecido é 404")
    void validacoes() {
        comJira();
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.salvar("u", "LEMBRETE_HORAS", new PersonalAlertService.Request(true, "9h30", null, null))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.salvar("u", "RESUMO_SEMANAL", new PersonalAlertService.Request(true, null, 7, null))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.salvar("u", "MEUS_PARADOS", new PersonalAlertService.Request(true, null, null, 0))).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.salvar("u", "OUTRO", new PersonalAlertService.Request(true, null, null, null))).getStatusCode().value());
    }

    @Test
    @DisplayName("salvar guarda só o que o tipo usa: parados o limite, resumo o dia")
    void salvaSoOQueOTipoUsa() {
        comJira();
        var p = service.salvar("u", "MEUS_PARADOS", new PersonalAlertService.Request(true, "08:15", 2, 5));
        assertTrue(p.ativo());
        assertEquals("08:15", p.hora());
        assertEquals(5, p.limiteDias());
        assertEquals(null, p.diaSemana());
        var r = service.salvar("u", "RESUMO_SEMANAL", new PersonalAlertService.Request(true, null, 4, 9));
        assertEquals(4, r.diaSemana());
        assertEquals(null, r.limiteDias());
        assertEquals("16:00", r.hora());
    }

    @Test
    @DisplayName("sem conta do Jira na hora de rodar: fecha o dia sem enviar nem repetir")
    void rodarSemJira() {
        PersonalAlert p = PersonalAlertService.padrao("u", "LEMBRETE_HORAS");
        p.setAtivo(true);
        when(repo.findByAtivoTrue()).thenReturn(List.of(p));
        ZonedDateTime now = ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(9, 31), PersonalAlertService.ZONE);
        assertEquals(1, service.rodar(now));
        assertEquals(LocalDate.of(2026, 12, 17), p.getUltimoDiaProcessado());
        assertTrue(p.getUltimoResultado().contains("Conta do Jira não cadastrada"));
        verify(notifications, never()).notifyUsers(any(), any(), any());
        assertEquals(0, service.rodar(now));
    }

    PersonalAlert ligado(String tipo) {
        PersonalAlert p = PersonalAlertService.padrao("u", tipo);
        p.setAtivo(true);
        p.setId(7L);
        return p;
    }

    @Test
    @DisplayName("lembrete de horas lê as horas da pessoa no Jira, com o token dela: 0 h avisa, com horas não avisa")
    void lembreteLeJiraAoVivo() {
        comJira();
        PersonalAlert p = ligado("LEMBRETE_HORAS");
        when(repo.findByAtivoTrue()).thenReturn(List.of(p));
        when(repo.findById(7L)).thenReturn(Optional.of(p));
        when(notifications.notifyUsers(any(), any(), any())).thenReturn(java.util.Set.of("u"));
        when(meuTrabalho.listar("u", LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 16)))
                .thenReturn(new MeuTrabalhoService.Resultado("2026-12-16", "2026-12-16", 0.0, false, "", List.of()));
        service.rodar(ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(9, 31), PersonalAlertService.ZONE));
        verify(notifications).notifyUsers(any(), any(), any());

        PersonalAlert q = ligado("LEMBRETE_HORAS");
        when(repo.findByAtivoTrue()).thenReturn(List.of(q));
        when(repo.findById(7L)).thenReturn(Optional.of(q));
        when(meuTrabalho.listar("u", LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 17)))
                .thenReturn(new MeuTrabalhoService.Resultado("2026-12-17", "2026-12-17", 6.5, false, "", List.of()));
        service.rodar(ZonedDateTime.of(LocalDate.of(2026, 12, 18), LocalTime.of(9, 31), PersonalAlertService.ZONE));
        verify(notifications, org.mockito.Mockito.times(1)).notifyUsers(any(), any(), any());
        assertTrue(q.getUltimoResultado().startsWith("Nada a avisar"));
    }

    @Test
    @DisplayName("sem token ou com o Jira fora, o lembrete de horas não afirma 0 h")
    void lembreteSemJiraNaoEnvia() {
        comJira();
        PersonalAlert p = ligado("LEMBRETE_HORAS");
        when(repo.findByAtivoTrue()).thenReturn(List.of(p));
        when(meuTrabalho.listar(any(), any(), any())).thenThrow(new RuntimeException("sem token"));
        service.rodar(ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(9, 31), PersonalAlertService.ZONE));
        verify(notifications, never()).notifyUsers(any(), any(), any());
    }

    @Test
    @DisplayName("fechar o dia grava sobre a linha relida: um 'desligar' feito no meio da rodada não é desfeito")
    void fecharReleLinha() {
        PersonalAlert carregado = ligado("MEUS_PARADOS");
        PersonalAlert atual = ligado("MEUS_PARADOS");
        atual.setAtivo(false);
        when(repo.findByAtivoTrue()).thenReturn(List.of(carregado));
        when(repo.findById(7L)).thenReturn(Optional.of(atual));
        service.rodar(ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(9, 31), PersonalAlertService.ZONE));
        org.mockito.ArgumentCaptor<PersonalAlert> salvo = org.mockito.ArgumentCaptor.forClass(PersonalAlert.class);
        verify(repo).save(salvo.capture());
        assertFalse(salvo.getValue().isAtivo());
        assertEquals(LocalDate.of(2026, 12, 17), salvo.getValue().getUltimoDiaProcessado());
    }

    @Test
    @DisplayName("depois de processado hoje, o próximo envio é amanhã mesmo que o horário mude para mais tarde")
    void proximoEnvioDepoisDeProcessado() {
        PersonalAlert p = ligado("LEMBRETE_HORAS");
        p.setUltimoDiaProcessado(LocalDate.of(2026, 12, 17));
        p.setHora("15:00");
        String prox = PersonalAlertService.proximoEnvio(p, ZonedDateTime.of(LocalDate.of(2026, 12, 17), LocalTime.of(10, 0), PersonalAlertService.ZONE));
        assertTrue(prox.startsWith("2026-12-18"), prox);
    }

    @Test
    @DisplayName("resumo da semana: duas linhas da pessoa na mesma squad não contam os itens em dobro")
    void resumoNaoDuplica() {
        when(members.findByClaimedByUid("u")).thenReturn(List.of(
                SquadMember.builder().squadId("S").jiraAccountId("acc").build(),
                SquadMember.builder().squadId("S").jiraAccountId("outra").build()));
        var squad = new com.agilespace.backend.domain.Squad();
        squad.setActiveSprintId("10");
        when(squads.getSquad("S")).thenReturn(Optional.of(squad));
        var item = new com.agilespace.backend.domain.SquadIssueSnapshot();
        item.setAssigneeId("acc");
        item.setStatusCategory("done");
        when(squads.getIssues("S", "10")).thenReturn(List.of(item));
        when(calendar.sprintDates(any())).thenReturn(Optional.empty());
        when(notifications.notifyUsers(any(), any(), any())).thenReturn(java.util.Set.of("u"));

        service.testar("u", "RESUMO_SEMANAL");

        verify(squads, org.mockito.Mockito.times(1)).getIssues("S", "10");
    }

    @Test
    @DisplayName("conta desativada não recebe aviso nem consulta o Jira")
    void contaDesativada() {
        comJira();
        when(users.findById("u")).thenReturn(Optional.of(com.agilespace.backend.domain.User.builder().id("u").active(false).build()));
        PersonalAlert p = PersonalAlert.builder().userId("u").tipo("LEMBRETE_HORAS").ativo(true).hora("09:00").build();

        service.processar(p, ZonedDateTime.now());

        assertEquals("Conta desativada: nada enviado.", p.getUltimoResultado());
        verify(notifications, never()).notifyUsers(any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(meuTrabalho);
    }
}
