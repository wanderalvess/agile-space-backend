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
    PersonalAlertService service;

    @BeforeEach
    void setUp() {
        service = new PersonalAlertService(repo, users, members, mock(SquadService.class), mock(SquadCalendarService.class),
                mock(SquadWorklogDayRepository.class), mock(SquadWorklogSyncRepository.class), notifications, chat);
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
}
