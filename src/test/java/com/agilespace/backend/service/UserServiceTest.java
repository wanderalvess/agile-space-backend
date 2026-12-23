package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.domain.UserTdnConfig;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.repository.UserTdnConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserService - Gestão de Usuários, Permissões e Configurações de Integração (Jira/TDN)")
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private UserJiraConfigRepository jiraConfigRepository;

    @Mock
    private UserTdnConfigRepository tdnConfigRepository;

    @Mock
    private MembershipService membershipService;

    @Mock
    private SquadMemberRepository squadMemberRepository;

    @InjectMocks
    private UserService service;

    private User sampleUser;

    @BeforeEach
    void setUp() {
        sampleUser = User.builder()
                .id("user-123")
                .name("Wanderson Alves")
                .email("wanderson@example.com")
                .role("MEMBER")
                .active(true)
                .build();
    }

    @Test
    @DisplayName("Nome vazio ou gigante é recusado (400); o válido é aparado")
    void nameIsValidated() {
        when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
        for (String bad : new String[]{"   ", "x".repeat(121)}) {
            var ex = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> service.saveUser(User.builder().id("user-123").name(bad).build(), false));
            assertEquals(400, ex.getStatusCode().value());
        }
        verify(userRepository, never()).save(any());
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        assertEquals("Ana Lima", service.saveUser(User.builder().id("user-123").name(" Ana Lima ").build(), false).getName());
    }

    @Nested
    @DisplayName("Consulta de Usuários")
    class GetUserTests {

        @Test
        @DisplayName("Deve retornar usuário existente quando ID for encontrado")
        void shouldReturnUserWhenExists() {
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));

            User result = service.getUser("user-123");

            assertNotNull(result);
            assertEquals("user-123", result.getId());
            assertEquals("Wanderson Alves", result.getName());
            verify(userRepository).findById("user-123");
        }

        @Test
        @DisplayName("Deve retornar null quando usuário não for encontrado")
        void shouldReturnNullWhenNotFound() {
            when(userRepository.findById("inexistente")).thenReturn(Optional.empty());

            User result = service.getUser("inexistente");

            assertNull(result);
        }
    }

    @Nested
    @DisplayName("Edição e Segurança de Papéis (Role Escalation Protection)")
    class SaveUserSecurityTests {

        @Test
        @DisplayName("Deve atualizar data de modificação e preservar papel MEMBER se o solicitante não for ADMIN")
        void shouldBlockRoleEscalationForNonAdminCaller() {
            User incoming = User.builder()
                    .id("user-123")
                    .name("Wanderson Alves Atualizado")
                    .role("ADMIN")
                    .build();

            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

            User saved = service.saveUser(incoming, false);

            assertEquals("MEMBER", saved.getRole(), "Papel não deve ser elevado para ADMIN por usuário comum");
            assertEquals("Wanderson Alves Atualizado", saved.getName());
            assertNotNull(saved.getUpdatedAt());
        }

        @Test
        @DisplayName("Deve permitir alteração de papel quando solicitada por um ADMIN")
        void shouldAllowRoleChangeByAdmin() {
            User incoming = User.builder()
                    .id("user-123")
                    .name("Wanderson Alves")
                    .build();
            incoming.setRole("ADMIN"); // como o Jackson faz: marca que o corpo trouxe o papel

            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

            User saved = service.saveUser(incoming, true);

            assertEquals("ADMIN", saved.getRole());
        }

        @Test
        @DisplayName("squadId enviado por cliente antigo é ignorado: sem erro, sem troca de squad (nem de default_project_id)")
        void shouldIgnoreSquadIdSentByOldClients() throws Exception {
            // Corpo como o do frontend antigo: squadId (inclusive de uma squad SEM vínculo) junto do nome.
            User incoming = new ObjectMapper().readValue(
                    "{\"id\":\"user-123\",\"name\":\"Novo Nome\",\"squadId\":\"SQUAD-ALHEIA\"}", User.class);
            assertNull(incoming.getActiveSquadId(), "squadId do corpo nem chega a entrar no objeto (somente leitura)");
            sampleUser.setDefaultProjectId("SQUAD-ATUAL");

            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            when(membershipService.activeProjectOf(sampleUser)).thenReturn("SQUAD-ATUAL");

            User saved = assertDoesNotThrow(() -> service.saveUser(incoming, false));

            assertEquals("Novo Nome", saved.getName());
            assertEquals("SQUAD-ATUAL", saved.getDefaultProjectId());
            assertEquals("SQUAD-ATUAL", saved.getActiveSquadId());
        }

        @Test
        @DisplayName("O squadId devolvido no JSON é a squad ativa VALIDADA contra os vínculos, não a coluna")
        void shouldExposeValidatedActiveSquadInResponse() throws Exception {
            sampleUser.setDefaultProjectId("SQUAD-SOLTA");
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(membershipService.activeProjectOf(sampleUser)).thenReturn("SQUAD-VINCULADA");

            User got = service.getUser("user-123");

            assertEquals("SQUAD-VINCULADA", got.getActiveSquadId());
            assertTrue(new ObjectMapper().writeValueAsString(got).contains("\"squadId\":\"SQUAD-VINCULADA\""));
        }

        @Test
        @DisplayName("Sem nenhum vínculo o squadId não aparece (null)")
        void shouldHaveNoSquadWithoutLinks() {
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(membershipService.activeProjectOf(sampleUser)).thenReturn(null);

            assertNull(service.getUser("user-123").getActiveSquadId());
        }

        @Test
        @DisplayName("Lista de usuários (ADMIN): squadId = preferência default_project_id, sem 3 consultas por pessoa")
        void shouldListUsersWithPreferenceOnly() {
            sampleUser.setDefaultProjectId("SQ1");
            User semSquad = User.builder().id("u2").email("u2@x.com").name("U2").build();
            when(userRepository.findAll()).thenReturn(List.of(sampleUser, semSquad));

            List<User> all = service.getAllUsers();

            assertEquals("SQ1", all.get(0).getActiveSquadId());
            assertNull(all.get(1).getActiveSquadId());
            verifyNoInteractions(membershipService);
        }

        @Test
        @DisplayName("GET /users/{uid}/squads vem dos vínculos diretos (pmr), não de claimed_by_uid; usa a linha do roster por Jira quando há")
        void shouldListSquadsFromMembershipsNotClaimedByUid() {
            sampleUser.setJiraAccountId("jira-1");
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            MembershipDto direct = new MembershipDto("SQ1", "Squad 1", "", "", "Developer", "DEVELOPER", false, true,
                    MembershipDto.SCOPE_SQUAD, null, List.of());
            MembershipDto direct2 = new MembershipDto("SQ2", "Squad 2", "", "", "QA", "QA", false, true,
                    MembershipDto.SCOPE_SQUAD, null, List.of());
            MembershipDto expanded = new MembershipDto("SQ9", "Squad 9", "", "", "Liderança Transversal da Tribo",
                    "TRIBE_LEADER_ACCESS", true, false, MembershipDto.SCOPE_TRIBE, null, List.of());
            when(membershipService.membershipsOf(sampleUser)).thenReturn(List.of(direct, direct2, expanded));
            // Linha do roster com papel antigo: a resposta mostra o papel do cadastro (o que libera o acesso).
            SquadMember rosterRow = SquadMember.builder().dbId("SQ1_jira-1").squadId("SQ1").jiraAccountId("jira-1")
                    .displayName("Linha do roster").role("SME").build();
            when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(rosterRow));
            when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ2")).thenReturn(List.of());

            List<SquadMember> out = service.getSquadsForUser("user-123");

            assertEquals(List.of("SQ1", "SQ2"), out.stream().map(SquadMember::getSquadId).toList(), "só os vínculos diretos");
            assertEquals("SQ1_jira-1", out.get(0).getDbId());
            assertEquals("Linha do roster", out.get(0).getDisplayName());
            assertEquals("Developer", out.get(0).getRole());
            assertNull(out.get(1).getDbId());
            assertEquals("QA", out.get(1).getRole());
            verify(squadMemberRepository, never()).findByClaimedByUid(any());
        }

        @Test
        @DisplayName("GET /users/{uid}/squads acha a linha de horas pelo e-mail quando a pessoa não tem conta do Jira")
        void shouldFindRosterRowByEmailWhenNoJiraAccount() {
            sampleUser.setJiraAccountId(null);
            sampleUser.setEmail("pessoa@empresa.com");
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            MembershipDto direct = new MembershipDto("SQ1", "Squad 1", "", "", "Tech Lead", "TECH_LEAD", true, true,
                    MembershipDto.SCOPE_SQUAD, null, List.of());
            when(membershipService.membershipsOf(sampleUser)).thenReturn(List.of(direct));
            SquadMember rosterRow = SquadMember.builder().dbId("SQ1_pessoa@empresa.com").squadId("SQ1")
                    .jiraAccountId("pessoa@empresa.com").email("pessoa@empresa.com").role("Developer").build();
            when(squadMemberRepository.findBySquadIdOrderByDisplayNameAsc("SQ1")).thenReturn(List.of(rosterRow));

            SquadMember out = service.getSquadsForUser("user-123").get(0);

            assertEquals("SQ1_pessoa@empresa.com", out.getDbId());
            assertEquals("pessoa@empresa.com", out.getJiraAccountId());
            assertEquals("Tech Lead", out.getRole());
        }

        @Test
        @DisplayName("Cargo (jobTitle) só é alterado por ADMIN")
        void shouldIgnoreJobTitleFromNonAdmin() {
            User incoming = User.builder().id("user-123").jobTitle("Tech Lead").build();

            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

            // Fase 3: o cargo é calculado do papel na squad; nem o admin o grava pelo perfil.
            assertNull(service.saveUser(incoming, false).getJobTitle());
            assertNull(service.saveUser(incoming, true).getJobTitle());
        }

        @Test
        @DisplayName("Deve preservar campos existentes omitidos na requisição parcial")
        void shouldPreserveOmittedFieldsOnPartialUpdate() {
            sampleUser.setJiraAccountId("acc-jira-123");
            sampleUser.setDailyHours(8);

            User incoming = User.builder().id("user-123").name("Wanderson Novo").build();

            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));
            when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

            User saved = service.saveUser(incoming, false);

            assertEquals("Wanderson Novo", saved.getName());
            assertEquals("acc-jira-123", saved.getJiraAccountId());
            assertEquals(8, saved.getDailyHours());
        }

        @Test
        @DisplayName("Deve rejeitar papel inválido quando fornecido por ADMIN")
        void shouldRejectInvalidRoleFromAdmin() {
            User incoming = User.builder().id("user-123").name("Wanderson").build();
            incoming.setRole("SUPER_GOD");
            when(userRepository.findById("user-123")).thenReturn(Optional.of(sampleUser));

            assertThrows(ResponseStatusException.class, () -> service.saveUser(incoming, true));
        }
    }

    @Nested
    @DisplayName("Configuração de Integração Jira e TDN")
    class IntegrationConfigTests {

        @Test
        @DisplayName("Deve buscar e salvar configuração do Jira para o usuário")
        void shouldManageJiraConfig() {
            UserJiraConfig config = UserJiraConfig.builder()
                    .userId("user-123")
                    .domain("meujira.atlassian.net")
                    .token("pat-token")
                    .build();

            when(jiraConfigRepository.findById("user-123")).thenReturn(Optional.of(config));
            when(jiraConfigRepository.save(config)).thenReturn(config);

            UserJiraConfig retrieved = service.getJiraConfig("user-123");
            assertNotNull(retrieved);
            assertEquals("meujira.atlassian.net", retrieved.getDomain());

            UserJiraConfig saved = service.saveJiraConfig(config);
            assertEquals("user-123", saved.getUserId());

            service.deleteJiraConfig("user-123");
            verify(jiraConfigRepository).deleteById("user-123");
        }

        @Test
        @DisplayName("Deve buscar e salvar configuração do TDN para o usuário")
        void shouldManageTdnConfig() {
            UserTdnConfig config = UserTdnConfig.builder()
                    .userId("user-123")
                    .baseUrl("tdn.example.com")
                    .token("tdn-token")
                    .space("PRO")
                    .build();

            when(tdnConfigRepository.findById("user-123")).thenReturn(Optional.of(config));
            when(tdnConfigRepository.save(config)).thenReturn(config);

            UserTdnConfig retrieved = service.getTdnConfig("user-123");
            assertNotNull(retrieved);
            assertEquals("tdn.example.com", retrieved.getBaseUrl());

            UserTdnConfig saved = service.saveTdnConfig(config);
            assertEquals("user-123", saved.getUserId());

            service.deleteTdnConfig("user-123");
            verify(tdnConfigRepository).deleteById("user-123");
        }
    }
}
