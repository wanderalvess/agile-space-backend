package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectConfig;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.AuthResponseDto;
import com.agilespace.backend.dto.LoginRequestDto;
import com.agilespace.backend.dto.RegisterRequestDto;
import com.agilespace.backend.dto.UserProjectAccessDto;
import com.agilespace.backend.repository.ProjectConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtTokenUtil;
import com.agilespace.backend.security.PasswordUtil;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

public class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private ProjectConfigRepository projectConfigRepository;

    @Mock
    private ProjectMemberRoleRepository projectMemberRoleRepository;

    @Mock
    private SquadMemberRepository squadMemberRepository;

    @Mock
    private UserProjectResolverService userProjectResolverService;

    @Mock
    private JwtTokenUtil jwtTokenUtil;

    @InjectMocks
    private AuthService service;

    private static final String RAW_PASSWORD = "SenhaForte123";
    private static String passwordHash;

    @BeforeAll
    public static void hashOnce() {
        // PBKDF2 com 310k iteracoes e caro: gera o hash uma unica vez para toda a classe.
        passwordHash = PasswordUtil.hashPassword(RAW_PASSWORD);
    }

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        lenient().when(jwtTokenUtil.generateToken(anyString(), anyString(), anyString(), anyString(), any(), any(), any(), anyLong()))
                .thenReturn("jwt-token");
    }

    private User activeUser() {
        return User.builder()
                .id("u1")
                .email("joao.silva@empresa.com.br")
                .name("Joao Silva")
                .passwordHash(passwordHash)
                .role("MEMBER")
                .active(true)
                .build();
    }

    private UserProjectAccessDto accessWith(String... projectIds) {
        List<UserProjectAccessDto.ProjectAccessItem> items = Arrays.stream(projectIds)
                .map(id -> UserProjectAccessDto.ProjectAccessItem.builder()
                        .projectId(id)
                        .projectName("Projeto " + id)
                        .segmentName("Segmento")
                        .tribeName("Tribo")
                        .roleName("Product Owner")
                        .roleKey("PO")
                        .isLeadership(true)
                        .build())
                .toList();
        return UserProjectAccessDto.builder()
                .userId("u1")
                .primaryProjectId(items.isEmpty() ? null : items.get(0).getProjectId())
                .projects(new ArrayList<>(items))
                .build();
    }

    // ---------- login ----------

    @Test
    public void testLoginSuccessNormalizesEmailAndReturnsToken() {
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(userRepository.findByEmail("joao.silva@empresa.com.br")).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        AuthResponseDto response = service.login(
                LoginRequestDto.builder().email("  Joao.Silva@Empresa.com.BR ").password(RAW_PASSWORD).build());

        assertEquals("jwt-token", response.getToken());
        assertEquals("Bearer", response.getTokenType());
        assertEquals("DDWMISSI", response.getActiveProjectId());
        assertEquals("Product Owner", response.getActiveProjectRole());
        verify(userRepository).findByEmail("joao.silva@empresa.com.br");
    }

    @Test
    public void testLoginByUsernameResolvesUniqueEmail() {
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(userRepository.findByEmailStartingWithIgnoreCase("joao.silva@")).thenReturn(List.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        AuthResponseDto response = service.login(
                LoginRequestDto.builder().email(" Joao.Silva ").password(RAW_PASSWORD).build());

        assertEquals("jwt-token", response.getToken());
        verify(userRepository, never()).findByEmail(anyString());
    }

    @Test
    public void testLoginByAmbiguousUsernameReturnsUnauthorized() {
        User other = activeUser();
        other.setEmail("joao.silva@outra.com.br");
        when(userRepository.findByEmailStartingWithIgnoreCase("joao.silva@"))
                .thenReturn(List.of(activeUser(), other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("joao.silva").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    @Test
    public void testLoginUnknownEmailReturnsUnauthorized() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("nao.existe@empresa.com.br").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    @Test
    public void testLoginWrongPasswordReturnsUnauthorized() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(activeUser()));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password("senhaErrada").build()));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
        verify(jwtTokenUtil, never()).generateToken(anyString(), anyString(), anyString(), anyString(), any(), any(), any(), anyLong());
    }

    @Test
    public void testLoginWithoutPasswordHashReturnsUnauthorized() {
        User user = activeUser();
        user.setPasswordHash(null);
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    @Test
    public void testLoginInactiveUserReturnsForbidden() {
        User user = activeUser();
        user.setActive(false);
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    public void testLoginAssignsFirstProjectWhenNoDefaultProject() {
        User user = activeUser();
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI", "OUTRO"));

        AuthResponseDto response = service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password(RAW_PASSWORD).build());

        assertEquals("DDWMISSI", user.getDefaultProjectId());
        assertEquals("DDWMISSI", response.getActiveProjectId());
        verify(userRepository, atLeastOnce()).save(user);
    }

    @Test
    public void testLoginWithoutProjectsDoesNotPersistDefaultProject() {
        User user = activeUser();
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith());

        AuthResponseDto response = service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password(RAW_PASSWORD).build());

        assertNull(response.getActiveProjectId());
        assertNull(user.getDefaultProjectId());
        assertNotNull(user.getLastLoginAt(), "login registra o último acesso");
    }

    // ---------- register ----------

    @Test
    public void testRegisterDuplicateEmailReturnsConflict() {
        when(userRepository.findByEmail("joao.silva@empresa.com.br")).thenReturn(Optional.of(activeUser()));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.register(
                RegisterRequestDto.builder().email("Joao.Silva@Empresa.com.br").name("Joao").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    @Test
    public void testRegisterAllowsAnyDomainWhenRestrictionIsBlank() {
        // Default de dev/teste (application.yml): sem restrição de domínio.
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        assertDoesNotThrow(() -> service.register(RegisterRequestDto.builder()
                .email("novo@empresa.com.br").name("Novo").password(RAW_PASSWORD).build()));
    }

    @Test
    public void testRegisterRejectsEmailOutsideAllowedDomain() {
        ReflectionTestUtils.setField(service, "allowedEmailDomain", "totvs.com.br");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.register(
                RegisterRequestDto.builder().email("novo@empresa.com.br").name("Novo").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    @Test
    public void testRegisterAllowsEmailInsideAllowedDomain() {
        ReflectionTestUtils.setField(service, "allowedEmailDomain", "totvs.com.br");
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        assertDoesNotThrow(() -> service.register(RegisterRequestDto.builder()
                .email("novo@totvs.com.br").name("Novo").password(RAW_PASSWORD).build()));
    }

    @Test
    public void testRegisterAcceptsBothCorporateDomainsAndRejectsLookalikes() {
        ReflectionTestUtils.setField(service, "allowedEmailDomain", "totvs.com.br, ext.totvs.com.br");
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        assertDoesNotThrow(() -> service.register(RegisterRequestDto.builder()
                .email("novo@totvs.com.br").name("Novo").password(RAW_PASSWORD).build()));
        assertDoesNotThrow(() -> service.register(RegisterRequestDto.builder()
                .email("Terceiro@EXT.Totvs.com.br").name("Ext").password(RAW_PASSWORD).build()));

        for (String bad : new String[] {"alguem@gmail.com", "a@evil-totvs.com.br", "a@totvs.com.br.evil.com",
                "a@sub.totvs.com.br", "a.b@x.com@totvs.com.br", "@totvs.com.br", "semarroba", "a@ext.totvs.com"}) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.register(
                    RegisterRequestDto.builder().email(bad).name("X").password(RAW_PASSWORD).build()), bad);
            assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode(), bad);
            assertTrue(ex.getReason().contains("@totvs.com.br") && ex.getReason().contains("@ext.totvs.com.br"));
        }
    }

    @Test
    public void testRegisterCreatesLocalMemberWithHashedPassword() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        service.register(RegisterRequestDto.builder()
                .email("  Novo.User@Empresa.com.BR ")
                .name("  Novo User  ")
                .password(RAW_PASSWORD)
                .build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User saved = captor.getValue();

        assertEquals("novo.user@empresa.com.br", saved.getEmail());
        assertEquals("Novo User", saved.getName());
        assertEquals("MEMBER", saved.getRole());
        assertEquals("LOCAL", saved.getAuthProvider());
        assertTrue(saved.isActive());
        assertFalse(saved.isGuest());
        assertNotEquals(RAW_PASSWORD, saved.getPasswordHash());
        assertTrue(saved.getPasswordHash().startsWith("pbkdf2:sha256:"));
        assertTrue(PasswordUtil.verifyPassword(RAW_PASSWORD, saved.getPasswordHash()));
    }

    @Test
    public void testRegisterNeverAcceptsSelfDeclaredAdminRole() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        AuthResponseDto response = service.register(RegisterRequestDto.builder()
                .email("novo@empresa.com.br").name("Novo").password(RAW_PASSWORD).build());

        assertEquals("MEMBER", response.getRole());
    }

    @Test
    public void testRegisterClaimsGhostAccountCreatedByJiraSyncWithoutOverwritingJiraData() {
        // Conta pré-provisionada pelo sync do Jira (JiraAdminService.confirmSync): sem senha,
        // inativa, mas já com nome/jiraAccountId/squadId vindos do Jira.
        User ghost = new User();
        ghost.setId("acc-123");
        ghost.setEmail("maria.souza@empresa.com.br");
        ghost.setName("Maria Souza");
        ghost.setJiraAccountId("acc-123");
        ghost.setDefaultProjectId("DDWMISSI");
        ghost.setRole("ADMIN");
        ghost.setActive(false);

        when(userRepository.findByEmail("maria.souza@empresa.com.br")).thenReturn(Optional.of(ghost));
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(squadMemberRepository.findByUserIdentifier(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        AuthResponseDto response = service.register(RegisterRequestDto.builder()
                .email("Maria.Souza@Empresa.com.br")
                .name("Nome Diferente Digitado No Cadastro")
                .password(RAW_PASSWORD)
                .build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User saved = captor.getValue();

        assertEquals("acc-123", saved.getId(), "deve reaproveitar o id da conta-fantasma, nao gerar outro");
        assertEquals("Maria Souza", saved.getName(), "nome vindo do Jira nao deve ser sobrescrito");
        assertEquals("DDWMISSI", saved.getDefaultProjectId());
        assertEquals("MEMBER", saved.getRole(), "cadastro sem confirmar e-mail nunca herda administrador");
        assertTrue(saved.isActive());
        assertTrue(PasswordUtil.verifyPassword(RAW_PASSWORD, saved.getPasswordHash()));
        assertEquals("jwt-token", response.getToken());
    }

    @Test
    public void testRegisterFillsEmptyJobTitleFromJiraRosterRowButNeverOverwrites() {
        ReflectionTestUtils.setField(service, "cargoPreenchimento",
                new CargoPreenchimento(userRepository, mock(com.agilespace.backend.repository.AuditLogRepository.class)));
        ProjectMemberRole row = ProjectMemberRole.builder().id("r1").projectId("DDWMISSI").roleName("Developer")
                .email("nova@empresa.com.br").build();
        when(userRepository.findByEmail("nova@empresa.com.br")).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of(row));
        when(squadMemberRepository.findByUserIdentifier(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith("DDWMISSI"));

        service.register(RegisterRequestDto.builder().email("nova@empresa.com.br").name("Nova").password(RAW_PASSWORD).build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository, atLeastOnce()).save(captor.capture());
        assertEquals("Desenvolvedor(a)", captor.getValue().getJobTitle());
        assertEquals("MEMBER", captor.getValue().getRole(), "o cargo do Jira nunca vira nivel de acesso");

        // conta-fantasma que ja tem cargo definido: o do Jira nao sobrescreve
        User ghost = new User();
        ghost.setId("acc-9");
        ghost.setEmail("velha@empresa.com.br");
        ghost.setName("Velha");
        ghost.setJobTitle("Tech Lead");
        ghost.setActive(false);
        ProjectMemberRole row2 = ProjectMemberRole.builder().id("r2").projectId("DDWMISSI").roleName("QA")
                .email("velha@empresa.com.br").build();
        when(userRepository.findByEmail("velha@empresa.com.br")).thenReturn(Optional.of(ghost));
        when(projectMemberRoleRepository.findByEmailIgnoreCase("velha@empresa.com.br")).thenReturn(List.of(row2));
        service.register(RegisterRequestDto.builder().email("velha@empresa.com.br").name("Velha").password(RAW_PASSWORD).build());
        assertEquals("Tech Lead", ghost.getJobTitle());
    }

    @Test
    public void testRegisterOnAlreadyClaimedAccountStillReturnsConflict() {
        User claimed = activeUser(); // ja tem passwordHash setado
        when(userRepository.findByEmail("joao.silva@empresa.com.br")).thenReturn(Optional.of(claimed));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.register(
                RegisterRequestDto.builder().email("joao.silva@empresa.com.br").name("Joao").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    @Test
    public void testRegisterAutoLinksProfieldsRolesAndInheritsProjectContext() {
        ProjectMemberRole role = new ProjectMemberRole();
        role.setId("r1");
        role.setProjectId("DDWMISSI");
        ProjectConfig project = new ProjectConfig();
        project.setId("DDWMISSI");
        project.setSegmentName("Segmento X");
        project.setTribeName("Tribo Y");

        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase("novo@empresa.com.br")).thenReturn(List.of(role));
        when(projectConfigRepository.findById("DDWMISSI")).thenReturn(Optional.of(project));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith("DDWMISSI"));

        service.register(RegisterRequestDto.builder()
                .email("novo@empresa.com.br").name("Novo").password(RAW_PASSWORD).build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User saved = captor.getValue();

        assertEquals("DDWMISSI", saved.getDefaultProjectId());
        assertEquals("Segmento X", saved.getSegmentName());
        assertEquals("Tribo Y", saved.getTribeName());
        // FK do papel do Profields passa a apontar para o novo usuario
        assertEquals(saved.getId(), role.getUserId());
        verify(projectMemberRoleRepository).save(role);
    }

    @Test
    public void testRegisterIgnoresClientDefaultProjectAndUsesRoster() {
        ProjectMemberRole role = new ProjectMemberRole();
        role.setId("r1");
        role.setProjectId("DDWMISSI");

        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of(role));
        when(projectConfigRepository.findById(anyString())).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        service.register(RegisterRequestDto.builder()
                .email("novo@empresa.com.br").name("Novo").password(RAW_PASSWORD)
                .defaultProjectId("ESCOLHIDO").segmentName("Seg").tribeName("Tri").build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        // A squad inicial vem do roster pelo e-mail, nunca do que o cliente mandou.
        assertEquals("DDWMISSI", captor.getValue().getDefaultProjectId());
        assertEquals("Seg", captor.getValue().getSegmentName());
    }

    @Test
    public void testRegisterWithoutRosterNeverStoresClientDefaultProject() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());

        service.register(RegisterRequestDto.builder()
                .email("estranho@empresa.com.br").name("Estranho").password(RAW_PASSWORD)
                .defaultProjectId("SQUAD-ALHEIA").build());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        // Sem isto, em authz=legacy a conta leria e gravaria na squad alheia sem nenhum vínculo.
        assertNull(captor.getValue().getDefaultProjectId());
    }

    // ---------- getMe ----------

    @Test
    public void testGetMeReturnsSessionData() {
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        AuthResponseDto response = service.getMe("u1");

        assertEquals("u1", response.getId());
        assertEquals("DDWMISSI", response.getActiveProjectId());
    }

    @Test
    public void testGetMeIncluiPhotoUrlSoQuandoHaFoto() {
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));
        assertNull(service.getMe("u1").getPhotoUrl());

        user.setPhotoKey("avatar-u1-123.png");
        user.setPhotoUpdatedAt(java.time.Instant.ofEpochMilli(123));
        assertEquals("/api/users/u1/photo?v=123", service.getMe("u1").getPhotoUrl());
    }

    @Test
    public void testGetMeUnknownUserReturnsUnauthorized() {
        when(userRepository.findById("ghost")).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.getMe("ghost"));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    // ---------- refresh / logout ----------

    @Test
    public void testRefreshKeepsOriginalLoginInstantAndIssuesNewToken() {
        long authAt = java.time.Instant.now().getEpochSecond() - 3600;
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(jwtTokenUtil.getMaxSessionSeconds()).thenReturn(604800L);
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        AuthResponseDto response = service.refresh("u1", authAt);

        assertEquals("jwt-token", response.getToken());
        verify(jwtTokenUtil).generateToken(anyString(), anyString(), anyString(), anyString(), any(), any(), any(), eq(authAt));
    }

    @Test
    public void testRefreshAfterAbsoluteSessionCapIsUnauthorized() {
        long tooOld = java.time.Instant.now().getEpochSecond() - 8 * 24 * 3600;
        when(jwtTokenUtil.getMaxSessionSeconds()).thenReturn(604800L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.refresh("u1", tooOld));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
        verify(jwtTokenUtil, never()).generateToken(anyString(), anyString(), anyString(), anyString(), any(), any(), any(), anyLong());
    }

    @Test
    public void testRefreshInactiveAccountIsUnauthorized() {
        User user = activeUser();
        user.setActive(false);
        when(jwtTokenUtil.getMaxSessionSeconds()).thenReturn(604800L);
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.refresh("u1", java.time.Instant.now().getEpochSecond()));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    @Test
    public void testLogoutInvalidatesTokensIssuedBeforeNow() {
        User user = activeUser();
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        long before = java.time.Instant.now().getEpochSecond();

        service.logout("u1");

        assertNotNull(user.getTokensValidAfter());
        assertTrue(user.getTokensValidAfter() >= before);
        verify(userRepository).save(user);
    }

    // ---------- changePassword ----------

    @Test
    public void testChangePasswordSetsNewHashAndInvalidatesOtherSessions() {
        User user = activeUser();
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        AuthResponseDto response = service.changePassword("u1", RAW_PASSWORD, "OutraSenha-456");

        assertTrue(PasswordUtil.verifyPassword("OutraSenha-456", user.getPasswordHash()));
        assertFalse(PasswordUtil.verifyPassword(RAW_PASSWORD, user.getPasswordHash()));
        assertNotNull(user.getTokensValidAfter());
        assertEquals("jwt-token", response.getToken(), "quem trocou recebe um token novo para continuar logado");
    }

    @Test
    public void testChangePasswordWrongCurrentIsForbiddenAndKeepsTheHash() {
        User user = activeUser();
        String before = user.getPasswordHash();
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.changePassword("u1", "errada-errada", "OutraSenha-456"));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(before, user.getPasswordHash());
        verify(userRepository, never()).save(any());
    }

    @Test
    public void testChangePasswordToTheSameOneIsRejected() {
        User user = activeUser();
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.changePassword("u1", RAW_PASSWORD, RAW_PASSWORD));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    // ---------- switchActiveProject ----------

    @Test
    public void testSwitchActiveProjectPersistsWhenUserHasAccess() {
        User user = activeUser();
        user.setDefaultProjectId("DDWMISSI");
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI", "OUTRO"));

        AuthResponseDto response = service.switchActiveProject("u1", "OUTRO");

        assertEquals("OUTRO", user.getDefaultProjectId());
        assertEquals("OUTRO", response.getActiveProjectId());
        verify(userRepository).save(user);
    }

    @Test
    public void testSwitchActiveProjectRejectsProjectOutsideUserAccess() {
        User user = activeUser();
        when(userRepository.findById("u1")).thenReturn(Optional.of(user));
        when(userProjectResolverService.resolveUserAccess(user)).thenReturn(accessWith("DDWMISSI"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.switchActiveProject("u1", "PROJETO-ALHEIO"));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    @Test
    public void testSwitchActiveProjectUnknownUserReturnsNotFound() {
        when(userRepository.findById("ghost")).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.switchActiveProject("ghost", "DDWMISSI"));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    // ---------- revisão 2026-12-23 ----------

    @Test
    public void testLoginWithoutPasswordHashStillSpendsAPasswordCheck() {
        User ghost = activeUser();
        ghost.setPasswordHash(null);
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.of(ghost));
        try (var util = mockStatic(PasswordUtil.class)) {
            util.when(() -> PasswordUtil.hashPassword(anyString())).thenReturn("dummy");
            assertThrows(ResponseStatusException.class,
                    () -> service.login(new LoginRequestDto("joao.silva@empresa.com.br", "x")));
            util.verify(() -> PasswordUtil.verifyPassword(eq("x"), anyString()));
        }
    }

    @Test
    public void testRegisterDoesNotReviveAccountDeactivatedByAdmin() {
        var audit = mock(com.agilespace.backend.repository.AuditLogRepository.class);
        ReflectionTestUtils.setField(service, "auditLogRepository", audit);
        User off = User.builder().id("u9").email("saiu@empresa.com.br").name("Saiu").active(false).build();
        when(userRepository.findByEmail("saiu@empresa.com.br")).thenReturn(Optional.of(off));
        when(audit.findFirstByActionInAndDetailsOrderByCreatedAtDesc(any(), eq("Conta saiu@empresa.com.br"))).thenReturn(
                Optional.of(com.agilespace.backend.domain.AuditLog.builder().action("USER_DEACTIVATED").build()));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.register(
                RegisterRequestDto.builder().email("saiu@empresa.com.br").name("Saiu").password(RAW_PASSWORD).build()));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    private User registerWith(String jiraId, List<ProjectMemberRole> roles) {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(projectMemberRoleRepository.findByEmailIgnoreCase(anyString())).thenReturn(roles);
        when(squadMemberRepository.findByUserIdentifier(anyString())).thenReturn(List.of());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith());
        service.register(RegisterRequestDto.builder().email("ana.lima@empresa.com.br").name("Ana")
                .password(RAW_PASSWORD).jiraAccountId(jiraId).build());
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository, atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    @Test
    public void testRegisterIgnoresEmailLocalPartAsJiraAccount() {
        String id = registerWith("ana.lima", List.of()).getJiraAccountId();
        assertTrue(id == null || id.isBlank());
    }

    @Test
    public void testRegisterInheritsJiraAccountFromImportedRosterRow() {
        assertEquals("712020:abc", registerWith("ana.lima", List.of(ProjectMemberRole.builder().projectId("SQ")
                .email("ana.lima@empresa.com.br").jiraAccountId("712020:abc").roleName("QA").source("JIRA").build())).getJiraAccountId());
    }

    @Test
    public void testGetMeKeepsTheOriginalSessionStart() {
        when(userRepository.findById("u1")).thenReturn(Optional.of(activeUser()));
        when(userProjectResolverService.resolveUserAccess(any(User.class))).thenReturn(accessWith("SQ"));
        var req = new org.springframework.mock.web.MockHttpServletRequest();
        req.setAttribute(com.agilespace.backend.security.JwtAuthenticationFilter.ATTR_AUTH_AT, 12345L);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(req));
        try {
            service.getMe("u1");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
        verify(jwtTokenUtil).generateToken(any(), any(), any(), any(), any(), any(), any(), eq(12345L));
    }

    @Test
    public void testDezSenhasErradasTravamAContaMesmoComASenhaCerta() {
        User user = activeUser();
        when(userRepository.findByEmail("joao.silva@empresa.com.br")).thenReturn(Optional.of(user));
        LoginRequestDto errada = LoginRequestDto.builder().email("joao.silva@empresa.com.br").password("errada").build();
        for (int i = 0; i < 10; i++) assertThrows(RuntimeException.class, () -> service.login(errada));

        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.login(
                LoginRequestDto.builder().email("joao.silva@empresa.com.br").password(RAW_PASSWORD).build()));
        assertEquals(429, e.getStatusCode().value());
    }
}
