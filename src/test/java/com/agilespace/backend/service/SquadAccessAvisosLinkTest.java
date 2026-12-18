package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("SquadAccessService - vínculo e liderança por vínculo usados pelos avisos (sem passe de ADMIN)")
class SquadAccessAvisosLinkTest {

    UserRepository users = mock(UserRepository.class);
    MembershipService membership = mock(MembershipService.class);
    SquadAccessService access;

    @BeforeEach
    void setup() {
        access = new SquadAccessService(users, mock(SquadService.class), mock(UserProjectResolverService.class), membership, mock(AuthzShadow.class));
        when(users.findById(any())).thenReturn(Optional.empty());
        for (String id : List.of("lider", "dev", "adm", "liderOutra")) {
            User u = new User();
            u.setId(id);
            if (id.equals("adm")) u.setRole("ADMIN");
            when(users.findById(id)).thenReturn(Optional.of(u));
        }
        when(membership.membershipIn(any(), any())).thenReturn(null);
        when(membership.membershipIn(argUser("lider"), eqSquad("SQ1"))).thenReturn(vinculo("SQ1", true));
        when(membership.membershipIn(argUser("dev"), eqSquad("SQ1"))).thenReturn(vinculo("SQ1", false));
        when(membership.membershipIn(argUser("liderOutra"), eqSquad("SQ2"))).thenReturn(vinculo("SQ2", true));
    }

    private static User argUser(String id) {
        return org.mockito.ArgumentMatchers.argThat(u -> u != null && id.equals(u.getId()));
    }

    private static String eqSquad(String s) {
        return org.mockito.ArgumentMatchers.eq(s);
    }

    private static MembershipDto vinculo(String squad, boolean leadership) {
        return new MembershipDto(squad, squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    @Test
    @DisplayName("hasMembershipLink: quem tem vínculo na squad; administrador sem vínculo e desconhecido não")
    void membershipLink() {
        assertTrue(access.hasMembershipLink("lider", "SQ1"));
        assertTrue(access.hasMembershipLink("dev", "SQ1"));
        assertFalse(access.hasMembershipLink("adm", "SQ1"));
        assertFalse(access.hasMembershipLink("liderOutra", "SQ1"));
        assertFalse(access.hasMembershipLink("ninguem", "SQ1"));
        assertFalse(access.hasMembershipLink(null, "SQ1"));
        assertFalse(access.hasMembershipLink("dev", " "));
    }

    @Test
    @DisplayName("hasLeadershipLink: só a liderança DESTA squad")
    void leadershipLink() {
        assertTrue(access.hasLeadershipLink("lider", "SQ1"));
        assertFalse(access.hasLeadershipLink("dev", "SQ1"));
        assertFalse(access.hasLeadershipLink("adm", "SQ1"));
        assertFalse(access.hasLeadershipLink("liderOutra", "SQ1"));
        assertTrue(access.hasLeadershipLink("liderOutra", "SQ2"));
    }
}
