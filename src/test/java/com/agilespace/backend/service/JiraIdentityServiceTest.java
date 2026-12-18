package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@DisplayName("JiraIdentityService - uma regra só para a conta do Jira da pessoa em cada squad")
class JiraIdentityServiceTest {

    @Mock SquadMemberRepository members;
    @Mock UserRepository users;
    JiraIdentityService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new JiraIdentityService(members, users);
        when(members.findByClaimedByUid(any())).thenReturn(List.of());
        when(members.findByUserIdentifier(any())).thenReturn(List.of());
        when(users.findById(any())).thenReturn(Optional.empty());
    }

    private static User user(String id, String jira) {
        User u = new User();
        u.setId(id);
        u.setJiraAccountId(jira);
        return u;
    }

    @Test
    @DisplayName("A vaga reivindicada na squad vale, mesmo sem conta do Jira no cadastro da pessoa")
    void claimedRow() {
        when(members.findByClaimedByUid("ana")).thenReturn(List.of(
                SquadMember.builder().squadId("SQ1").jiraAccountId(" acc-ana ").claimedByUid("ana").build(),
                SquadMember.builder().squadId("SQ2").jiraAccountId(null).claimedByUid("ana").build()));
        when(users.findById("ana")).thenReturn(Optional.of(user("ana", null)));

        assertEquals("acc-ana", service.contaNaSquad("ana", "SQ1"));
        assertEquals("acc-ana", service.contaNaSquad("ana", "sq1")); // sem caixa
        assertNull(service.contaNaSquad("ana", "SQ2")); // linha reivindicada sem conta do Jira
        assertNull(service.contaNaSquad("ana", "SQ3"));
    }

    @Test
    @DisplayName("Sem vaga reivindicada, vale users.jira_account_id quando bate com uma linha do time daquela squad")
    void fallbackToUserAccount() {
        when(users.findById("bia")).thenReturn(Optional.of(user("bia", "acc-bia")));
        when(members.findByUserIdentifier("acc-bia")).thenReturn(List.of(
                SquadMember.builder().squadId("SQ1").jiraAccountId("ACC-BIA").build(),
                SquadMember.builder().squadId("SQ9").jiraAccountId("outra").displayName("acc-bia").build())); // nome nunca conta

        assertEquals("ACC-BIA", service.contaNaSquad("bia", "SQ1"));
        assertNull(service.contaNaSquad("bia", "SQ9"));
        assertNull(service.contaNaSquad("bia", "SQ2")); // a conta não está no time desta squad
    }

    @Test
    @DisplayName("A vaga reivindicada tem precedência sobre a conta do cadastro")
    void claimedWins() {
        when(members.findByClaimedByUid("caio")).thenReturn(List.of(SquadMember.builder().squadId("SQ1").jiraAccountId("da-vaga").build()));
        when(users.findById("caio")).thenReturn(Optional.of(user("caio", "do-cadastro")));
        when(members.findByUserIdentifier("do-cadastro")).thenReturn(List.of(SquadMember.builder().squadId("SQ1").jiraAccountId("do-cadastro").build()));

        assertEquals("da-vaga", service.contaNaSquad("caio", "SQ1"));
    }

    @Test
    @DisplayName("Nada reconhecido: null (o chamador responde 409 ou diz que a conta não é reconhecida)")
    void none() {
        when(users.findById("dan")).thenReturn(Optional.of(user("dan", " ")));
        assertNull(service.contaNaSquad("dan", "SQ1"));
        assertNull(service.contaNaSquad(null, "SQ1"));
        assertNull(service.contaNaSquad("dan", null));
        assertTrue(service.linhasDaPessoa("dan").isEmpty());
    }
}
