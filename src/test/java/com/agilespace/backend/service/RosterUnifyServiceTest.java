package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("Unificar duas linhas do Time e visão do membro")
class RosterUnifyServiceTest {

    private SquadMemberRepository members;
    private ProjectMemberRoleRepository roles;
    private RosterMergeService merge;
    private AuditLogRepository audit;
    private RosterUnifyService service;
    private final User lead = User.builder().id("u1").email("lead@x.com").role("MEMBER").build();

    private static SquadMember m(String id, String name, String email, String role, Double cap, String uid) {
        return SquadMember.builder().dbId("SQ_" + id).squadId("SQ").jiraAccountId(id).displayName(name).email(email)
                .role(role).capacityHoursPerDay(cap).claimedByUid(uid).overrideType("SYSTEM").build();
    }

    @BeforeEach
    void setUp() {
        members = mock(SquadMemberRepository.class);
        roles = mock(ProjectMemberRoleRepository.class);
        merge = mock(RosterMergeService.class);
        audit = mock(AuditLogRepository.class);
        service = new RosterUnifyService(members, roles, merge, audit);
        when(members.save(any())).thenAnswer(i -> i.getArgument(0));
        when(merge.merge(any(), any())).thenAnswer(i -> i.getArgument(0));
    }

    private void stub(SquadMember... ms) {
        for (SquadMember x : ms) when(members.findBySquadIdAndJiraAccountId("SQ", x.getJiraAccountId())).thenReturn(Optional.of(x));
    }

    @Test
    @DisplayName("mesma conta (sem caixa) ou mesmo e-mail casam; só o nome nunca")
    void identity() {
        assertTrue(PersonIdentity.sameAccountOrEmail(m("Ana.Silva", "A", null, null, null, null), m("ana.silva ", "B", null, null, null, null)));
        assertTrue(PersonIdentity.sameAccountOrEmail(m("x1", "A", "A@x.com", null, null, null), m("x2", "B", " a@X.com", null, null, null)));
        assertFalse(PersonIdentity.sameAccountOrEmail(m("x1", "Ana Silva", null, null, null, null), m("x2", "Ana Silva", null, null, null, null)));
    }

    @Test
    @DisplayName("nomes iguais sem conta nem e-mail em comum: recusa (409) e nada é fundido")
    void refusesByName() {
        SquadMember a = m("x1", "Ana Silva", "a@x.com", "Developer", 6.0, null);
        SquadMember b = m("x2", "Ana Silva", "b@x.com", "QA", 6.0, null);
        stub(a, b);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.unify("SQ", lead, new RosterUnifyService.Request("x1", "x2", null)));
        assertEquals(409, ex.getStatusCode().value());
        verify(merge, never()).merge(any(), any());
    }

    @Test
    @DisplayName("usa as escolhas (papel e horas da que sai), move o vínculo de acesso e grava quem unificou")
    void unifies() {
        SquadMember keep = m("ana", "Ana", "ana@x.com", "Developer", 6.0, null);
        SquadMember drop = m("ANA", "Ana S.", "ana@x.com", "Tech Lead", 4.0, "uid-9");
        drop.setOverrideType("MANUAL_OVERRIDE");
        stub(keep, drop);
        ProjectMemberRole row = ProjectMemberRole.builder().id("r1").projectId("SQ").jiraAccountId("ANA").roleKey("TECH_LEAD").build();
        when(roles.findByProjectId("SQ")).thenReturn(List.of(row));

        SquadMember out = service.unify("SQ", lead, new RosterUnifyService.Request("ana", "ANA",
                new RosterUnifyService.Choices("drop", "drop", "drop", "keep")));

        assertEquals("Tech Lead", out.getRole());
        assertEquals(4.0, out.getCapacityHoursPerDay());
        assertEquals("MANUAL_OVERRIDE", out.getOverrideType());
        assertEquals("uid-9", out.getClaimedByUid());
        assertEquals("ana", row.getJiraAccountId());
        verify(roles).saveAll(any());
        ArgumentCaptor<AuditLog> log = ArgumentCaptor.forClass(AuditLog.class);
        verify(audit).save(log.capture());
        assertEquals("SQUAD_TEAM_MEMBERS_UNIFIED", log.getValue().getAction());
        assertEquals("lead@x.com", log.getValue().getPerformedBy());
    }

    @Test
    @DisplayName("quem não lidera recebe só nome e papel, com código opaco no lugar da conta; a própria linha segue inteira")
    void memberView() {
        SquadMember other = m("JIRAUSER9", "Bia", "bia@x.com", "QA", 5.0, "u-b");
        SquadMember mine = m("me", "Eu", "eu@x.com", "Developer", 7.0, "u-me");
        List<SquadMember> out = RosterMemberView.forMember(List.of(other, mine), "SQ", "u-me", "eu@x.com");
        SquadMember o = out.get(0);
        assertEquals("Bia", o.getDisplayName());
        assertEquals("QA", o.getRole());
        assertNull(o.getEmail());
        assertNull(o.getCapacityHoursPerDay());
        assertNull(o.getClaimedByUid());
        assertNull(o.getCalibrationNotes());
        assertTrue(o.getJiraAccountId().startsWith("m-"));
        assertFalse(o.getJiraAccountId().contains("JIRAUSER"));
        assertEquals(7.0, out.get(1).getCapacityHoursPerDay());
    }
}
