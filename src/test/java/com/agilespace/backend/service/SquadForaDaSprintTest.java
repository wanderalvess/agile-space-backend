package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.repository.SquadMemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Capacidade 0 = fora desta sprint")
class SquadForaDaSprintTest {

    static SquadMember m(String acc, Double cap) {
        return SquadMember.builder().squadId("S").jiraAccountId(acc).displayName(acc).role("Developer").capacityHoursPerDay(cap).build();
    }

    @Test
    @DisplayName("só capacidade gravada 0 conta como fora; sem capacidade usa o padrão da squad")
    void regra() {
        assertTrue(SquadCockpitService.foraDaSprint(m("a", 0.0)));
        assertFalse(SquadCockpitService.foraDaSprint(m("a", null)));
        assertFalse(SquadCockpitService.foraDaSprint(m("a", 6.0)));
    }

    @Test
    @DisplayName("fica fora das horas da sprint ativa, mas entra na próxima sprint")
    void roster() {
        SquadMemberRepository repo = mock(SquadMemberRepository.class);
        when(repo.findBySquadIdOrderByDisplayNameAsc("S")).thenReturn(List.of(m("ana", 6.0), m("charly", 0.0), m("gabi", null)));
        SquadCockpitService svc = new SquadCockpitService(null, null, null, null, null, repo, null, null);
        assertEquals(List.of("ana", "gabi"), svc.hoursRoster("S").stream().map(SquadMember::getJiraAccountId).toList());
        assertEquals(3, svc.hoursRoster("S", true).size());
    }
}
