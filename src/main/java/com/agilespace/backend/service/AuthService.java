package com.agilespace.backend.service;

import com.agilespace.backend.domain.MembershipSource;
import com.agilespace.backend.domain.ProjectConfig;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.*;
import com.agilespace.backend.repository.ProjectConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JiraAccountIdGuard;
import com.agilespace.backend.security.JwtTokenUtil;
import com.agilespace.backend.security.PasswordUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class AuthService {

    /** Mantém o roster (horas) alinhado ao cadastro do projeto depois de gravar (Fase 2 dos papéis). Opcional em testes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TeamRosterSync teamRosterSync;

    /** Freio de tentativas de senha por conta. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agilespace.backend.security.LoginAttempts loginAttempts = new com.agilespace.backend.security.LoginAttempts();


    private final UserRepository userRepository;
    private final ProjectConfigRepository projectConfigRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final UserProjectResolverService userProjectResolverService;
    private final JwtTokenUtil jwtTokenUtil;
    private final JiraAccountIdGuard jiraAccountIdGuard;

    /** Etapa 4 (app.membership.lead-level). Montagem manual: legacy (o nível da conta sai como está gravado). */
    private com.agilespace.backend.security.LeadPolicy leadPolicy = com.agilespace.backend.security.LeadPolicy.LEGACY;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLeadPolicy(com.agilespace.backend.security.LeadPolicy leadPolicy) {
        if (leadPolicy != null) this.leadPolicy = leadPolicy;
    }

    /** Com lead-level=off o nível de conta só tem dois valores: um LEAD legado sai como MEMBER no token e na sessão. */
    private String sessionRole(String role) {
        return leadPolicy.isOff() ? com.agilespace.backend.domain.UserRole.parse(role).name() : role;
    }

    /**
     * Modelo novo de vínculo (opcionais, fora do construtor: o modo decide se entram em jogo; ausentes = legacy).
     * Ver app.membership.mode em application.yml e docs/membership-api.md.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MembershipService membershipService;

    /** Preenche o cargo de quem está sem um com a role do Jira da linha do roster. Opcional (montagem manual: não preenche). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CargoPreenchimento cargoPreenchimento;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserPermissionService userPermissionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MembershipShadowService membershipShadowService;

    /** Opcional: diz se uma conta inativa foi desativada por um administrador (ver register). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agilespace.backend.repository.AuditLogRepository auditLogRepository;

    /** Opcional (não entra no construtor): só serve para o logout limpar o cache de estado da conta. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agilespace.backend.security.UserSessionGuard sessionGuard;

    /** Opcional: sair da conta ou trocar a senha derruba a sessão em todo lugar, e com ela os avisos nos aparelhos. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PushService pushService;

    private void desligarAparelhos(String userId) {
        if (pushService != null) pushService.desligarTodos(userId);
    }

    /** Hash de uma senha qualquer, só para gastar o mesmo tempo quando o e-mail não existe (evita enumeração por tempo de resposta). */
    private static volatile String dummyHash;

    private static String dummyHash() {
        String h = dummyHash;
        if (h == null) {
            h = PasswordUtil.hashPassword("senha-inexistente-" + UUID.randomUUID());
            dummyHash = h;
        }
        return h;
    }

    // Vazio (default em application.yml) = autocadastro liberado pra qualquer e-mail — usado em
    // dev/teste, onde os fixtures usam @empresa.com.br. Em produção (application-prod.yml) é
    // obrigatório informar os domínios no ambiente (ALLOWED_EMAIL_DOMAIN).
    @Value("${app.security.allowed-email-domain:}")
    private String allowedEmailDomain;

    // Opt-in para fechar o autocadastro (APP_REGISTRATION_ENABLED=false) depois que todo mundo entrou.
    // Padrão true: o comportamento de quem usa hoje não muda.
    @Value("${app.security.registration-enabled:true}")
    private boolean registrationEnabled = true;

    /** Domínios permitidos no autocadastro (lista separada por vírgula, sem "@"). Vazio = qualquer e-mail (dev/teste). */
    List<String> allowedDomains() {
        if (allowedEmailDomain == null || allowedEmailDomain.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(allowedEmailDomain.split(","))
                .map(d -> d.trim().toLowerCase())
                .map(d -> d.startsWith("@") ? d.substring(1) : d)
                .filter(d -> !d.isEmpty())
                .toList();
    }

    /**
     * Casamento exato do domínio: exatamente um "@" e o que vem depois dele igual a um domínio da lista.
     * Evita "evil-empresa.com.br" (endsWith frouxo) e "a@x.com@empresa.com.br".
     */
    boolean isEmailDomainAllowed(String email) {
        List<String> domains = allowedDomains();
        if (domains.isEmpty()) {
            return true;
        }
        if (email == null) {
            return false;
        }
        String clean = email.trim().toLowerCase();
        int at = clean.indexOf('@');
        if (at <= 0 || at != clean.lastIndexOf('@')) {
            return false;
        }
        return domains.contains(clean.substring(at + 1));
    }

    private String describeAllowedDomains() {
        return String.join(", ", allowedDomains().stream().map(d -> "@" + d).toList());
    }

    /**
     * Realiza o login do usuário, valida a senha com PBKDF2 e resolve seus projetos/cargos.
     */
    @Transactional
    public AuthResponseDto login(LoginRequestDto request) {
        String identifier = request.getEmail().trim().toLowerCase();
        User user = findUserByIdentifier(identifier).orElse(null);
        // Conta que não existe conta erro igual: a espera não pode denunciar quem tem cadastro.
        String conta = user != null ? user.getEmail().toLowerCase() : identifier;
        long espera = loginAttempts.minutesBlocked(conta);
        if (espera > 0) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Muitas tentativas com a senha errada. Tente de novo em " + espera + " min.");
        }
        if (user == null) {
            loginAttempts.failed(conta);
            PasswordUtil.verifyPassword(request.getPassword(), dummyHash());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "E-mail ou senha incorretos");
        }
        String cleanEmail = user.getEmail();

        // Conta sem senha (criada pela importação do Jira) gasta o mesmo tempo de uma senha errada: a resposta rápida
        // denunciaria quais e-mails ainda podem ser reivindicados no cadastro.
        if (user.getPasswordHash() == null) {
            loginAttempts.failed(conta);
            PasswordUtil.verifyPassword(request.getPassword(), dummyHash());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "E-mail ou senha incorretos");
        }
        // Validação da senha antes de revelar que a conta está inativa
        if (!PasswordUtil.verifyPassword(request.getPassword(), user.getPasswordHash())) {
            loginAttempts.failed(conta);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "E-mail ou senha incorretos");
        }
        loginAttempts.clear(conta);

        if (!user.isActive()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Usuário inativo no sistema");
        }

        user.setLastLoginAt(java.time.LocalDateTime.now());
        userRepository.save(user);

        // Resolve projetos e lideranças
        Resolved resolved = resolveAccess(user);
        boolean rosterFallback = false;

        // Se o usuário ainda não tiver um defaultProjectId e possuir projetos associados, define o primeiro
        if (user.getDefaultProjectId() == null && !resolved.access().getProjects().isEmpty()) {
            user.setDefaultProjectId(resolved.access().getProjects().get(0).getProjectId());
            userRepository.save(user);
            resolved = resolveAccess(user);
        } else if (user.getDefaultProjectId() == null) {
            // Etapa 5 do vínculo: users.squad_id não é mais lida nem gravada; só a preferência default_project_id.
            List<SquadMember> matchedMembers = squadMemberRepository.findByUserIdentifier(cleanEmail);
            if (!matchedMembers.isEmpty()) {
                rosterFallback = true;
                user.setDefaultProjectId(matchedMembers.get(0).getSquadId());
                userRepository.save(user);
                for (SquadMember sm : matchedMembers) {
                    if (sm.getClaimedByUid() == null) {
                        sm.setClaimedByUid(user.getId());
                        squadMemberRepository.save(sm);
                    }
                }
                preencherCargoDoRoster(user, matchedMembers, "login por roster");
                resolved = resolveAccess(user);
            }
        }

        if (resolved.access().getProjects().isEmpty()) {
            // Sessão sem nenhuma linha em project_member_roles. Antes isso passava em silêncio (principalmente o fallback
            // por roster acima, que grava default_project_id sem criar vínculo). Não bloqueia o login: fica
            // registrado e, no modelo novo, /me/memberships e a sessão trazem legacyOnly=true. Conta nova, sem rastro
            // nenhum, só vai para o onboarding (não é "legado").
            boolean traces = rosterFallback || hasSquadTrace(user.getDefaultProjectId());
            if (traces) {
                log.warn("Login sem vínculo em project_member_roles (só roster/default_project_id antigo): user={} roster_fallback={}",
                        user.getId(), rosterFallback);
            } else {
                log.debug("Login de conta sem vínculo e sem rastro do modelo antigo: user={}", user.getId());
            }
        }

        return buildAuthResponse(user, resolved);
    }

    /** Cargo vazio + roster do Jira da pessoa: usa a role da linha mais recente (updated_at) que tiver role. */
    private void preencherCargoDoRoster(User user, List<SquadMember> linhas, String origem) {
        if (cargoPreenchimento == null || linhas == null) return;
        linhas.stream()
                .filter(sm -> sm.getRole() != null && !sm.getRole().isBlank())
                .max(java.util.Comparator.comparing(sm -> sm.getUpdatedAt() == null ? "" : sm.getUpdatedAt()))
                .ifPresent(sm -> cargoPreenchimento.preencherSeVazio(user, sm.getRole(), origem));
    }

    private static boolean hasSquadTrace(String squad) {
        return squad != null && !squad.isBlank()
                && !"Sem Time".equalsIgnoreCase(squad.trim()) && !"Sem Squad".equalsIgnoreCase(squad.trim());
    }

    /**
     * Aceita e-mail completo ou só o usuário (parte antes do "@"). Usuário que bate com mais de uma
     * conta (domínios diferentes) é ambíguo e tratado como não encontrado — exige o e-mail completo.
     */
    private Optional<User> findUserByIdentifier(String identifier) {
        if (identifier.contains("@")) {
            return userRepository.findByEmail(identifier);
        }
        if (identifier.isBlank()) {
            return Optional.empty();
        }
        List<User> matches = userRepository.findByEmailStartingWithIgnoreCase(identifier + "@");
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    /**
     * Cadastra um novo usuário no login padrão e faz o auto-link com os papéis do Jira Profields.
     * Se o e-mail já pertence a uma conta pré-provisionada pelo sync do Jira (ainda sem senha —
     * ver JiraAdminService.confirmSync), reivindica essa conta em vez de bloquear o cadastro.
     */
    @Transactional
    public AuthResponseDto register(RegisterRequestDto request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();

        if (!registrationEnabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "O cadastro está fechado. Peça acesso a um administrador.");
        }

        if (!isEmailDomainAllowed(cleanEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Cadastro restrito a e-mails corporativos: " + describeAllowedDomains());
        }

        Optional<User> existingUser = userRepository.findByEmail(cleanEmail);
        if (existingUser.isPresent() && existingUser.get().getPasswordHash() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Este e-mail já está cadastrado");
        }
        // Conta desativada pela administração não volta a valer por um cadastro novo. (Conta criada inativa pela
        // importação do Jira, sem ninguém tê-la desativado, segue podendo ser assumida.)
        if (existingUser.isPresent() && !existingUser.get().isActive() && deactivatedByAdmin(existingUser.get())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Esta conta está desativada. Fale com um administrador do portal.");
        }

        String passwordHash = PasswordUtil.hashPassword(request.getPassword());

        // Id do Jira digitado no cadastro só vale se não for de outra pessoa do roster (ele liga a conta
        // a equipes e liderança). Se for, o cadastro segue sem ele; o vínculo certo é o "Sou eu".
        String requestedJiraId = request.getJiraAccountId() != null ? request.getJiraAccountId().trim() : null;
        // O começo do e-mail não é uma conta do Jira: telas antigas mandavam isso, e o valor inventado impedia a pessoa de
        // herdar a conta certa ao entrar na squad (lembretes e "Meu trabalho" ficavam vazios).
        if (isEmailLocalPart(requestedJiraId, cleanEmail)) {
            requestedJiraId = null;
        }
        if (requestedJiraId != null && !requestedJiraId.isEmpty() && jiraAccountIdGuard != null
                && !jiraAccountIdGuard.isFreeFor(requestedJiraId, existingUser.map(User::getId).orElse(null), cleanEmail)) {
            log.warn("Cadastro de {} ignorou jiraAccountId que pertence a outra pessoa do roster", cleanEmail);
            requestedJiraId = null;
        }

        // Busca se a pessoa já possui papéis atribuídos no Profields
        List<ProjectMemberRole> roles = projectMemberRoleRepository.findByEmailIgnoreCase(cleanEmail);
        List<SquadMember> squadMembers = squadMemberRepository.findByUserIdentifier(cleanEmail);
        // A linha importada do Jira e casada pelo e-mail já diz qual é a conta: vale mais do que o que veio no formulário.
        // (Linha criada à mão pode levar uma chave inventada, então não serve.)
        String rosterJiraId = roles.stream()
                .filter(r -> com.agilespace.backend.domain.MembershipSource.importOwned(r.getSource()))
                .map(ProjectMemberRole::getJiraAccountId)
                .filter(j -> j != null && !j.isBlank()).map(String::trim).findFirst().orElse(null);
        if (rosterJiraId != null && jiraIdLivre(rosterJiraId, existingUser.map(User::getId).orElse(null), cleanEmail)) {
            requestedJiraId = rosterJiraId;
        }
        // O projeto padrão NUNCA vem do corpo do cadastro. Em authz=legacy, default_project_id vale como "é da squad":
        // quem digitasse a chave de outra squad leria e gravaria nela sem vínculo nenhum. Só o roster (por e-mail) e o
        // vínculo/convite definem a squad inicial.
        if (request.getDefaultProjectId() != null && !request.getDefaultProjectId().isBlank()) {
            log.warn("Cadastro de {} ignorou defaultProjectId enviado pelo cliente", cleanEmail);
        }
        String defaultProject = null;
        String segment = request.getSegmentName();
        String tribe = request.getTribeName();

        if (!roles.isEmpty()) {
            ProjectMemberRole primaryRole = roles.get(0);
            if (defaultProject == null || defaultProject.isBlank()) {
                defaultProject = primaryRole.getProjectId();
            }
            Optional<ProjectConfig> optProject = projectConfigRepository.findById(primaryRole.getProjectId());
            if (optProject.isPresent()) {
                if (segment == null || segment.isBlank()) segment = optProject.get().getSegmentName();
                if (tribe == null || tribe.isBlank()) tribe = optProject.get().getTribeName();
            }
        } else if (!squadMembers.isEmpty()) {
            SquadMember primarySquadMember = squadMembers.get(0);
            if (defaultProject == null || defaultProject.isBlank()) {
                defaultProject = primarySquadMember.getSquadId();
            }
        }

        User user;
        if (existingUser.isPresent()) {
            // Conta-fantasma criada pelo sync do Jira (sem senha): reivindica em vez de criar outra.
            user = existingUser.get();
            user.setPasswordHash(passwordHash);
            user.setAuthProvider("LOCAL");
            user.setActive(true);
            // O cadastro não confirma o e-mail: quem assume a conta não herda administrador; outro administrador devolve o nível.
            if ("ADMIN".equalsIgnoreCase(user.getRole())) {
                log.warn("Cadastro assumiu a conta importada {} que tinha nível de administrador; nível rebaixado para MEMBER", user.getId());
                user.setRole("MEMBER");
            }
            if (user.getName() == null || user.getName().isBlank()) {
                user.setName(request.getName().trim());
            }
            if (requestedJiraId != null && !requestedJiraId.isEmpty()
                    && (user.getJiraAccountId() == null || user.getJiraAccountId().isBlank())) {
                user.setJiraAccountId(requestedJiraId);
            }
            if (user.getDefaultProjectId() == null || user.getDefaultProjectId().isBlank()) {
                user.setDefaultProjectId(defaultProject);
            }
            if (user.getSegmentName() == null || user.getSegmentName().isBlank()) {
                user.setSegmentName(segment);
            }
            if (user.getTribeName() == null || user.getTribeName().isBlank()) {
                user.setTribeName(tribe);
            }
        } else {
            user = User.builder()
                    .id(UUID.randomUUID().toString())
                    .email(cleanEmail)
                    .name(request.getName().trim())
                    .passwordHash(passwordHash)
                    .authProvider("LOCAL")
                    .role("MEMBER")
                    .jiraAccountId(requestedJiraId != null && !requestedJiraId.isEmpty() ? requestedJiraId : null)
                    .defaultProjectId(defaultProject)
                    .segmentName(segment)
                    .tribeName(tribe)
                    .active(true)
                    .isGuest(false)
                    .build();
        }

        user = userRepository.save(user);

        // Atualiza a FK de userId na tabela de papéis do projeto
        for (ProjectMemberRole r : roles) {
            r.setUserId(user.getId());
            projectMemberRoleRepository.save(r);
        }
        if (teamRosterSync != null) roles.stream().map(ProjectMemberRole::getProjectId).distinct().forEach(teamRosterSync::afterCommit);

        // Auto-vincula squad_members com o id do usuário recém-registrado
        for (SquadMember sm : squadMembers) {
            sm.setClaimedByUid(user.getId());
            squadMemberRepository.save(sm);
        }

        // Cadastro que casa com o roster do Jira (por e-mail): quem está sem cargo recebe o que o Jira trouxe.
        if (cargoPreenchimento != null) {
            for (ProjectMemberRole r : roles) {
                if (MembershipSource.importOwned(r.getSource())
                        && cargoPreenchimento.preencherSeVazio(user, r.getRoleName(), "cadastro por e-mail do roster")) break;
            }
            preencherCargoDoRoster(user, squadMembers, "cadastro por e-mail do roster");
        }

        return buildAuthResponse(user, resolveAccess(user));
    }

    /**
     * Retorna os dados completos do usuário autenticado (id já validado pelo JwtAuthenticationFilter).
     */
    @Transactional(readOnly = true)
    public AuthResponseDto getMe(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));

        return buildAuthResponse(user, resolveAccess(user));
    }

    /**
     * Alterna o projeto ativo do usuário autenticado, validando que ele tem acesso ao projeto destino.
     */
    @Transactional
    public AuthResponseDto switchActiveProject(String userId, String newProjectId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuário não encontrado"));

        // Valida contra os vínculos do modo ativo (legacy/shadow: resolvedor antigo; new: MembershipService). Nunca afrouxa:
        // sem vínculo na squad pedida, 403.
        UserProjectAccessDto currentAccess = resolveAccess(user).access();
        UserProjectAccessDto.ProjectAccessItem target = currentAccess.getProjects().stream()
                .filter(p -> p.getProjectId().equalsIgnoreCase(newProjectId))
                .findFirst().orElse(null);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Usuário não tem acesso a este projeto");
        }

        // Grava só a preferência default_project_id (Etapa 5 do vínculo: users.squad_id foi aposentada). No modelo novo
        // grava o id canônico do vínculo (o legado gravava o texto como veio, inclusive com outra caixa).
        String toStore = membershipMode() == MembershipMode.NEW ? target.getProjectId() : newProjectId;
        user.setDefaultProjectId(toStore);
        user = userRepository.save(user);
        if (membershipService != null) {
            membershipService.evict(userId);
        }

        return buildAuthResponse(user, resolveAccess(user));
    }

    /**
     * Token da resposta. Numa sessão em andamento (/auth/me, troca de squad, convite, vínculo) preserva o instante do login
     * original: com "agora", cada chamada daria mais 7 dias e o teto da sessão nunca chegaria. Sem sessão (login, cadastro) é agora.
     */
    private AuthResponseDto buildAuthResponse(User user, Resolved resolved) {
        return buildAuthResponse(user, resolved, sessionStart());
    }

    private static long sessionStart() {
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        Object at = attrs == null ? null : attrs.getAttribute(
                com.agilespace.backend.security.JwtAuthenticationFilter.ATTR_AUTH_AT,
                org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
        return at instanceof Long start && start > 0 ? start : Instant.now().getEpochSecond();
    }

    private boolean deactivatedByAdmin(User user) {
        return auditLogRepository != null && auditLogRepository
                .findFirstByActionInAndDetailsOrderByCreatedAtDesc(List.of("USER_DEACTIVATED", "USER_ACTIVATED"), "Conta " + user.getEmail())
                .filter(a -> "USER_DEACTIVATED".equals(a.getAction())).isPresent();
    }

    /** Nem outra conta do portal nem outra pessoa do time usa esta conta do Jira. */
    private boolean jiraIdLivre(String jiraId, String userId, String email) {
        boolean outraConta = userRepository.findByJiraAccountId(jiraId).filter(u -> !u.getId().equals(userId)).isPresent();
        return !outraConta && (jiraAccountIdGuard == null || jiraAccountIdGuard.isFreeFor(jiraId, userId, email));
    }

    /** O valor é só a parte antes do "@" do e-mail? (não é conta do Jira: ver register) */
    static boolean isEmailLocalPart(String value, String email) {
        if (value == null || email == null) return false;
        int at = email.indexOf('@');
        return at > 0 && email.substring(0, at).trim().equalsIgnoreCase(value.trim());
    }

    /** Vínculos que alimentam a sessão: o access (accessibleProjects), a squad ativa e, no modelo novo, legacyOnly. */
    private record Resolved(UserProjectAccessDto access, String activeProjectId, Boolean legacyOnly) { }

    private MembershipMode membershipMode() {
        return membershipService == null ? MembershipMode.LEGACY : membershipService.mode();
    }

    /**
     * Resolve os vínculos conforme app.membership.mode. LEGACY e SHADOW devolvem exatamente o que o resolvedor antigo
     * devolvia (a squad ativa continua sendo users.default_project_id sem validar); SHADOW ainda compara com o modelo
     * novo e registra as divergências. NEW usa o {@link MembershipService}: squad ativa validada contra os vínculos.
     */
    private Resolved resolveAccess(User user) {
        MembershipMode mode = membershipMode();
        if (mode == MembershipMode.NEW) {
            MembershipService.View view = membershipService.forUser(user);
            return new Resolved(MembershipService.toAccess(user, view), view.activeProjectId(), view.legacyOnly() ? Boolean.TRUE : null);
        }
        UserProjectAccessDto legacy = userProjectResolverService.resolveUserAccess(user);
        String active = user.getDefaultProjectId() != null ? user.getDefaultProjectId() : legacy.getPrimaryProjectId();
        if (mode == MembershipMode.SHADOW && membershipShadowService != null) {
            membershipShadowService.record(user, legacy, active);
        }
        return new Resolved(legacy, active, null);
    }

    /**
     * Renova a sessão: emite um token novo (mais 24 h por padrão) preservando o instante do login original.
     * Depois do teto absoluto (app.security.jwt-max-session-seconds, 7 dias) é preciso entrar de novo.
     */
    @Transactional(readOnly = true)
    public AuthResponseDto refresh(String userId, long sessionStartEpochSeconds) {
        long now = Instant.now().getEpochSecond();
        if (sessionStartEpochSeconds <= 0 || now - sessionStartEpochSeconds > jwtTokenUtil.getMaxSessionSeconds()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão expirada: entre novamente");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
        if (!user.isActive()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida: conta inativa");
        }
        return buildAuthResponse(user, resolveAccess(user), sessionStartEpochSeconds);
    }

    /**
     * Troca a própria senha (exige a atual). As outras sessões abertas caem; a resposta traz um token novo
     * para a sessão de quem trocou continuar.
     */
    @Transactional
    public AuthResponseDto changePassword(String userId, String currentPassword, String newPassword) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
        if (user.getPasswordHash() == null || !PasswordUtil.verifyPassword(currentPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Senha atual incorreta");
        }
        if (currentPassword.equals(newPassword)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A nova senha precisa ser diferente da atual");
        }
        user.setPasswordHash(PasswordUtil.hashPassword(newPassword));
        user.setTokensValidAfter(Instant.now().getEpochSecond());
        user = userRepository.save(user);
        desligarAparelhos(userId);
        if (sessionGuard != null) {
            sessionGuard.evict(userId);
        }
        // Confirmou a senha: é um login novo, com o prazo inteiro da sessão.
        return buildAuthResponse(user, resolveAccess(user), Instant.now().getEpochSecond());
    }

    /** Encerra a sessão no servidor: tokens emitidos até agora (de qualquer aparelho) deixam de valer. */
    @Transactional
    public void logout(String userId) {
        userRepository.findById(userId).ifPresent(user -> {
            user.setTokensValidAfter(Instant.now().getEpochSecond());
            userRepository.save(user);
            desligarAparelhos(userId);
            if (sessionGuard != null) {
                sessionGuard.evict(userId);
            }
        });
    }

    private AuthResponseDto buildAuthResponse(User user, Resolved resolved, long authAt) {
        UserProjectAccessDto access = resolved.access();
        String activeProjId = resolved.activeProjectId();
        String activeProjName = "";
        String activeProjRole = "Membro";
        String segment = user.getSegmentName() != null ? user.getSegmentName() : "";
        String tribe = user.getTribeName() != null ? user.getTribeName() : "";

        if (activeProjId != null) {
            Optional<UserProjectAccessDto.ProjectAccessItem> optItem = access.getProjects().stream()
                    .filter(p -> p.getProjectId().equalsIgnoreCase(activeProjId))
                    .findFirst();
            if (optItem.isPresent()) {
                activeProjName = optItem.get().getProjectName();
                activeProjRole = optItem.get().getRoleName();
                if (segment.isBlank()) segment = optItem.get().getSegmentName();
                if (tribe.isBlank()) tribe = optItem.get().getTribeName();
            }
        }

        String token = jwtTokenUtil.generateToken(
                user.getId(),
                user.getEmail(),
                user.getName(),
                sessionRole(user.getRole()),
                activeProjId,
                segment,
                tribe,
                authAt
        );

        return AuthResponseDto.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtTokenUtil.getExpirationSeconds())
                .id(user.getId())
                .email(user.getEmail())
                .name(user.getName())
                .role(sessionRole(user.getRole()))
                .jobTitle(user.getJobTitle())
                .permissions(userPermissionService == null ? List.of() : userPermissionService.of(user.getId()))
                .authProvider(user.getAuthProvider())
                .jiraAccountId(user.getJiraAccountId())
                .avatarSeed(user.getAvatarSeed())
                .photoUrl(UserPhotoService.photoUrl(user))
                .activeProjectId(activeProjId)
                .activeProjectName(activeProjName)
                .activeProjectRole(activeProjRole)
                .segmentName(segment)
                .tribeName(tribe)
                .isTransversalLeader(access.isTransversalLeader())
                .accessibleProjects(access.getProjects())
                .legacyOnly(resolved.legacyOnly())
                .build();
    }
}
