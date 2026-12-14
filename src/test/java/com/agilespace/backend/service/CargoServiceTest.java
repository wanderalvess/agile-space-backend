package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CargoServiceTest {

    private ProjectMemberRoleRepository pmr;
    private UserRepository users;
    private AuditLogRepository audit;
    private CargoService service;

    @BeforeEach
    void setUp() {
        pmr = mock(ProjectMemberRoleRepository.class);
        users = mock(UserRepository.class);
        audit = mock(AuditLogRepository.class);
        when(pmr.findByUserId(any())).thenReturn(List.of());
        when(pmr.findByEmailIgnoreCase(any())).thenReturn(List.of());
        when(pmr.findByJiraAccountId(any())).thenReturn(List.of());
        service = new CargoService(pmr, users, audit);
    }

    private static ProjectMemberRole row(String project, String role, boolean lead, String userId) {
        return ProjectMemberRole.builder().id(project + role).projectId(project).roleName(role)
                .roleKey(role.toUpperCase().replace(' ', '_')).isLeadership(lead).userId(userId)
                .updatedAt(LocalDateTime.now()).build();
    }

    @Test
    @DisplayName("Cargo = papel mais alto entre as squads, com o nome canônico")
    void highestRoleAcrossSquads() {
        User u = User.builder().id("u1").jobTitle("Qualquer").build();
        when(pmr.findByUserId("u1")).thenReturn(List.of(row("A", "Developer", false, "u1"), row("B", "Tech Lead", true, "u1")));
        assertEquals("Tech Lead", service.cargoOf(u));

        when(pmr.findByUserId("u1")).thenReturn(List.of(row("A", "Developer", false, "u1")));
        assertEquals(CargoNames.DESENVOLVEDOR, service.cargoOf(u));
    }

    @Test
    @DisplayName("Sem papel em nenhuma squad: mantém o cargo atual e não grava")
    void noRoleKeepsCurrent() {
        User u = User.builder().id("u2").jobTitle("Gerente").build();
        assertEquals("Gerente", service.cargoOf(u));
        assertFalse(service.recompute(u));
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("\"Sem papel definido\" não é cargo: mantém o atual, e perde para qualquer papel de verdade")
    void semPapelIsNotACargo() {
        User u = User.builder().id("u9").jobTitle("Gerente").build();
        when(pmr.findByUserId("u9")).thenReturn(List.of(row("A", "Sem papel definido", false, "u9")));
        assertEquals("Gerente", service.cargoOf(u));

        when(pmr.findByUserId("u9")).thenReturn(List.of(row("A", "Sem papel definido", false, "u9"), row("B", "QA", false, "u9")));
        assertEquals(CargoNames.QA, service.cargoOf(u));
    }

    @Test
    @DisplayName("Recalcular grava, audita e devolve true só quando muda")
    void recomputeSavesAndAudits() {
        User u = User.builder().id("u3").email("a@x.com").jobTitle("Tech Lead").build();
        when(pmr.findByEmailIgnoreCase("a@x.com")).thenReturn(List.of(row("A", "QA", false, null)));
        assertTrue(service.recompute(u));
        assertEquals(CargoNames.QA, u.getJobTitle());
        verify(users).save(u);
        verify(audit).save(any());
        assertFalse(service.recompute(u));
    }

    @Test
    @DisplayName("drainChanges conta todos os cargos trocados desde a última leitura e zera")
    void drainChangesCountsAllAndResets() {
        User a = User.builder().id("a").jobTitle("X").build();
        User b = User.builder().id("b").jobTitle("Y").build();
        when(pmr.findByUserId("a")).thenReturn(List.of(row("S", "QA", false, "a")));
        when(pmr.findByUserId("b")).thenReturn(List.of(row("S", "Tech Lead", true, "b")));
        service.recompute(a);
        service.recompute(b);
        service.recompute(a); // já está certo: não conta
        assertEquals(2, service.drainChanges());
        assertEquals(0, service.drainChanges());
    }

    @Test
    @DisplayName("Linha com o mesmo e-mail mas de outra conta não conta")
    void ignoresRowOfAnotherAccount() {
        User u = User.builder().id("u4").email("a@x.com").jobTitle("Gerente").build();
        when(pmr.findByEmailIgnoreCase("a@x.com")).thenReturn(List.of(row("A", "Agile Master", true, "outra-conta")));
        assertEquals("Gerente", service.cargoOf(u));
    }

    @Test
    @DisplayName("Recalcular a squad acha a conta pela linha (vínculo, e-mail ou Jira)")
    void recomputeSquadFindsUsers() {
        User u = User.builder().id("u5").jiraAccountId("acc-5").jobTitle(null).build();
        ProjectMemberRole r = row("A", "Product Owner", true, null);
        r.setJiraAccountId("acc-5");
        when(users.findByJiraAccountId("acc-5")).thenReturn(Optional.of(u));
        when(pmr.findByJiraAccountId("acc-5")).thenReturn(List.of(r));
        assertEquals(1, service.recomputeSquad(List.of(r, r)));
        assertEquals("Product Owner", u.getJobTitle());
    }
}
