package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectConfig;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.ProjectDetailDto;
import com.agilespace.backend.dto.ProjectMemberRoleDto;
import com.agilespace.backend.dto.SegmentHierarchyDto;
import com.agilespace.backend.repository.ProjectConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class JiraProfieldsService {

    /** Mantém o roster (horas) alinhado ao cadastro do projeto depois de gravar (Fase 2 dos papéis). Opcional em testes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TeamRosterSync teamRosterSync;


    private final ProjectConfigRepository projectConfigRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final UserRepository userRepository;
    private final JiraAdminService jiraAdminService;
    private final JiraService jiraService;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;
    private final SquadMemberExclusions squadMemberExclusions;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Fusão de duplicatas do roster após a importação (opcional: ausente em testes unitários). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RosterMergeService rosterMerge;

    /** Cargo de quem entra sem um, a partir da role do Jira (opcional: ausente em testes unitários). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CargoPreenchimento cargoPreenchimento;

    /** GET no Jira pelo JiraService: TLS estrito primeiro, host bloqueado, redirecionamento só no mesmo host, 429 com retry. */
    private ResponseEntity<String> jiraGet(String url, HttpEntity<Void> entity) {
        return jiraService.exchangeGet(java.net.URI.create(url), entity);
    }

    /**
     * Sincroniza o projeto a partir da API Profields do Jira.
     * Endpoint: https://{domain}/rest/profields/api/2.0/layouts/projects/{projectKey}?expand=predefined
     */
    public ProjectDetailDto syncProjectFromProfields(String domain, String projectKey, String token) {
        return syncProjectFromProfields(domain, projectKey, token, null);
    }

    /**
     * Sobrecarga que recebe quem disparou a sincronização. Garante que esse usuário sempre saia
     * com um vínculo no projeto (fallback Agile Master) mesmo que seu e-mail não bata com nenhum
     * membro retornado pelo Profields — sem isso ele fica sem projeto associado e trava no
     * onboarding, já que o sync não sabe reconciliar "quem está criando" com "quem o Jira retornou".
     */
    public ProjectDetailDto syncProjectFromProfields(String domain, String projectKey, String token, User creator) {
        requireCanOverwriteProject(projectKey, creator);
        // Consulta ao Jira (rede, até dezenas de segundos) fora da transação: só a gravação segura conexão do pool.
        ProfieldsSnapshot snapshot = fetchProfieldsSnapshot(domain, projectKey, token, creator, false);
        if (creator != null && !canImportTeam(creator, snapshot.members())) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN, TEAM_MANAGER_ONLY_MESSAGE);
        }
        return persistImport(snapshot.project(), snapshot.members(), snapshot.members());
    }

    /**
     * Grava projeto + time numa transação curta. `jiraMembers` é tudo o que o Jira devolveu (inclusive quem a pessoa
     * desmarcou na prévia): serve para distinguir "o Jira deixou de listar" de "desmarcado na prévia".
     *
     * <p>O time NÃO é mais apagado e recriado: {@link TeamImportPlanner} faz upsert pela chave natural (conta do Jira /
     * e-mail), mantendo o id das linhas (link_requests.member_id aponta para ele), preservando liderança cadastrada à mão
     * e toda linha com user_id, e removendo só linha legado/JIRA sem conta que o Jira deixou de listar.
     */
    ProjectDetailDto persistImport(ProjectConfig project, List<ProjectMemberRole> members, List<ProjectMemberRole> jiraMembers) {
        ProjectDetailDto result = persistImportRows(project, members, jiraMembers);
        // A importação do time (project_member_roles) não cria linhas do roster, mas deixa o roster coerente: pares da mesma
        // pessoa (JIRAUSER x usuário) viram uma linha só, sem perder e-mail, vínculo nem horas calibradas. Fora da transação
        // da importação e sem derrubá-la.
        if (rosterMerge != null) {
            try {
                int n = rosterMerge.consolidate(project.getId());
                if (n > 0) log.info("Reimportação do time {}: {} linha(s) duplicada(s) do roster fundida(s).", project.getId(), n);
            } catch (Exception e) {
                log.warn("Reimportação do time {}: não foi possível fundir duplicatas do roster: {}", project.getId(), e.getMessage());
            }
        }
        return result;
    }

    private ProjectDetailDto persistImportRows(ProjectConfig project, List<ProjectMemberRole> members, List<ProjectMemberRole> jiraMembers) {
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status -> {
            String cleanKey = project.getId();
            ProjectConfig saved = projectConfigRepository.save(project);
            // E-mail sempre sem espaços e em minúsculas: o casamento e a unicidade não dependem de caixa.
            for (ProjectMemberRole r : members) r.setEmail(PersonIdentity.normEmail(r.getEmail()));
            for (ProjectMemberRole r : jiraMembers) r.setEmail(PersonIdentity.normEmail(r.getEmail()));
            List<ProjectMemberRole> existing = projectMemberRoleRepository.findByProjectId(cleanKey);
            // Quem a liderança removeu à mão do time não volta só porque o Jira ainda lista a pessoa.
            SquadMemberExclusions.Removed removedByHand = SquadMemberExclusions.of(squadMemberExclusions, cleanKey);
            TeamImportPlanner.Plan plan = TeamImportPlanner.plan(existing == null ? List.of() : existing, members, jiraMembers,
                    removedByHand.isEmpty() ? null : removedByHand::matches);
            if (!plan.toDelete().isEmpty()) {
                projectMemberRoleRepository.deleteAll(plan.toDelete());
            }
            List<ProjectMemberRole> toWrite = new ArrayList<>(plan.toUpdate());
            toWrite.addAll(plan.toInsert());
            projectMemberRoleRepository.saveAll(toWrite);
            projectMemberRoleRepository.flush();
            if (teamRosterSync != null) teamRosterSync.afterCommit(cleanKey);
            log.info("Reimportação do time {}: {} linha(s) nova(s), {} atualizada(s) no lugar, {} removida(s) (do Jira, sem conta), {} no total",
                    cleanKey, plan.toInsert().size(), plan.toUpdate().size(), plan.toDelete().size(), plan.finalRows().size());
            return toDetailDto(saved, plan.finalRows());
        });
    }

    /**
     * Sync/confirm reescrevem o time do projeto (upsert, ver TeamImportPlanner). Projeto que já tem time só pode ser reimportado
     * por ADMIN ou por quem já é liderança dele — senão qualquer usuário logado sobrescreveria time e
     * liderança de um projeto alheio apontando o sync para um "Jira" que ele controla.
     */
    private void requireCanOverwriteProject(String projectKey, User caller) {
        if (caller == null || projectKey == null) return;
        if ("ADMIN".equalsIgnoreCase(caller.getRole())) return;
        List<ProjectMemberRole> existing = projectMemberRoleRepository.findByProjectId(projectKey.trim().toUpperCase());
        if (existing == null || existing.isEmpty()) return;
        boolean leader = existing.stream()
                .anyMatch(m -> m.isLeadership() && caller.getId() != null && caller.getId().equals(m.getUserId()));
        if (!leader) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Este projeto já tem time cadastrado. Só a liderança do projeto (ou um admin) pode reimportá-lo.");
        }
    }

    /** Papéis que podem cadastrar equipes: Agile Master (e o Scrum Master, mesmo cargo) e People Lead. */
    private static final Set<String> TEAM_MANAGER_ROLE_KEYS = Set.of("AGILE_MASTER", "SCRUM_MASTER", "PEOPLE_LEAD");

    /** Permissão "Pode criar equipes", dada por um administrador (Fase 3: o cargo deixou de liberar isso). Opcional em testes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserPermissionService userPermissionService;

    static boolean isTeamManagerRow(ProjectMemberRole row) {
        return row != null && row.getRoleKey() != null
                && TEAM_MANAGER_ROLE_KEYS.contains(row.getRoleKey().toUpperCase(java.util.Locale.ROOT));
    }

    /**
     * A linha do roster é desta pessoa? Vínculo explícito (userId), e-mail ou conta do Jira. Nome NÃO conta:
     * User.name é editável, e a regra decide quem gerencia equipe; um homônimo do Agile Master não pode herdar o poder dele.
     */
    static boolean rowMatchesUser(ProjectMemberRole row, User user) {
        if (row == null || user == null) return false;
        if (user.getId() != null && user.getId().equals(row.getUserId())) return true;
        if (notBlank(user.getEmail()) && notBlank(row.getEmail()) && user.getEmail().trim().equalsIgnoreCase(row.getEmail().trim())) return true;
        if (notBlank(user.getJiraAccountId()) && notBlank(row.getJiraAccountId()) && user.getJiraAccountId().trim().equals(row.getJiraAccountId().trim())) return true;
        return false;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * Quem pode criar/importar equipes: ADMIN, quem tem a permissão "Pode criar equipes" (dada por um admin) ou quem já
     * é Agile Master/People Lead (com liderança) de alguma equipe. O cargo não conta (Fase 3 dos papéis).
     */
    boolean canManageTeams(User user) {
        if (user == null) return false;
        if ("ADMIN".equalsIgnoreCase(user.getRole())) return true;
        if (userPermissionService != null && userPermissionService.has(user, UserPermissionService.CRIAR_EQUIPES)) return true;
        List<ProjectMemberRole> rows = new ArrayList<>();
        if (user.getId() != null) rows.addAll(projectMemberRoleRepository.findByUserId(user.getId()));
        if (notBlank(user.getEmail())) rows.addAll(projectMemberRoleRepository.findByEmailIgnoreCase(user.getEmail().trim()));
        return rows.stream().anyMatch(JiraProfieldsService::isTeamManagerLeadershipRow);
    }

    /**
     * Mesmo critério de liderança do gating de squad (SquadAccessService/UserProjectResolverService): a linha precisa
     * ter isLeadership=true, não só uma roleKey de AM/PL. Linhas criadas por convite/join nunca são liderança, então
     * um nome de papel "Agile Master" digitado num convite não vira poder de gerir equipes.
     */
    static boolean isTeamManagerLeadershipRow(ProjectMemberRole row) {
        return isTeamManagerRow(row) && row.isLeadership();
    }

    /** Papel {nome, chave} com que o fundador de uma equipe manual entra: o que ele já tem como AM/PL. */
    private String[] founderRoleFor(User user) {
        List<ProjectMemberRole> rows = new ArrayList<>();
        if (user.getId() != null) rows.addAll(projectMemberRoleRepository.findByUserId(user.getId()));
        if (notBlank(user.getEmail())) rows.addAll(projectMemberRoleRepository.findByEmailIgnoreCase(user.getEmail().trim()));
        boolean agile = rows.stream().anyMatch(r -> r.isLeadership() && r.getRoleKey() != null
                && ("AGILE_MASTER".equalsIgnoreCase(r.getRoleKey()) || "SCRUM_MASTER".equalsIgnoreCase(r.getRoleKey())));
        boolean people = rows.stream().anyMatch(r -> r.isLeadership() && "PEOPLE_LEAD".equalsIgnoreCase(r.getRoleKey()));
        if (agile) return new String[] {"Agile Master", "AGILE_MASTER"};
        if (people) return new String[] {"People Lead", "PEOPLE_LEAD"};
        return new String[] {RoleNames.SEM_PAPEL, RoleNames.SEM_PAPEL_KEY};
    }

    /** Pode importar esta equipe: gerencia equipes em geral, ou o Jira lista a pessoa como AM/PL nela. */
    private boolean canImportTeam(User user, List<ProjectMemberRole> jiraMembers) {
        if (canManageTeams(user)) return true;
        return jiraMembers.stream().anyMatch(m -> isTeamManagerRow(m) && rowMatchesUser(m, user));
    }

    private static final String TEAM_MANAGER_ONLY_MESSAGE =
            "Só Agile Master ou People Lead cadastram equipes. Peça a quem lidera o seu time para importá-lo, ou use um link de convite.";

    /** Cargos sem governança: qualquer um pode ser escolhido na prévia da importação. */
    private static final Set<String> SELF_ASSIGNABLE_ROLES = Set.of(
            "DEVELOPER", "DESENVOLVEDOR(A)", "QA", "ANALISTA DE QA", "DESIGNER", "UX", "SME", "STAKEHOLDER / OBSERVADOR",
            "SEM PAPEL DEFINIDO");

    /**
     * Cargos que quem importa pode dar a si mesmo na prévia, além dos sem governança. Quem chega aqui já passou em
     * canImportTeam (administrador, "Pode criar equipes" ou Agile Master/People Lead no Jira), então não é promoção de terceiros.
     */
    private static final Set<String> SELF_LEADERSHIP_ROLES = Set.of("AGILE MASTER", "SCRUM MASTER", "PEOPLE LEAD", "PRODUCT OWNER");

    /**
     * Confirma a importação com as escolhas do usuário na prévia. Reconsulta o Jira (fonte de verdade) e só aceita:
     * (1) editar campos do projeto; (2) escolher QUAIS pessoas entram — somente pessoas que o Jira devolveu;
     * (3) trocar o cargo para um cargo sem governança, ou manter exatamente o cargo de liderança que o Jira trouxe
     * (liderança de terceiros não muda pela prévia); (4) marcar "sou eu" numa pessoa ainda sem conta vinculada e dar a si
     * mesmo o cargo que tem na squad. Quem importa e não está na lista entra com o cargo que escolheu (padrão: sem papel).
     */
    public ProjectDetailDto confirmImportFromProfields(String domain, String projectKey, String token,
                                                       com.agilespace.backend.dto.ProjectImportConfirmRequest request, User creator) {
        if (request == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Dados da importação ausentes");
        }
        requireCanOverwriteProject(projectKey, creator);
        ProfieldsSnapshot base = fetchProfieldsSnapshot(domain, projectKey, token, creator, false);
        if (creator != null && !canImportTeam(creator, base.members())) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN, TEAM_MANAGER_ONLY_MESSAGE);
        }
        ProfieldsSnapshot applied = applyConfirmation(base, request, creator);
        return persistImport(applied.project(), applied.members(), base.members());
    }


    /** Parte pura da confirmação: aplica edições e seleção sobre o que o Jira devolveu. Sem acesso a banco ou rede. */
    ProfieldsSnapshot applyConfirmation(ProfieldsSnapshot snapshot, com.agilespace.backend.dto.ProjectImportConfirmRequest request, User creator) {
        String cleanKey = snapshot.project().getId();
        ProjectConfig project = snapshot.project();

        // Campos editados na prévia (vazio = não informado)
        project.setSegmentName(blankToNull(request.getSegmentName()));
        project.setTribeName(blankToNull(request.getTribeName()));
        project.setLocality(blankToNull(request.getLocality()));
        project.setVicePresident(blankToNull(request.getVicePresident()));
        project.setVpArea(blankToNull(request.getVpArea()));
        project.setStatus(blankToNull(request.getStatus()));
        project.setCreationDate(blankToNull(request.getCreationDate()));
        if (request.getName() != null && !request.getName().isBlank()) {
            project.setName(request.getName().trim());
        }

        Map<String, ProjectMemberRole> byAccount = new HashMap<>();
        Map<String, ProjectMemberRole> byEmail = new HashMap<>();
        for (ProjectMemberRole m : snapshot.members()) {
            if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) byAccount.putIfAbsent(m.getJiraAccountId(), m);
            if (m.getEmail() != null && !m.getEmail().isBlank()) byEmail.putIfAbsent(m.getEmail().toLowerCase(java.util.Locale.ROOT), m);
        }

        List<ProjectMemberRole> chosen = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        boolean creatorLinked = false;
        for (com.agilespace.backend.dto.ProjectImportConfirmRequest.Member req :
                request.getMembers() == null ? List.<com.agilespace.backend.dto.ProjectImportConfirmRequest.Member>of() : request.getMembers()) {
            ProjectMemberRole base = req.getJiraAccountId() != null ? byAccount.get(req.getJiraAccountId()) : null;
            if (base == null && req.getEmail() != null) base = byEmail.get(req.getEmail().toLowerCase(java.util.Locale.ROOT));
            if (base == null) continue; // pessoa que o Jira não devolveu: não entra
            String dedupe = base.getJiraAccountId() != null ? base.getJiraAccountId() : String.valueOf(base.getEmail());
            if (!taken.add(dedupe)) continue;

            String userId = base.getUserId();
            String rowSource = com.agilespace.backend.domain.MembershipSource.JIRA;
            if (req.isLinkToMe() && creator != null && (userId == null || userId.equals(creator.getId()))
                    && (!base.isLeadership() || rowMatchesUser(base, creator))) {
                if (userId == null) rowSource = com.agilespace.backend.domain.MembershipSource.CLAIM; // "sou eu" na prévia
                userId = creator.getId();
            }
            boolean mine = creator != null && creator.getId() != null && creator.getId().equals(userId);

            String requestedRole = req.getRoleName() == null ? "" : req.getRoleName().trim();
            String finalRole = RoleNames.canonical(base.getRoleName());
            if (!requestedRole.isEmpty()) {
                String requestedUpper = requestedRole.toUpperCase(java.util.Locale.ROOT);
                boolean sameAsJira = requestedRole.equalsIgnoreCase(base.getRoleName());
                boolean selfAssignable = SELF_ASSIGNABLE_ROLES.contains(requestedUpper);
                boolean ownLeadership = mine && SELF_LEADERSHIP_ROLES.contains(requestedUpper);
                if (sameAsJira || selfAssignable || ownLeadership) finalRole = RoleNames.canonical(requestedRole);
            }
            String upper = finalRole.toUpperCase(java.util.Locale.ROOT);
            if (creator != null && creator.getId().equals(userId)) creatorLinked = true;

            chosen.add(ProjectMemberRole.builder()
                    .projectId(cleanKey)
                    .roleName(finalRole)
                    .roleKey(RoleNames.keyOf(finalRole))
                    .jiraAccountId(base.getJiraAccountId())
                    .displayName(base.getDisplayName())
                    .email(base.getEmail())
                    .avatarUrl(base.getAvatarUrl())
                    .userId(userId)
                    .isLeadership(LEADERSHIP_ROLE_NAMES.contains(upper))
                    .source(rowSource)
                    .build());
        }

        if (creator != null && !creatorLinked) {
            String own = request.getCreatorRoleName() == null ? "" : request.getCreatorRoleName().trim();
            String ownUpper = own.toUpperCase(java.util.Locale.ROOT);
            boolean ownAllowed = !own.isEmpty() && (SELF_ASSIGNABLE_ROLES.contains(ownUpper) || SELF_LEADERSHIP_ROLES.contains(ownUpper));
            String creatorRole = ownAllowed ? RoleNames.canonical(own) : RoleNames.SEM_PAPEL;
            chosen.add(ProjectMemberRole.builder()
                    .projectId(cleanKey)
                    .roleName(creatorRole)
                    .roleKey(ownAllowed ? RoleNames.keyOf(creatorRole) : RoleNames.SEM_PAPEL_KEY)
                    .jiraAccountId(creator.getJiraAccountId())
                    .displayName(creator.getName())
                    .email(creator.getEmail())
                    .userId(creator.getId())
                    .isLeadership(ownAllowed && LEADERSHIP_ROLE_NAMES.contains(creatorRole.toUpperCase(java.util.Locale.ROOT)))
                    .source(com.agilespace.backend.domain.MembershipSource.MANUAL)
                    .build());
        }

        // "Pessoas no time" não é digitado: é quantas pessoas sem cargo de liderança entram.
        project.setDevTeamSize((int) chosen.stream().filter(m -> !m.isLeadership()).count());
        return new ProfieldsSnapshot(project, chosen);
    }

    /**
     * Dry-run do sync: consulta o Profields, monta projeto + membros (inclusive vínculo com usuários
     * já cadastrados e fallback Agile Master do criador) e devolve o DTO SEM gravar nada.
     * Usado pelo onboarding pra o usuário conferir o que vai entrar antes de confirmar.
     */
    public ProjectDetailDto previewProjectFromProfields(String domain, String projectKey, String token, User creator) {
        ProfieldsSnapshot snapshot = fetchProfieldsSnapshot(domain, projectKey, token, creator, false);
        ProjectDetailDto dto = toDetailDto(snapshot.project(), snapshot.members());
        dto.setCanImport(creator == null || canImportTeam(creator, snapshot.members()));
        return dto;
    }

    record ProfieldsSnapshot(ProjectConfig project, List<ProjectMemberRole> members) {}

    /**
     * Busca o projeto no Profields e monta as entidades em memória. Não persiste.
     */
    private ProfieldsSnapshot fetchProfieldsSnapshot(String domain, String projectKey, String token, User creator) {
        return fetchProfieldsSnapshot(domain, projectKey, token, creator, true);
    }

    private ProfieldsSnapshot fetchProfieldsSnapshot(String domain, String projectKey, String token, User creator, boolean creatorFallback) {
        if (token == null || token.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Token do Jira é obrigatório para sincronizar o projeto");
        }

        String cleanDomain = (domain != null && !domain.isBlank())
                ? JiraService.cleanDomain(domain)
                : "jira.empresa.com.br";
        String cleanKey = projectKey == null ? "" : projectKey.trim().toUpperCase();
        // Chave vai para o caminho da URL do Jira: só letras, números e "_" (nada de "/", "?", ".." etc.).
        if (!cleanKey.matches("[A-Z0-9_]{1,50}")) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Chave de projeto inválida");
        }
        try {
            jiraService.assertNotBlockedHost(java.net.URI.create("https://" + cleanDomain));
        } catch (IllegalArgumentException e) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        log.info("Consultando Profields para projeto {} no domínio {}", cleanKey, cleanDomain);

        JsonNode rootNode;
        String jiraProjectName = null;
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("Authorization", "Bearer " + token.trim());
            headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AgileSpace/1.0");
            HttpEntity<Void> entity = new HttpEntity<>(headers);

            String url = "https://" + cleanDomain + "/rest/profields/api/2.0/layouts/projects/" + cleanKey + "?expand=predefined";
            ResponseEntity<String> response = jiraGet(url, entity);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                throw new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.BAD_GATEWAY, "Jira Profields retornou resposta inválida para o projeto " + cleanKey);
            }
            rootNode = objectMapper.readTree(response.getBody());
            jiraProjectName = fetchJiraProjectName(entity, cleanDomain, cleanKey);
            JsonNode valuesNode = fetchProfieldsValues(entity, cleanDomain, cleanKey);
            if (valuesNode != null) {
                log.debug("Profields {}: forma da resposta de valores: {}", cleanKey, describeShapeWithTypes(valuesNode));
                rootNode = toSyntheticFields(rootNode, valuesNode);
            }
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Falha ao consultar projeto {} no Profields: {}", cleanKey, e.getClass().getSimpleName());
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Não foi possível obter dados do Profields para o projeto " + cleanKey + ": " + jiraFailureReason(e), e);
        }

        ProjectConfig project = parseProfieldsJson(cleanKey, rootNode);
        // O Jira guarda o nome do projeto ("Projeto X - Y") separado da chave (DDWMISSI). Só sobrescreve se o
        // nome atual ainda é a própria chave (ou vazio): não desfaz um nome que alguém já ajustou no sistema.
        if (jiraProjectName != null && !jiraProjectName.isBlank()
                && (project.getName() == null || project.getName().isBlank() || project.getName().equalsIgnoreCase(cleanKey))) {
            project.setName(jiraProjectName.trim());
        }
        List<ProjectMemberRole> members = parseProfieldsMembers(cleanKey, rootNode);
        if (members.isEmpty()) {
            // O layout do Profields traz só as definições dos campos (sem valores), então não há pessoas ali.
            // Usa a mesma descoberta do importador do admin: papéis do projeto, grupos, líderes e atividade recente.
            members = new ArrayList<>(discoverMembersFromJira(cleanDomain, cleanKey, token));
        }
        // Diagnóstico: só rótulos/estrutura, sem valores. Ajuda a mapear campos que o parser não reconheceu.
        Map<String, JsonNode> receivedFields = new HashMap<>();
        collectFields(rootNode, receivedFields);
        log.debug("Profields {}: rotulos de campo recebidos: {}", cleanKey, receivedFields.keySet());
        log.debug("Profields {}: estrutura recebida: {}", cleanKey, describeStructure(rootNode));
        log.debug("Profields {}: segmento={} tribo={} localidade={} vp={} status={} devTeam={} membros={}",
                cleanKey, project.getSegmentName() != null, project.getTribeName() != null,
                project.getLocality() != null, project.getVpArea() != null, project.getStatus() != null,
                project.getDevTeamSize(), members.size());

        members = dropNonPeople(members, cleanKey, project.getName(), jiraProjectName);
        members = dedupeMembers(members);
        embedAvatars(members, cleanDomain, token);

        for (ProjectMemberRole m : members) {
            // Tenta vincular com usuário do banco se já existir: pelo e-mail e, quando o Jira não devolve e-mail
            // (ele pode ficar oculto), pela conta do Jira. Nome nunca vincula.
            findRegisteredUser(m).ifPresent(u -> {
                m.setUserId(u.getId());
                // Conta que já existia e entra no roster: sem cargo, recebe a role do Jira (nunca sobrescreve).
                if (cargoPreenchimento != null) {
                    cargoPreenchimento.preencherSeVazio(u, m.getRoleName(), "importação do Profields " + cleanKey);
                }
            });
        }

        if (creatorFallback && creator != null && members.stream().noneMatch(m -> creator.getId().equals(m.getUserId()))) {
            log.warn("Usuário {} disparou o sync do projeto {} mas não bateu com nenhum membro retornado pelo Profields — vinculando como Agile Master fallback pra não travar o onboarding.",
                    creator.getId(), cleanKey);
            members.add(ProjectMemberRole.builder()
                    .projectId(cleanKey)
                    .roleName("Agile Master")
                    .roleKey("AGILE_MASTER")
                    .jiraAccountId(creator.getJiraAccountId())
                    .displayName(creator.getName())
                    .email(creator.getEmail())
                    .userId(creator.getId())
                    .isLeadership(true)
                    .source(com.agilespace.backend.domain.MembershipSource.MANUAL)
                    .build());
        }

        return new ProfieldsSnapshot(project, members);
    }

    /** Conta já cadastrada desta linha: pelo e-mail e, se não há e-mail, pela conta do Jira. Conta ambígua não vincula. */
    Optional<User> findRegisteredUser(ProjectMemberRole m) {
        try {
            if (notBlank(m.getEmail())) {
                Optional<User> byEmail = userRepository.findByEmail(m.getEmail());
                if (byEmail.isPresent()) return byEmail;
            }
            if (notBlank(m.getJiraAccountId())) return userRepository.findByJiraAccountId(m.getJiraAccountId().trim());
        } catch (org.springframework.dao.IncorrectResultSizeDataAccessException e) {
            log.warn("Mais de uma conta para a mesma pessoa do Jira; vínculo automático ignorado.");
        }
        return Optional.empty();
    }

    /** Motivo curto para o usuário (sem URL nem detalhe de rede). */
    static String jiraFailureReason(Exception e) {
        if (e instanceof org.springframework.web.client.HttpStatusCodeException h) {
            int code = h.getStatusCode().value();
            if (code == 401 || code == 403) return "o Jira recusou o token (HTTP " + code + "). Gere um novo token e tente de novo.";
            if (code == 404) return "projeto não encontrado no Jira (HTTP 404). Confira a chave.";
            if (code == 429) return "o Jira limitou as requisições (HTTP 429). Aguarde um minuto.";
            return "o Jira respondeu HTTP " + code + ".";
        }
        return JiraService.describe(e);
    }

    /**
     * Retorna os detalhes de um projeto cadastrado.
     */
    @Transactional(readOnly = true)
    public Optional<ProjectDetailDto> getProjectDetails(String projectKey) {
        String key = projectKey.trim().toUpperCase();
        return projectConfigRepository.findById(key)
                .map(project -> {
                    List<ProjectMemberRole> members = projectMemberRoleRepository.findByProjectId(key);
                    return toDetailDto(project, members);
                });
    }

    /**
     * Lista todos os projetos cadastrados.
     */
    @Transactional(readOnly = true)
    public List<ProjectDetailDto> getAllProjects() {
        Map<String, List<ProjectMemberRole>> byProject = projectMemberRoleRepository.findAll().stream()
                .collect(Collectors.groupingBy(ProjectMemberRole::getProjectId));
        return projectConfigRepository.findAllByOrderBySegmentNameAscNameAsc().stream()
                .map(project -> toDetailDto(project, byProject.getOrDefault(project.getId(), List.of())))
                .collect(Collectors.toList());
    }

    /**
     * Retorna a hierarquia completa: Segmento -> Tribos -> Projetos.
     */
    @Transactional(readOnly = true)
    public List<SegmentHierarchyDto> getSegmentHierarchy() {
        List<ProjectConfig> all = projectConfigRepository.findAllByOrderBySegmentNameAscNameAsc();
        Map<String, Long> leadersByProject = projectMemberRoleRepository.findAll().stream()
                .filter(ProjectMemberRole::isLeadership)
                .collect(Collectors.groupingBy(ProjectMemberRole::getProjectId, Collectors.counting()));

        // Agrupa por Segmento
        Map<String, List<ProjectConfig>> bySegment = all.stream()
                .collect(Collectors.groupingBy(
                        p -> (p.getSegmentName() != null && !p.getSegmentName().isBlank()) ? p.getSegmentName() : "Segmento Geral",
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        List<SegmentHierarchyDto> hierarchy = new ArrayList<>();

        for (Map.Entry<String, List<ProjectConfig>> segEntry : bySegment.entrySet()) {
            String segmentName = segEntry.getKey();
            List<ProjectConfig> segProjects = segEntry.getValue();

            // Agrupa por Tribo
            Map<String, List<ProjectConfig>> byTribe = segProjects.stream()
                    .collect(Collectors.groupingBy(
                            p -> (p.getTribeName() != null && !p.getTribeName().isBlank()) ? p.getTribeName() : "Geral",
                            LinkedHashMap::new,
                            Collectors.toList()
                    ));

            List<SegmentHierarchyDto.TribeGroupDto> tribeGroups = new ArrayList<>();
            for (Map.Entry<String, List<ProjectConfig>> tribeEntry : byTribe.entrySet()) {
                String tribeName = tribeEntry.getKey();
                List<SegmentHierarchyDto.ProjectSummaryDto> projectSummaries = tribeEntry.getValue().stream()
                        .map(p -> {
                            int totalLeaders = leadersByProject.getOrDefault(p.getId(), 0L).intValue();
                            return SegmentHierarchyDto.ProjectSummaryDto.builder()
                                    .id(p.getId())
                                    .name(p.getName())
                                    .status(p.getStatus())
                                    .devTeamSize(p.getDevTeamSize())
                                    .locality(p.getLocality())
                                    .totalLeaders(totalLeaders)
                                    .build();
                        })
                        .collect(Collectors.toList());

                tribeGroups.add(SegmentHierarchyDto.TribeGroupDto.builder()
                        .tribeName(tribeName)
                        .projects(projectSummaries)
                        .build());
            }

            hierarchy.add(SegmentHierarchyDto.builder()
                    .segmentName(segmentName)
                    .tribes(tribeGroups)
                    .build());
        }

        return hierarchy;
    }

    /**
     * Parser do JSON do Profields para extrair os dados gerais e regras de fluxo.
     */
    private ProjectConfig parseProfieldsJson(String projectKey, JsonNode root) {
        ProjectConfig project = projectConfigRepository.findById(projectKey)
                .orElse(ProjectConfig.builder().id(projectKey).name(projectKey).build());

        project.setProfieldsRawJson(root.toString());

        // Profields Layout contém "fields" ou "sections"
        Map<String, JsonNode> fieldMap = new HashMap<>();
        collectFields(root, fieldMap);
        Map<String, JsonNode> norm = normalizeKeys(fieldMap);

        // 1. Informações Gerais (rótulos comparados sem acento/caixa/pontuação, com sinônimos)
        JsonNode segment = findField(norm, "Segmento Projeto", "Segmento do Projeto", "Segmento");
        if (segment != null) project.setSegmentName(extractTextValue(segment));
        JsonNode locality = findField(norm, "Localidade", "Localização", "Local");
        if (locality != null) project.setLocality(extractTextValue(locality));
        JsonNode tribe = findField(norm, "Tribo", "Tribe", "Tribo do Projeto");
        if (tribe != null) project.setTribeName(extractTextValue(tribe));
        JsonNode vicePresident = findField(norm, "Vice-Presidente", "Vice Presidente", "Vice-Presidência");
        if (vicePresident != null) project.setVicePresident(extractUserOrText(vicePresident));
        JsonNode vpArea = findField(norm, "VP", "Área VP", "Area do VP", "VP Área");
        if (vpArea != null) project.setVpArea(extractTextValue(vpArea));

        // 2. Status e Números
        JsonNode devTeamNode = findField(norm, "Dev Team", "Número de Pessoas no DevTeam", "Numero de Pessoas no Dev Team", "DevTeam");
        if (devTeamNode != null) project.setDevTeamSize(extractNumericValue(devTeamNode));
        JsonNode statusNode = findField(norm, "Status Projeto", "Status do Projeto", "Status");
        if (statusNode != null) project.setStatus(extractTextValue(statusNode));
        JsonNode created = findField(norm, "Data de Criação", "Data Criação", "Criado em");
        if (created != null) project.setCreationDate(extractTextValue(created));

        // 3. Campos de Validações de Fluxo
        if (fieldMap.containsKey("Documentação Automática TDN")) {
            project.setAutoTdnDoc(extractBooleanValue(fieldMap.get("Documentação Automática TDN")));
        }
        if (fieldMap.containsKey("Desativar Sub-tarefa Automática")) {
            project.setDisableAutoSubtasks(extractBooleanValue(fieldMap.get("Desativar Sub-tarefa Automática")));
        }
        if (fieldMap.containsKey("Cria sub-tarefa específica")) {
            project.setSpecificSubtasks(extractTextValue(fieldMap.get("Cria sub-tarefa específica")));
        }
        if (fieldMap.containsKey("Expedição SAAS")) {
            project.setSaasExpedition(extractBooleanValue(fieldMap.get("Expedição SAAS")));
        }
        if (fieldMap.containsKey("Expedição Exclusiva Engenharia")) {
            project.setEngineeringOnlyExpedition(extractBooleanValue(fieldMap.get("Expedição Exclusiva Engenharia")));
        }
        if (fieldMap.containsKey("Apontamento Opcional")) {
            project.setOptionalWorklog(extractBooleanValue(fieldMap.get("Apontamento Opcional")));
        }

        return project;
    }

    /**
     * Parser para extrair as Pessoas e seus papéis no Profields.
     */
    private List<ProjectMemberRole> parseProfieldsMembers(String projectKey, JsonNode root) {
        List<ProjectMemberRole> members = new ArrayList<>();
        Map<String, JsonNode> fieldMap = new HashMap<>();
        collectFields(root, fieldMap);
        Map<String, JsonNode> norm = normalizeKeys(fieldMap);

        // Mapeamento dos papéis oficiais
        Map<String, String> roleDefinitions = new LinkedHashMap<>();
        roleDefinitions.put("Agile Master", "AGILE_MASTER");
        roleDefinitions.put("Agile Coach", "AGILE_COACH");
        roleDefinitions.put("Product Owner", "PRODUCT_OWNER");
        roleDefinitions.put("Product Manager", "PRODUCT_MANAGER");
        roleDefinitions.put("People Lead", "PEOPLE_LEAD");
        roleDefinitions.put("Tribe Lead", "TRIBE_LEAD");
        roleDefinitions.put("Team Lead", "TEAM_LEAD");
        roleDefinitions.put("Arquiteto Digital", "DIGITAL_ARCHITECT");

        for (Map.Entry<String, String> entry : roleDefinitions.entrySet()) {
            String roleName = entry.getKey();
            String roleKey = entry.getValue();

            JsonNode valNode = findField(norm, roleName, roleName + "s", roleName.replace(" ", "-"));
            if (valNode != null) {
                List<MemberExtracted> extracted = extractUsersFromNode(valNode);
                for (MemberExtracted m : extracted) {
                    members.add(ProjectMemberRole.builder()
                            .projectId(projectKey)
                            .roleName(roleName)
                            .roleKey(roleKey)
                            .jiraAccountId(m.accountId)
                            .displayName(m.displayName)
                            .email(m.email)
                            .avatarUrl(m.avatarUrl)
                            .isLeadership(true)
                            .build());
                }
            }
        }

        return members;
    }



    /**
     * Descobre as pessoas do time pela API padrão do Jira (mesma lógica do importador do admin) e converte em
     * papéis de projeto. Falha silenciosa: sem pessoas, o chamador cai no fallback de Agile Master.
     */
    private List<ProjectMemberRole> discoverMembersFromJira(String domain, String projectKey, String token) {
        try {
            com.agilespace.backend.dto.JiraSyncRequest request = new com.agilespace.backend.dto.JiraSyncRequest();
            request.setProjectKey(projectKey);
            request.setJiraDomain(domain);
            request.setToken(token.trim());
            com.agilespace.backend.dto.JiraProjectPreviewDto preview = jiraAdminService.previewProject(request);
            List<ProjectMemberRole> found = new ArrayList<>();
            if (preview != null && preview.getMembers() != null) {
                for (com.agilespace.backend.dto.JiraMemberCandidateDto c : preview.getMembers()) {
                    String role = RoleNames.canonical(c.getRole());
                    found.add(ProjectMemberRole.builder()
                            .projectId(projectKey)
                            .roleName(role)
                            .roleKey(RoleNames.keyOf(role))
                            .jiraAccountId(c.getJiraAccountId())
                            .displayName(c.getDisplayName())
                            .email(c.getEmail())
                            .avatarUrl(c.getAvatarUrl())
                            .isLeadership(LEADERSHIP_ROLE_NAMES.contains(role.toUpperCase(java.util.Locale.ROOT)))
                            .build());
                }
            }
            log.info("Profields {}: {} pessoa(s) descobertas pela API padrão do Jira", projectKey, found.size());
            return found;
        } catch (Exception e) {
            log.warn("Profields {}: não foi possível descobrir pessoas pela API padrão do Jira: {}", projectKey, e.getMessage());
            return Collections.emptyList();
        }
    }




    /** Foto maior que isso é descartada (o 48x48 do Jira costuma ter poucos KB). */
    static final int MAX_AVATAR_BYTES = 40_000;

    /**
     * Converte a imagem baixada do Jira em data URI. Null se não for imagem ou passar do limite de tamanho.
     */
    static String toDataUri(byte[] body, org.springframework.http.MediaType contentType) {
        if (body == null || body.length == 0 || body.length > MAX_AVATAR_BYTES) return null;
        if (contentType == null || !"image".equals(contentType.getType())) return null;
        return "data:" + contentType.getType() + "/" + contentType.getSubtype() + ";base64,"
                + java.util.Base64.getEncoder().encodeToString(body);
    }

    /**
     * A foto do Jira só abre com login (o navegador não consegue carregar a URL direto). Baixa cada uma com o token de
     * quem está importando e guarda como imagem embutida, para todo o time ver sem precisar de token. Em paralelo e
     * com limite de tempo; quem falhar fica sem foto (iniciais).
     */
    private void embedAvatars(List<ProjectMemberRole> members, String domain, String token) {
        List<ProjectMemberRole> withUrl = members.stream()
                .filter(m -> !isBlank(m.getAvatarUrl()) && m.getAvatarUrl().startsWith("http"))
                .toList();
        // Quem não tem URL válida não deve ficar com um endereço que o navegador não consegue abrir.
        members.stream().filter(m -> !isBlank(m.getAvatarUrl()) && !m.getAvatarUrl().startsWith("http") && !m.getAvatarUrl().startsWith("data:"))
                .forEach(m -> m.setAvatarUrl(null));
        if (withUrl.isEmpty()) return;

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(Math.min(8, withUrl.size()));
        try {
            List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
            for (ProjectMemberRole m : withUrl) {
                String url = m.getAvatarUrl();
                futures.add(pool.submit(() -> fetchAvatarDataUri(domain, token, url)));
            }
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(12);
            for (int i = 0; i < withUrl.size(); i++) {
                String dataUri = null;
                try {
                    long remaining = Math.max(1, deadline - System.nanoTime());
                    dataUri = futures.get(i).get(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (Exception ignored) {
                    futures.get(i).cancel(true);
                }
                withUrl.get(i).setAvatarUrl(dataUri);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private String fetchAvatarDataUri(String domain, String token, String url) {
        try {
            ResponseEntity<?> r = jiraService.getAttachment(domain, token, url);
            if (r.getStatusCode().is2xxSuccessful() && r.getBody() instanceof byte[] bytes) {
                return toDataUri(bytes, r.getHeaders().getContentType());
            }
        } catch (Exception e) {
            log.debug("Avatar não baixado: {}", e.getMessage());
        }
        return null;
    }

    /** Nome do projeto no Jira (campo "name" de /rest/api/2/project/{key}); null se não for possível ler. */
    private String fetchJiraProjectName(HttpEntity<Void> entity, String domain, String key) {
        try {
            ResponseEntity<String> r = jiraGet("https://" + domain + "/rest/api/2/project/" + key, entity);
            JsonNode n = objectMapper.readTree(r.getBody());
            return n.hasNonNull("name") ? n.get("name").asText() : null;
        } catch (Exception e) {
            log.warn("Profields {}: não foi possível ler o nome do projeto no Jira: {}", key, e.getMessage());
            return null;
        }
    }

    /**
     * A mesma pessoa pode vir mais de uma vez (campo do Profields + atividade em issues, ou contas Jira com id
     * diferente e o mesmo e-mail). Junta por e-mail (sem caixa) ou nome normalizado e fica com o cargo de maior
     * prioridade: liderança > cargo específico > Developer.
     */
    /**
     * Tira da lista o que o Jira devolveu mas não é pessoa: (1) entrada sem e-mail cujo nome é o do próprio projeto/squad
     * ou a chave (o objeto "project" das issues lido como usuário); (2) caixa compartilhada/serviço (engenharia.vd) e conta
     * de aplicativo, que ficam de fora do acesso até alguém revisar e cadastrar à mão. Pessoa real nunca é barrada: o filtro
     * olha só a parte local do e-mail e o usuário, e só sem e-mail ou com prefixo de área.
     */
    static List<ProjectMemberRole> dropNonPeople(List<ProjectMemberRole> in, String projectKey, String... projectNames) {
        List<ProjectMemberRole> out = new ArrayList<>();
        java.util.Set<String> labels = new HashSet<>();
        if (projectKey != null) labels.add(PersonIdentity.nameKey(projectKey));
        for (String n : projectNames) if (n != null && !n.isBlank()) labels.add(PersonIdentity.nameKey(n));
        for (ProjectMemberRole m : in) {
            boolean noEmail = isBlank(m.getEmail());
            boolean projectLike = noEmail && (labels.contains(PersonIdentity.nameKey(m.getDisplayName()))
                    || labels.contains(PersonIdentity.nameKey(m.getJiraAccountId())));
            boolean shared = JiraAdminService.looksLikeSharedMailbox(m.getEmail(), m.getJiraAccountId()) && !m.isLeadership();
            if (projectLike || shared) {
                log.warn("Importação do time {}: '{}' ({}) ignorado(a) por não parecer pessoa ({}); precisa de revisão, cadastre à mão se for pessoa.",
                        projectKey, m.getDisplayName(), m.getJiraAccountId(), projectLike ? "nome do projeto" : "caixa compartilhada/serviço");
                continue;
            }
            out.add(m);
        }
        return out;
    }

    static List<ProjectMemberRole> dedupeMembers(List<ProjectMemberRole> in) {
        List<ProjectMemberRole> out = new ArrayList<>();
        for (ProjectMemberRole m : in) {
            ProjectMemberRole existing = null;
            for (ProjectMemberRole o : out) {
                if (samePerson(o, m)) { existing = o; break; }
            }
            if (existing == null) {
                out.add(m);
                continue;
            }
            ProjectMemberRole keep = rank(m) > rank(existing) ? m : existing;
            ProjectMemberRole other = keep == m ? existing : m;
            if (isBlank(keep.getEmail())) keep.setEmail(other.getEmail());
            if (isBlank(keep.getJiraAccountId())) keep.setJiraAccountId(other.getJiraAccountId());
            if (isBlank(keep.getAvatarUrl())) keep.setAvatarUrl(other.getAvatarUrl());
            if (keep.getUserId() == null) keep.setUserId(other.getUserId());
            out.set(out.indexOf(existing), keep);
        }
        return out;
    }

    private static boolean samePerson(ProjectMemberRole a, ProjectMemberRole b) {
        if (!isBlank(a.getEmail()) && !isBlank(b.getEmail()) && a.getEmail().trim().equalsIgnoreCase(b.getEmail().trim())) return true;
        if (!isBlank(a.getJiraAccountId()) && a.getJiraAccountId().equals(b.getJiraAccountId())) return true;
        String na = normalizeLabel(a.getDisplayName());
        return !na.isEmpty() && na.equals(normalizeLabel(b.getDisplayName()));
    }

    private static int rank(ProjectMemberRole m) {
        if (isTeamManagerRow(m)) return 4; // AM/PL não podem sumir porque a pessoa também é PO/Team Lead
        if (m.isLeadership()) return 3;
        return "DEVELOPER".equalsIgnoreCase(m.getRoleKey()) ? 1 : 2;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    /** Endpoint de valores do Profields: GET /rest/profields/api/2.0/values/projects/{key} (lista de valores por campo). */
    private JsonNode fetchProfieldsValues(HttpEntity<Void> entity, String domain, String key) {
        try {
            String url = "https://" + domain + "/rest/profields/api/2.0/values/projects/" + key;
            ResponseEntity<String> r = jiraGet(url, entity);
            if (!r.getStatusCode().is2xxSuccessful() || r.getBody() == null) return null;
            return objectMapper.readTree(r.getBody());
        } catch (Exception e) {
            log.warn("Profields {}: não foi possível ler os valores dos campos: {}", key, e.getMessage());
            return null;
        }
    }

    /**
     * Junta layout (definições dos campos) com valores num JSON simples [{name, value}] que o parser entende.
     * O valor é associado ao campo pelo nome embutido no próprio item ou pelo id (fieldId / field.id / customFieldId)
     * cruzado com os ids do layout.
     */
    JsonNode toSyntheticFields(JsonNode layout, JsonNode values) {
        Map<String, String> nameById = new HashMap<>();
        indexLayoutFieldIds(layout, nameById);

        com.fasterxml.jackson.databind.node.ArrayNode out = objectMapper.createArrayNode();
        collectValueItems(values, nameById, out, 0);
        return out;
    }

    private void indexLayoutFieldIds(JsonNode node, Map<String, String> nameById) {
        if (node == null) return;
        if (node.isObject()) {
            JsonNode field = node.get("field");
            if (field != null && field.isObject() && field.has("name")) {
                String name = field.get("name").asText();
                for (String idKey : List.of("id", "customFieldId")) {
                    if (field.has(idKey) && !field.get(idKey).isNull()) {
                        String id = field.get(idKey).asText();
                        nameById.putIfAbsent(id, name);
                        nameById.putIfAbsent(id.replace("customfield_", ""), name);
                    }
                }
            }
            node.fields().forEachRemaining(e -> indexLayoutFieldIds(e.getValue(), nameById));
        } else if (node.isArray()) {
            for (JsonNode c : node) indexLayoutFieldIds(c, nameById);
        }
    }

    private void collectValueItems(JsonNode node, Map<String, String> nameById, com.fasterxml.jackson.databind.node.ArrayNode out, int depth) {
        if (node == null || depth > 6) return;
        if (node.isArray()) {
            for (JsonNode c : node) collectValueItems(c, nameById, out, depth + 1);
            return;
        }
        if (!node.isObject()) return;

        JsonNode value = null;
        for (String vk : VALUE_KEYS) {
            if (node.has(vk)) { value = node.get(vk); break; }
        }
        if (value != null) {
            String label = null;
            for (String lk : LABEL_KEYS) {
                if (node.has(lk) && node.get(lk).isTextual()) { label = node.get(lk).asText(); break; }
            }
            if (label == null && node.has("field") && node.get("field").isObject() && node.get("field").has("name")) {
                label = node.get("field").get("name").asText();
            }
            if (label == null) {
                for (String idKey : List.of("fieldId", "customFieldId", "id")) {
                    if (node.has(idKey) && !node.get(idKey).isNull()) {
                        String id = node.get(idKey).asText();
                        label = nameById.getOrDefault(id, nameById.get(id.replace("customfield_", "")));
                        if (label != null) break;
                    }
                }
                if (label == null && node.has("field") && node.get("field").isObject()) {
                    JsonNode f = node.get("field");
                    for (String idKey : List.of("id", "customFieldId")) {
                        if (f.has(idKey)) {
                            String id = f.get(idKey).asText();
                            label = nameById.getOrDefault(id, nameById.get(id.replace("customfield_", "")));
                            if (label != null) break;
                        }
                    }
                }
            }
            if (label != null) {
                com.fasterxml.jackson.databind.node.ObjectNode item = objectMapper.createObjectNode();
                item.put("name", label);
                item.set("value", value);
                out.add(item);
                return;
            }
        }
        node.fields().forEachRemaining(e -> {
            if (e.getValue().isContainerNode()) collectValueItems(e.getValue(), nameById, out, depth + 1);
        });
    }

    /** Forma do JSON só com chaves e TIPOS (string/number/object/array/…), nunca conteúdo. */
    static String describeShapeWithTypes(JsonNode root) {
        Set<String> lines = new LinkedHashSet<>();
        walkShape(root, "$", lines, 0);
        String joined = String.join(" ; ", lines);
        return joined.length() > 6000 ? joined.substring(0, 6000) + "…" : joined;
    }

    private static void walkShape(JsonNode node, String path, Set<String> lines, int depth) {
        if (node == null || depth > 8) return;
        if (node.isArray()) {
            lines.add(path + "=array");
            for (JsonNode c : node) walkShape(c, path + "[]", lines, depth + 1);
        } else if (node.isObject()) {
            node.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                String t = v.isTextual() ? "string" : v.isNumber() ? "number" : v.isBoolean() ? "bool" : v.isNull() ? "null" : v.isArray() ? "array" : "object";
                lines.add(path + "." + e.getKey() + "=" + t);
                if (v.isContainerNode()) walkShape(v, path + "." + e.getKey(), lines, depth + 1);
            });
        }
    }

    /** Chaves que costumam guardar o rótulo do campo no layout do Profields. */
    private static final List<String> LABEL_KEYS = List.of("name", "label", "title", "fieldName", "displayName");
    /** Chaves que costumam guardar o valor do campo. */
    private static final List<String> VALUE_KEYS = List.of("value", "values", "text", "displayValue", "selectedValue");

    private void collectFields(JsonNode node, Map<String, JsonNode> fieldMap) {
        if (node == null) return;
        if (node.isObject()) {
            boolean hasValue = VALUE_KEYS.stream().anyMatch(node::has);
            if (hasValue) {
                for (String key : LABEL_KEYS) {
                    JsonNode label = node.get(key);
                    if (label != null && label.isTextual() && !label.asText().isBlank()) {
                        fieldMap.putIfAbsent(label.asText().trim(), node);
                    }
                }
            }
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectFields(child, fieldMap);
            }
        } else if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (entry.getValue().isContainerNode()) {
                    collectFields(entry.getValue(), fieldMap);
                }
            });
        }
    }

    /** "Área do VP:" -> "areadovp": sem acento, caixa, espaço ou pontuação. */
    static String normalizeLabel(String label) {
        if (label == null) return "";
        String decomposed = java.text.Normalizer.normalize(label, java.text.Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Map<String, JsonNode> normalizeKeys(Map<String, JsonNode> fieldMap) {
        Map<String, JsonNode> norm = new LinkedHashMap<>();
        fieldMap.forEach((label, node) -> norm.putIfAbsent(normalizeLabel(label), node));
        return norm;
    }

    private static JsonNode findField(Map<String, JsonNode> norm, String... labels) {
        for (String label : labels) {
            JsonNode node = norm.get(normalizeLabel(label));
            if (node != null) return node;
        }
        return null;
    }

    /**
     * Resumo da forma do JSON do Profields para diagnóstico: caminhos e rótulos de campo, NUNCA valores
     * (os valores podem conter nomes de pessoas). Limitado a ~4000 caracteres.
     */
    static String describeStructure(JsonNode root) {
        Set<String> paths = new LinkedHashSet<>();
        walkStructure(root, "$", paths, 0);
        String joined = String.join(" ; ", paths);
        return joined.length() > 9000 ? joined.substring(0, 9000) + "…" : joined;
    }

    private static void walkStructure(JsonNode node, String path, Set<String> paths, int depth) {
        if (node == null || depth > 20) return;
        if (node.isArray()) {
            for (JsonNode child : node) walkStructure(child, path + "[]", paths, depth + 1);
        } else if (node.isObject()) {
            for (String key : LABEL_KEYS) {
                JsonNode label = node.get(key);
                if (label != null && label.isTextual()) {
                    paths.add(path + "{" + key + "=" + label.asText() + ", chaves=" + keyNames(node) + "}");
                }
            }
            node.fields().forEachRemaining(e -> {
                if (e.getValue().isContainerNode()) walkStructure(e.getValue(), path + "." + e.getKey(), paths, depth + 1);
            });
        }
    }

    private static String keyNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names.toString();
    }

    private String extractTextValue(JsonNode node) {
        if (node == null || node.isNull()) return null;
        for (String key : VALUE_KEYS) {
            if (!node.has(key)) continue;
            String text = textOf(node.get(key));
            if (text != null && !text.isBlank()) return text;
        }
        return node.isTextual() ? node.asText() : null;
    }

    /** Texto de um valor que pode ser string, número, objeto de opção ({name|label|value|displayName}) ou lista deles. */
    private String textOf(JsonNode v) {
        if (v == null || v.isNull()) return null;
        if (v.isTextual() || v.isNumber() || v.isBoolean()) return v.asText();
        if (v.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode item : v) {
                String t = textOf(item);
                if (t != null && !t.isBlank()) parts.add(t);
            }
            return parts.isEmpty() ? null : String.join(", ", parts);
        }
        if (v.isObject()) {
            for (String key : List.of("name", "label", "value", "displayName", "title", "text")) {
                if (v.has(key)) {
                    String t = textOf(v.get(key));
                    if (t != null && !t.isBlank()) return t;
                }
            }
        }
        return null;
    }

    private String extractUserOrText(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.has("value")) {
            JsonNode v = node.get("value");
            if (v.has("displayName")) return v.get("displayName").asText();
            if (v.has("name")) return v.get("name").asText();
            if (v.isTextual()) return v.asText();
        }
        return extractTextValue(node);
    }

    private Integer extractNumericValue(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.has("value")) {
            JsonNode v = node.get("value");
            if (v.isNumber()) return v.asInt();
            try {
                return Integer.parseInt(v.asText().replaceAll("[^0-9]", ""));
            } catch (Exception ignored) {}
        }
        if (node.isNumber()) return node.asInt();
        return null;
    }

    private Boolean extractBooleanValue(JsonNode node) {
        if (node == null || node.isNull()) return null;
        String text = extractTextValue(node);
        if (text != null) {
            String lower = text.trim().toLowerCase();
            return lower.equals("sim") || lower.equals("true") || lower.equals("yes") || lower.equals("1");
        }
        return false;
    }

    private List<MemberExtracted> extractUsersFromNode(JsonNode node) {
        List<MemberExtracted> list = new ArrayList<>();
        if (node == null || node.isNull()) return list;

        JsonNode val = node.has("value") ? node.get("value") : node;
        if (val.isArray()) {
            for (JsonNode item : val) {
                MemberExtracted m = parseSingleUserNode(item);
                if (m != null) list.add(m);
            }
        } else {
            MemberExtracted m = parseSingleUserNode(val);
            if (m != null) list.add(m);
        }
        return list;
    }

    private MemberExtracted parseSingleUserNode(JsonNode node) {
        if (node == null || node.isNull()) return null;
        String accountId = node.has("accountId") ? node.get("accountId").asText() : (node.has("name") ? node.get("name").asText() : null);
        String displayName = node.has("displayName") ? node.get("displayName").asText() : (node.has("name") ? node.get("name").asText() : null);
        String email = node.has("emailAddress") ? node.get("emailAddress").asText() : null;
        String avatarUrl = null;
        if (node.has("avatarUrls") && node.get("avatarUrls").has("48x48")) {
            avatarUrl = node.get("avatarUrls").get("48x48").asText();
        }

        if (displayName == null && node.isTextual()) {
            displayName = node.asText();
        }

        if (displayName != null && !displayName.isBlank()) {
            return new MemberExtracted(accountId, displayName, email, avatarUrl);
        }
        return null;
    }

    private static final Set<String> LEADERSHIP_ROLE_NAMES = Set.of(
            "AGILE MASTER", "AGILE COACH", "PRODUCT OWNER", "PRODUCT MANAGER",
            "PEOPLE LEAD", "TRIBE LEAD", "TEAM LEAD", "TECH LEAD", "SCRUM MASTER"
    );

    /**
     * Cria um projeto do zero, sem depender do Jira — para quem quer começar sem sincronizar nada.
     * O criador (que já gerencia equipes) entra como liderança: Agile Master ou People Lead se já é, senão Agile Master.
     */
    @Transactional
    public ProjectDetailDto createManualProject(com.agilespace.backend.dto.CreateProjectRequestDto request, User creator) {
        if (!canManageTeams(creator)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN, TEAM_MANAGER_ONLY_MESSAGE);
        }
        String key = request.getId().trim().toUpperCase();
        if (projectConfigRepository.existsById(key)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Já existe um projeto com essa chave");
        }

        ProjectConfig project = ProjectConfig.builder()
                .id(key)
                .name(request.getName().trim())
                .segmentName(blankToNull(request.getSegmentName()))
                .tribeName(blankToNull(request.getTribeName()))
                .status("EM ANDAMENTO")
                .devTeamSize(1)
                .build();
        project = projectConfigRepository.save(project);

        // O criador da equipe é a liderança dela: entra com o papel de gestão que já tem (AM ou PL) ou, sem nenhum
        // (ADMIN puro), como Agile Master, com is_leadership=true. Só chega aqui quem JÁ pode criar equipes
        // (canManageTeams), então não amplia o privilégio de ninguém; e a squad nova nasce com liderança cadastrada.
        ProjectMemberRole founder = founderRow(key, creator, true);
        projectMemberRoleRepository.save(founder);
        if (teamRosterSync != null) teamRosterSync.afterCommit(key);

        return toDetailDto(project, List.of(founder));
    }

    /**
     * Linha de vínculo (pmr) do fundador de uma squad, a mesma que {@link #createManualProject} grava: papel que a pessoa já
     * tem como AM/PL (ou "Sem papel definido", sem liderança), origem MANUAL. Com {@code ensureLeadership} (criação de equipe e
     * bootstrap de squad vazia) quem não tem papel de gestão entra como Agile Master com liderança, porque a squad nova
     * não tem mais ninguém para configurá-la.
     */
    ProjectMemberRole founderRow(String projectKey, User creator, boolean ensureLeadership) {
        String[] founderRole = founderRoleFor(creator);
        if (ensureLeadership && RoleNames.SEM_PAPEL_KEY.equals(founderRole[1])) {
            founderRole = new String[] {"Agile Master", "AGILE_MASTER"};
        }
        return ProjectMemberRole.builder()
                .projectId(projectKey)
                .roleName(founderRole[0])
                .roleKey(founderRole[1])
                .jiraAccountId(creator.getJiraAccountId())
                .displayName(creator.getName())
                .email(PersonIdentity.normEmail(creator.getEmail()))
                .userId(creator.getId())
                .isLeadership(isTeamManagerRow(ProjectMemberRole.builder().roleKey(founderRole[1]).build()))
                .source(com.agilespace.backend.domain.MembershipSource.MANUAL)
                .build();
    }

    /**
     * Papéis autodeclaráveis por qualquer usuário autenticado via join — contribuidor puro,
     * sem nenhum acesso de governança/liderança. Papel de liderança (ver LEADERSHIP_ROLE_NAMES)
     * só entra vinculado pelo sync real do Jira Profields ou por um admin — nunca autodeclarado,
     * porque isLeadership=true aqui já libera governança da squad, e Tribe Lead/Agile Coach/People
     * Lead especificamente disparam isTransversalLeader (acesso a toda a tribo/segmento) em
     * UserProjectResolverService. Allowlist (não blocklist) de propósito: uma variante de grafia
     * de um papel de liderança que escapasse de um blocklist ainda cai fora daqui.
     */
    static final Set<String> SELF_SERVICE_JOIN_ROLE_NAMES = Set.of(
            "DEVELOPER", "DESENVOLVEDOR(A)",
            "QA", "ANALISTA DE QA",
            "DESIGNER",
            "UX",
            "SME",
            "STAKEHOLDER / OBSERVADOR"
    );

    /** O nome do papel está na allowlist de contribuidor (sem caixa)? Usada também pelo pedido de vínculo (V76). */
    static boolean isSelfServiceRoleName(String roleName) {
        return roleName != null && SELF_SERVICE_JOIN_ROLE_NAMES.contains(roleName.trim().toUpperCase());
    }

    /** Chave do papel a partir do nome (mesma regra do join/convite): "Analista de QA" -> "ANALISTA_DE_QA". */
    static String roleKeyOf(String roleName) {
        return RoleNames.keyOf(roleName);
    }

    /**
     * Vincula o usuário autenticado a um projeto já existente, com um papel de contribuidor —
     * fluxo de auto-atendimento pra quando alguém já configurou o projeto mas o vínculo automático
     * por e-mail não encontrou o usuário (ex: cadastro com e-mail diferente do que está no Jira).
     * Papel de liderança não é aceito aqui — ver SELF_SERVICE_JOIN_ROLE_NAMES.
     */
    @Transactional
    public void joinProject(String projectKey, String roleName, User user) {
        String key = projectKey.trim().toUpperCase();
        if (!projectConfigRepository.existsById(key)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Projeto não encontrado");
        }

        if (SquadMemberExclusions.of(squadMemberExclusions, key).matches(user.getJiraAccountId(), user.getEmail())) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Você foi removido(a) deste time. Peça ao Agile Master ou People Lead para adicionar você de novo.");
        }
        boolean alreadyMember = projectMemberRoleRepository.findByProjectId(key).stream()
                .anyMatch(m -> user.getId().equals(m.getUserId()));
        if (alreadyMember) {
            return;
        }

        // Sem aprovação ninguém entra num time: só ADMIN, ou quem já consta no roster/Jira do projeto (e-mail ou conta
        // do Jira batendo com uma linha ainda não vinculada a outra conta). Convite aceito já cria o vínculo e cai no
        // "alreadyMember" acima.
        if (!"ADMIN".equalsIgnoreCase(user.getRole()) && !isListedInRoster(key, user)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Você não consta na lista deste time. Peça um link de convite a quem lidera o time ou fale com um administrador.");
        }

        String cleanRoleName = RoleNames.canonical(roleName.trim());
        if (!SELF_SERVICE_JOIN_ROLE_NAMES.contains(cleanRoleName.toUpperCase())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "Papéis de liderança não podem ser autodeclarados. Sincronize com o Jira ou peça pra um administrador vincular seu papel.");
        }
        String roleKey = roleKeyOf(cleanRoleName);

        ProjectMemberRole member = ProjectMemberRole.builder()
                .projectId(key)
                .roleName(cleanRoleName)
                .roleKey(roleKey)
                .jiraAccountId(user.getJiraAccountId())
                .displayName(user.getName())
                .email(user.getEmail())
                .userId(user.getId())
                .isLeadership(false)
                .source(com.agilespace.backend.domain.MembershipSource.CLAIM)
                .build();
        projectMemberRoleRepository.save(member);
        if (teamRosterSync != null) teamRosterSync.afterCommit(key);
    }

    /** O usuário consta no roster do projeto por e-mail ou conta do Jira, numa linha livre (ou já dele)? */
    private boolean isListedInRoster(String projectKey, User user) {
        List<ProjectMemberRole> rows = projectMemberRoleRepository.findByProjectId(projectKey);
        if (rows == null) return false;
        return rows.stream().anyMatch(r ->
                (r.getUserId() == null || r.getUserId().isBlank() || r.getUserId().equals(user.getId()))
                && ((notBlank(user.getEmail()) && notBlank(r.getEmail()) && user.getEmail().trim().equalsIgnoreCase(r.getEmail().trim()))
                    || (notBlank(user.getJiraAccountId()) && notBlank(r.getJiraAccountId()) && user.getJiraAccountId().trim().equals(r.getJiraAccountId().trim()))));
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private ProjectDetailDto toDetailDto(ProjectConfig project, List<ProjectMemberRole> members) {
        List<ProjectMemberRoleDto> memberDtos = members.stream()
                .map(m -> ProjectMemberRoleDto.builder()
                        .id(m.getId())
                        .projectId(m.getProjectId())
                        .roleName(m.getRoleName())
                        .roleKey(m.getRoleKey())
                        .jiraAccountId(m.getJiraAccountId())
                        .displayName(m.getDisplayName())
                        .email(m.getEmail())
                        .avatarUrl(m.getAvatarUrl())
                        .userId(m.getUserId())
                        .leadership(m.isLeadership())
                        .build())
                .collect(Collectors.toList());

        return ProjectDetailDto.builder()
                .id(project.getId())
                .name(project.getName())
                .segmentName(project.getSegmentName())
                .tribeName(project.getTribeName())
                .locality(project.getLocality())
                .vicePresident(project.getVicePresident())
                .vpArea(project.getVpArea())
                .devTeamSize(project.getDevTeamSize())
                .status(project.getStatus())
                .creationDate(project.getCreationDate())
                .autoTdnDoc(project.getAutoTdnDoc())
                .disableAutoSubtasks(project.getDisableAutoSubtasks())
                .specificSubtasks(project.getSpecificSubtasks())
                .saasExpedition(project.getSaasExpedition())
                .engineeringOnlyExpedition(project.getEngineeringOnlyExpedition())
                .optionalWorklog(project.getOptionalWorklog())
                .members(memberDtos)
                .createdAt(project.getCreatedAt())
                .updatedAt(project.getUpdatedAt())
                .build();
    }

    private static class MemberExtracted {
        String accountId;
        String displayName;
        String email;
        String avatarUrl;

        public MemberExtracted(String accountId, String displayName, String email, String avatarUrl) {
            this.accountId = accountId;
            this.displayName = displayName;
            this.email = email;
            this.avatarUrl = avatarUrl;
        }
    }
}
