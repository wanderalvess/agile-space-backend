package com.agilespace.backend.service;

import com.agilespace.backend.domain.AcompanhamentoDesignee;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AcompanhamentoDesigneeRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoDesigneeService - liderança libera o Acompanhamento para outras pessoas, só para ver")
class AcompanhamentoDesigneeServiceTest {

    @Mock AcompanhamentoDesigneeRepository repository;
    @Mock UserRepository userRepository;
    @Mock SquadMemberRepository squadMemberRepository;
    @Mock SquadRepository squadRepository;
    @Mock SquadHoursService squadHoursService;
    @Mock NotificationService notificationService;
    @Mock MembershipService membershipService;
    AcompanhamentoDesigneeService service;
    Squad squad;
    User lia;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new AcompanhamentoDesigneeService(repository, userRepository, squadMemberRepository, squadRepository, squadHoursService, notificationService,
                membershipService);
        squad = Squad.builder().id("SQ1").name("Missão").jiraProjectKey("DDWMISSI").build();
        lia = user("lia", "Lia Líder", "lia@x.com");
        when(userRepository.findById("lia")).thenReturn(Optional.of(lia));
        when(squadHoursService.leadershipUserIds(squad)).thenReturn(Set.of("lia"));
        when(repository.findBySquadId("SQ1")).thenReturn(new ArrayList<>());
        when(repository.findBySquadIdAndUserId(any(), any())).thenReturn(Optional.empty());
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of());
    }

    private static User user(String id, String name, String email) {
        User u = new User();
        u.setId(id);
        u.setName(name);
        u.setEmail(email);
        u.setActive(true);
        return u;
    }

    @Test
    @DisplayName("Designa uma pessoa da squad: grava quem liberou e avisa a pessoa no sino, dizendo que é só para ver")
    void addByUserId() {
        User caio = user("caio", "Caio Rocha", "caio@x.com");
        when(userRepository.findById("caio")).thenReturn(Optional.of(caio));

        service.add(squad, "caio", null, lia);

        ArgumentCaptor<AcompanhamentoDesignee> saved = ArgumentCaptor.forClass(AcompanhamentoDesignee.class);
        verify(repository).save(saved.capture());
        assertEquals("SQ1", saved.getValue().getSquadId());
        assertEquals("caio", saved.getValue().getUserId());
        assertEquals("lia", saved.getValue().getGrantedBy());
        ArgumentCaptor<NotificationService.Draft> draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(notificationService).notifyUsers(eq(Set.of("caio")), draft.capture(), any());
        assertTrue(draft.getValue().text().contains("Lia Líder liberou"), draft.getValue().text());
        assertTrue(draft.getValue().text().contains("É só para ver"), draft.getValue().text());
        assertEquals("/acompanhamento?squadId=SQ1", draft.getValue().link());
    }

    @Test
    @DisplayName("Designa de fora da squad pelo e-mail exato de uma conta do portal, aceitando maiúsculas")
    void addByEmail() {
        User dir = user("dir", "Diretora", "diretora@x.com");
        when(userRepository.findByEmail("Diretora@X.com")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("diretora@x.com")).thenReturn(Optional.of(dir));

        service.add(squad, null, " Diretora@X.com ", lia);

        verify(repository).save(argThat(d -> d.getUserId().equals("dir")));
    }

    @Test
    @DisplayName("Sem pessoa, ou com pessoa que não existe ou está inativa, é recusado com o motivo")
    void addRejectsUnknown() {
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.add(squad, null, null, lia)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.add(squad, "ninguem", null, lia)).getStatusCode().value());
        User off = user("off", "Inativo", "off@x.com");
        off.setActive(false);
        when(userRepository.findById("off")).thenReturn(Optional.of(off));
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.add(squad, "off", null, lia)).getStatusCode().value());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Quem já lidera a squad não é designado")
    void leaderCannotBeDesignated() {
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.add(squad, "lia", null, lia)).getStatusCode().value());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Designar de novo a mesma pessoa não grava nem avisa outra vez")
    void addIsIdempotent() {
        User caio = user("caio", "Caio Rocha", "caio@x.com");
        when(userRepository.findById("caio")).thenReturn(Optional.of(caio));
        when(repository.findBySquadIdAndUserId("SQ1", "caio")).thenReturn(Optional.of(AcompanhamentoDesignee.builder().squadId("SQ1").userId("caio").grantedBy("lia").grantedAt(LocalDateTime.now()).build()));

        service.add(squad, "caio", null, lia);

        verify(repository, never()).save(any());
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("Cada squad tem um limite de designados")
    void limitPerSquad() {
        User caio = user("caio", "Caio Rocha", "caio@x.com");
        when(userRepository.findById("caio")).thenReturn(Optional.of(caio));
        List<AcompanhamentoDesignee> full = new ArrayList<>();
        for (int i = 0; i < AcompanhamentoDesigneeService.MAX_PER_SQUAD; i++) full.add(AcompanhamentoDesignee.builder().userId("u" + i).build());
        when(repository.findBySquadId("SQ1")).thenReturn(full);

        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.add(squad, "caio", null, lia)).getStatusCode().value());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("A vista da squad lista os designados e, como candidatos, quem da squad tem conta e ainda não lidera nem foi designado")
    void viewListsDesigneesAndCandidates() {
        AcompanhamentoDesignee d = AcompanhamentoDesignee.builder().squadId("SQ1").userId("bia").grantedBy("lia").grantedAt(LocalDateTime.of(2026, 12, 14, 9, 0)).build();
        when(repository.findBySquadId("SQ1")).thenReturn(List.of(d));
        when(userRepository.findById("bia")).thenReturn(Optional.of(user("bia", "Bia Alves", "bia@x.com")));
        when(userRepository.findById("caio")).thenReturn(Optional.of(user("caio", "Caio Rocha", "caio@x.com")));
        when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(
                SquadMember.builder().jiraAccountId("a").displayName("Bia Alves").claimedByUid("bia").build(),   // já designada
                SquadMember.builder().jiraAccountId("b").displayName("Lia Líder").claimedByUid("lia").build(),   // lidera
                SquadMember.builder().jiraAccountId("c").displayName("Caio Rocha").claimedByUid("caio").build(), // candidato
                SquadMember.builder().jiraAccountId("d").displayName("Sem Conta").claimedByUid(null).build()));  // sem conta no portal

        var view = service.view(squad);

        assertEquals(1, view.designees().size());
        assertEquals("Bia Alves", view.designees().get(0).name());
        assertEquals("Lia Líder", view.designees().get(0).grantedByName());
        assertEquals(List.of("caio"), view.candidates().stream().map(AcompanhamentoDesigneeService.Person::userId).toList());
        assertTrue(view.designees().get(0).outsideSquad()); // sem vínculo na squad (o mock não devolve vínculo)
    }

    @Test
    @DisplayName("outsideSquad: falso para quem tem vínculo na squad, verdadeiro para quem foi liberado de fora")
    void outsideSquadFlag() {
        User bia = user("bia", "Bia Alves", "bia@x.com");
        User dir = user("dir", "Diretora", "dir@x.com");
        when(repository.findBySquadId("SQ1")).thenReturn(List.of(
                AcompanhamentoDesignee.builder().squadId("SQ1").userId("bia").grantedBy("lia").grantedAt(LocalDateTime.of(2026, 12, 14, 9, 0)).build(),
                AcompanhamentoDesignee.builder().squadId("SQ1").userId("dir").grantedBy("lia").grantedAt(LocalDateTime.of(2026, 12, 14, 9, 0)).build(),
                AcompanhamentoDesignee.builder().squadId("SQ1").userId("sumiu").grantedBy("lia").grantedAt(LocalDateTime.of(2026, 12, 14, 9, 0)).build()));
        when(userRepository.findById("bia")).thenReturn(Optional.of(bia));
        when(userRepository.findById("dir")).thenReturn(Optional.of(dir));
        when(userRepository.findById("sumiu")).thenReturn(Optional.empty());
        when(membershipService.membershipIn(bia, "SQ1")).thenReturn(new com.agilespace.backend.dto.MembershipDto(
                "SQ1", "Missão", null, null, "Dev", "DEV", false, true, "SQUAD", "MANUAL", List.of()));

        var view = service.view(squad);

        java.util.Map<String, Boolean> fora = new java.util.HashMap<>();
        view.designees().forEach(d -> fora.put(d.userId(), d.outsideSquad()));
        assertFalse(fora.get("bia"));
        assertTrue(fora.get("dir"));
        assertTrue(fora.get("sumiu"));
    }

    @Test
    @DisplayName("Remover tira o acesso; remover quem não está na lista não dá erro")
    void remove() {
        AcompanhamentoDesignee d = AcompanhamentoDesignee.builder().squadId("SQ1").userId("caio").grantedBy("lia").build();
        when(repository.findBySquadIdAndUserId("SQ1", "caio")).thenReturn(Optional.of(d));

        service.remove(squad, "caio");
        service.remove(squad, "outro");

        verify(repository, times(1)).delete(d);
    }

    @Test
    @DisplayName("As squads de uma pessoa designada, com quem liberou")
    void accessOf() {
        when(repository.findByUserId("caio")).thenReturn(List.of(AcompanhamentoDesignee.builder().squadId("SQ1").userId("caio").grantedBy("lia").build()));
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(squad));

        var access = service.accessOf("caio");

        assertEquals(1, access.size());
        assertEquals("DDWMISSI", access.get(0).key());
        assertEquals("Lia Líder", access.get(0).grantedByName());
        assertEquals(Set.of("SQ1"), service.squadIdsOf("caio"));
    }
}
