package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMetricsRollup;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.JiraMemberCandidateDto;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.ProjectConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadMetricsRollupRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** O cargo (users.job_title) da administração vale de ponta a ponta; o Jira só preenche quem está sem cargo. */
@DisplayName("Cargo do Jira: sync não sobrescreve, claim preenche vazio, admin canonicaliza")
class CargoDoJiraFluxosTest {

    private UserRepository users;
    private AuditLogRepository audit;
    private CargoPreenchimento preenchimento;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        audit = mock(AuditLogRepository.class);
        when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        preenchimento = new CargoPreenchimento(users, audit);
    }

    // ---------- "Sou eu" (OnboardingService) ----------

    private OnboardingService onboarding(ProjectMemberRole row) {
        ProjectMemberRoleRepository pmr = mock(ProjectMemberRoleRepository.class);
        when(pmr.findById(row.getId())).thenReturn(Optional.of(row));
        when(pmr.findByProjectId("P1")).thenReturn(List.of(row));
        OnboardingService service = new OnboardingService(pmr, mock(ProjectConfigRepository.class),
                mock(SquadMemberRepository.class), users);
        ReflectionTestUtils.setField(service, "cargoPreenchimento", preenchimento);
        return service;
    }

    private ProjectMemberRole linha(String role, String source) {
        return ProjectMemberRole.builder().id("r1").projectId("P1").roleName(role).roleKey("X").email("ana@totvs.com.br")
                .jiraAccountId("acc1").displayName("Ana").source(source).isLeadership(false).build();
    }

    @Test
    @DisplayName("claim preenche o cargo vazio com a role canônica da linha do Jira e audita")
    void claimPreencheVazio() {
        User ana = User.builder().id("u1").name("Ana").email("ana@totvs.com.br").role("MEMBER").build();
        onboarding(linha("Developer", null)).claim("r1", ana);

        assertEquals("Desenvolvedor(a)", ana.getJobTitle());
        assertEquals("MEMBER", ana.getRole());
        verify(audit).save(any(AuditLog.class));
    }

    @Test
    @DisplayName("claim não sobrescreve cargo existente nem usa linha de decisão humana (MANUAL/INVITE)")
    void claimNaoSobrescreve() {
        User comCargo = User.builder().id("u1").name("Ana").email("ana@totvs.com.br").jobTitle("Analista de QA").build();
        onboarding(linha("Developer", "JIRA")).claim("r1", comCargo);
        assertEquals("Analista de QA", comCargo.getJobTitle());

        User semCargo = User.builder().id("u2").name("Ana").email("ana@totvs.com.br").build();
        onboarding(linha("Developer", "MANUAL")).claim("r1", semCargo);
        assertNull(semCargo.getJobTitle());
        verify(audit, never()).save(any(AuditLog.class));
    }

    // ---------- edição pelo admin (UserService) ----------

    @Test
    @DisplayName("Fase 3: o cargo é calculado do papel; o que o admin mandar no corpo é ignorado e não audita")
    void adminCanonicaliza() throws Exception {
        UserService service = new UserService();
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "auditLogRepository", audit);
        User alvo = User.builder().id("m1").email("m@totvs.com.br").role("MEMBER").active(true).build();
        when(users.findById("m1")).thenReturn(Optional.of(alvo));
        ObjectMapper om = new ObjectMapper();

        alvo.setJobTitle("Tech Lead");
        service.saveUser(om.readValue("{\"id\":\"m1\",\"jobTitle\":\"Developer\"}", User.class), true, null);
        assertEquals("Tech Lead", alvo.getJobTitle());
        service.saveUser(om.readValue("{\"id\":\"m1\",\"jobTitle\":\"  \"}", User.class), true, null);
        assertEquals("Tech Lead", alvo.getJobTitle());
        verify(audit, never()).save(any(AuditLog.class));
    }
}
