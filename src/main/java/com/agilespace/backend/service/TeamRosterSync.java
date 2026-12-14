package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Uma fonte só para "quem está no time e com qual papel" (Fase 2 dos papéis).
 * <p>
 * O cadastro do projeto (project_member_roles) diz quem está no time e com qual papel; é ele que libera o acesso. O
 * roster (squad_members) guarda as horas de cada pessoa. Esta classe mantém os dois de acordo:
 * <ul>
 *   <li>toda pessoa do cadastro ganha a sua linha de horas (com a capacidade padrão da squad, campos vazios);</li>
 *   <li>o papel mostrado no roster é sempre o papel do cadastro (o principal, se a pessoa tiver mais de um).</li>
 * </ul>
 * Quem está só no roster (veio do Jira por ser responsável de tarefa) não é mexido: segue nas horas e aparece na Equipe
 * como "sem papel no time". Quem a liderança removeu à mão (exclusão) não volta.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamRosterSync {

    /** Papéis da tribo, não do time: ficam no cadastro (dão acesso), mas não entram nas horas da squad. */
    static final Set<String> NOT_IN_ROSTER = Set.of("TRIBE LEAD");

    private static final Set<String> MANAGER_KEYS = Set.of("AGILE_MASTER", "SCRUM_MASTER", "PEOPLE_LEAD");

    private final SquadMemberRepository memberRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final SquadMemberExclusionRepository exclusionRepository;
    private final UserRepository userRepository;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    /** Cargo calculado do papel (Fase 3); opcional em testes unitários. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CargoService cargoService;

    /** Leva as configurações por pessoa para a chave nova ao trocar a chave de uma linha (Fase 4); opcional em testes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RosterMergeService rosterMerge;

    public record Result(int created, int roleAligned) {}

    /**
     * Alinha o roster depois que a operação que mexeu no cadastro (convite, "Sou eu", pedido aprovado, importação do Jira,
     * criação de equipe) gravar, numa transação própria: uma falha aqui nunca desfaz a entrada da pessoa no time.
     */
    public void afterCommit(String squadId) {
        if (squadId == null || squadId.isBlank()) return;
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            runInNewTransaction(squadId);
                        }
                    });
        } else {
            runInNewTransaction(squadId);
        }
    }

    private void runInNewTransaction(String squadId) {
        try {
            org.springframework.transaction.support.TransactionTemplate tx =
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(s -> reconcile(squadId));
        } catch (RuntimeException e) {
            log.warn("[equipe] roster de {} não alinhado ao cadastro: {}", squadId, e.getMessage());
        }
    }

    @Transactional
    public Result reconcile(String squadId) {
        if (squadId == null || squadId.isBlank()) return new Result(0, 0);
        List<ProjectMemberRole> rows = projectMemberRoleRepository.findByProjectId(squadId);
        if (rows.isEmpty()) return new Result(0, 0);
        List<SquadMember> roster = new ArrayList<>(memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId));
        Set<String> excludedIds = new HashSet<>();
        Set<String> excludedEmails = new HashSet<>();
        for (SquadMemberExclusion e : exclusionRepository.findBySquadId(squadId)) {
            if (e.getJiraAccountId() != null) excludedIds.add(e.getJiraAccountId().trim().toLowerCase(Locale.ROOT));
            String em = PersonIdentity.normEmail(e.getEmail());
            if (em != null) excludedEmails.add(em);
        }

        // 1) Quem está no cadastro sem linha no roster ganha a linha. A mesma pessoa pode chegar por mais de uma linha
        //    do cadastro com chaves diferentes (uma com a conta vinculada, outra só com o Jira): o casamento com o roster
        //    já atualizado (abaixo) junta as duas numa linha só.
        Map<String, List<ProjectMemberRole>> orphans = new LinkedHashMap<>();
        for (ProjectMemberRole r : rows) {
            User linked = linkedUser(r);
            if (match(roster, r, linked) == null) orphans.computeIfAbsent(personKey(r, linked), k -> new ArrayList<>()).add(r);
        }
        int created = 0;
        Set<SquadMember> createdRows = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (List<ProjectMemberRole> group : orphans.values()) {
            ProjectMemberRole p = primary(group);
            if (NOT_IN_ROSTER.contains(roleKey(p.getRoleName()))) continue;
            User linked = group.stream().map(this::linkedUser).filter(java.util.Objects::nonNull).findFirst().orElse(null);
            if (group.stream().anyMatch(r -> match(roster, r, linked) != null)) continue; // criada por outro grupo desta pessoa
            String email = firstEmail(group, linked);
            String name = firstName(group, linked);
            String key = rosterKey(squadId, group, linked, email, name);
            if (excludedIds.contains(key.toLowerCase(Locale.ROOT)) || (email != null && excludedEmails.contains(email))) continue;
            // Outra linha do roster com o mesmo nome e sem e-mail pode ser a mesma pessoa: não duplica (o papel vem no passo 2).
            if (PersonIdentity.resolve(roster, key, email, name) != null) continue;
            SquadMember row = SquadMember.builder()
                    .dbId(squadId + "_" + key).squadId(squadId).jiraAccountId(key)
                    .displayName(name).email(email).role(p.getRoleName())
                    .updatedAt(Instant.now().toString())
                    .build();
            memberRepository.save(row);
            roster.add(row);
            createdRows.add(row);
            created++;
        }

        // 2) Papel do roster = papel principal entre TODAS as linhas do cadastro da pessoa (a ordem não importa).
        Map<SquadMember, List<ProjectMemberRole>> byMember = new java.util.IdentityHashMap<>();
        int linkedByName = 0;
        for (ProjectMemberRole r : rows) {
            User linked = linkedUser(r);
            SquadMember m = match(roster, r, linked);
            if (m == null) {
                m = byName(squadId, roster, r, linked);
                // Reconhecida só pelo nome: grava a chave que faltava dos dois lados (e-mail no roster, conta do Jira no
                // cadastro) para a pessoa ser achada direto daqui em diante, inclusive na troca de papel da Equipe.
                if (m != null && link(m, r)) linkedByName++;
            }
            if (m != null) byMember.computeIfAbsent(m, k -> new ArrayList<>()).add(r);
        }
        if (linkedByName > 0) log.info("[equipe] {}: {} pessoa(s) reconhecida(s) pelo nome e ligada(s) por conta/e-mail", squadId, linkedByName);
        int aligned = 0;
        for (Map.Entry<SquadMember, List<ProjectMemberRole>> e : byMember.entrySet()) {
            String role = primary(e.getValue()).getRoleName();
            SquadMember m = e.getKey();
            if (role != null && !role.equals(m.getRole())) {
                m.setRole(role);
                m.setUpdatedAt(Instant.now().toString());
                memberRepository.save(m);
                if (!createdRows.contains(m)) aligned++;
            }
        }
        // 3) A conta do Jira é a verdade da identidade: linha de horas com chave gerada (e-mail ou manual-...) de quem o
        //    cadastro conhece pela conta real do Jira passa a usar essa conta, para entrar nas horas e no aviso diário.
        int rekeyed = adoptJiraKeys(squadId, roster, byMember);
        if (rekeyed > 0) log.info("[equipe] {}: {} linha(s) de horas passaram a usar a conta do Jira", squadId, rekeyed);
        // O cargo de quem está no cadastro acompanha o papel (o mais alto entre as squads da pessoa).
        if (cargoService != null) cargoService.recomputeSquad(rows);
        if (created > 0 || aligned > 0 || rekeyed > 0) {
            memberRepository.flush();
            log.info("[equipe] {}: {} linha(s) de horas criada(s), {} papel(is) alinhado(s) ao cadastro", squadId, created, aligned);
        }
        return new Result(created, aligned);
    }

    /**
     * Troca a chave gerada da linha de horas pela conta real do Jira que o cadastro (ou a conta vinculada) já tem.
     * Só quando a chave atual é gerada, a nova é de verdade e nenhuma outra linha da squad já usa a nova chave (esse
     * par é trabalho da fusão do roster, não daqui). Devolve quantas linhas mudaram de chave.
     */
    private int adoptJiraKeys(String squadId, List<SquadMember> roster, Map<SquadMember, List<ProjectMemberRole>> byMember) {
        int n = 0;
        for (Map.Entry<SquadMember, List<ProjectMemberRole>> e : byMember.entrySet()) {
            SquadMember m = e.getKey();
            if (!PersonIdentity.isSyntheticId(m.getJiraAccountId())) continue;
            String jira = null;
            for (ProjectMemberRole r : e.getValue()) {
                String cand = notBlank(r.getJiraAccountId()) ? r.getJiraAccountId().trim() : null;
                if (cand == null) {
                    User u = linkedUser(r);
                    cand = u != null && notBlank(u.getJiraAccountId()) ? u.getJiraAccountId().trim() : null;
                }
                if (cand != null && !PersonIdentity.isSyntheticId(cand)) { jira = cand; break; }
            }
            if (jira == null || !PersonIdentity.shouldAdoptIncomingId(m.getJiraAccountId(), jira)) continue;
            final String newKey = jira;
            boolean taken = roster.stream().anyMatch(x -> x != m && x.getJiraAccountId() != null && x.getJiraAccountId().trim().equalsIgnoreCase(newKey));
            if (taken) continue;
            String oldKey = m.getJiraAccountId();
            // Linha nova (cópia) com a chave nova: a antiga sai antes, senão o índice único do e-mail barra a inserção.
            SquadMember moved = copy(m);
            moved.setJiraAccountId(newKey);
            moved.setDbId(squadId + "_" + newKey);
            moved.setUpdatedAt(Instant.now().toString());
            memberRepository.delete(m);
            memberRepository.flush();
            memberRepository.save(moved);
            memberRepository.flush();
            if (rosterMerge != null) rosterMerge.movePersonConfigs(squadId, oldKey, newKey);
            n++;
        }
        return n;
    }

    /**
     * Roster como a Equipe deve mostrar: papel vindo do cadastro e {@code inTeam} dizendo se a pessoa está no cadastro.
     * Devolve cópias (nada é gravado).
     */
    @Transactional(readOnly = true)
    public List<SquadMember> view(String squadId, List<SquadMember> roster) {
        List<ProjectMemberRole> rows = squadId == null ? List.of() : projectMemberRoleRepository.findByProjectId(squadId);
        Map<SquadMember, List<ProjectMemberRole>> byMember = new LinkedHashMap<>();
        for (ProjectMemberRole r : rows) {
            User linked = linkedUser(r);
            SquadMember m = match(roster, r, linked);
            if (m == null) m = byName(squadId, roster, r, linked);
            if (m != null) byMember.computeIfAbsent(m, k -> new ArrayList<>()).add(r);
        }
        List<SquadMember> out = new ArrayList<>(roster.size());
        for (SquadMember m : roster) {
            List<ProjectMemberRole> mine = byMember.get(m);
            SquadMember c = copy(m);
            c.setInTeam(mine != null);
            if (mine != null) c.setRole(primary(mine).getRoleName());
            out.add(c);
        }
        return out;
    }

    // ---------- regras ----------

    /**
     * Linha do roster da mesma pessoa reconhecida pelo nome (regra de {@link PersonIdentity#resolve}: nome único na
     * squad e um dos lados sem e-mail). Usada só quando conta e e-mail não casam.
     */
    private SquadMember byName(String squadId, List<SquadMember> roster, ProjectMemberRole r, User linked) {
        String email = firstEmail(List.of(r), linked);
        String name = firstName(List.of(r), linked);
        if (name == null) return null;
        return PersonIdentity.resolve(roster, rosterKey(squadId, List.of(r), linked, email, name), email, name);
    }

    /** Completa a chave que falta: e-mail do cadastro no roster e conta do Jira do roster no cadastro. Devolve se mudou. */
    private boolean link(SquadMember m, ProjectMemberRole r) {
        boolean changed = false;
        String email = PersonIdentity.normEmail(r.getEmail());
        if (email != null && PersonIdentity.normEmail(m.getEmail()) == null) {
            m.setEmail(email);
            m.setUpdatedAt(Instant.now().toString());
            memberRepository.save(m);
            changed = true;
        }
        if (!notBlank(r.getJiraAccountId()) && notBlank(m.getJiraAccountId()) && !PersonIdentity.isSyntheticId(m.getJiraAccountId())) {
            r.setJiraAccountId(m.getJiraAccountId().trim());
            projectMemberRoleRepository.save(r);
            changed = true;
        }
        return changed;
    }

    /** Papel principal de quem tem mais de uma linha: gerente > liderança > demais; empate: o trocado à mão, depois o mais novo. */
    static ProjectMemberRole primary(List<ProjectMemberRole> rows) {
        return rows.stream().min(Comparator
                .comparingInt((ProjectMemberRole r) -> isManager(r) ? 0 : r.isLeadership() ? 1 : 2)
                .thenComparingInt(r -> "MANUAL".equalsIgnoreCase(r.getSource()) ? 0 : 1)
                .thenComparing(r -> r.getUpdatedAt() == null ? LocalDateTime.MIN : r.getUpdatedAt(), Comparator.reverseOrder()))
                .orElseThrow();
    }

    private static boolean isManager(ProjectMemberRole r) {
        return r.getRoleKey() != null && MANAGER_KEYS.contains(r.getRoleKey().trim().toUpperCase(Locale.ROOT));
    }

    static String roleKey(String roleName) {
        if (roleName == null) return "";
        String s = java.text.Normalizer.normalize(roleName, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return s.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]+", " ").trim();
    }

    /** Linha do roster desta linha do cadastro: conta do Jira, e-mail, ou a conta vinculada (Jira/e-mail dela). */
    private static SquadMember match(List<SquadMember> roster, ProjectMemberRole r, User linked) {
        String jira = notBlank(r.getJiraAccountId()) ? r.getJiraAccountId().trim() : null;
        String email = PersonIdentity.normEmail(r.getEmail());
        String linkedJira = linked != null && notBlank(linked.getJiraAccountId()) ? linked.getJiraAccountId().trim() : null;
        String linkedEmail = linked != null ? PersonIdentity.normEmail(linked.getEmail()) : null;
        for (SquadMember m : roster) {
            String acc = m.getJiraAccountId() == null ? null : m.getJiraAccountId().trim();
            String me = PersonIdentity.normEmail(m.getEmail());
            if (acc != null && (acc.equalsIgnoreCase(nz(jira)) || acc.equalsIgnoreCase(nz(linkedJira)))) return m;
            if (me != null && (me.equals(email) || me.equals(linkedEmail))) return m;
            if (linked != null && linked.getId() != null && linked.getId().equals(m.getClaimedByUid())) return m;
        }
        return null;
    }

    private User linkedUser(ProjectMemberRole r) {
        if (notBlank(r.getUserId())) {
            User u = userRepository.findById(r.getUserId().trim()).orElse(null);
            if (u != null) return u;
        }
        return null;
    }

    private static String personKey(ProjectMemberRole r, User linked) {
        if (linked != null) return "u:" + linked.getId();
        if (notBlank(r.getJiraAccountId())) return "j:" + r.getJiraAccountId().trim().toLowerCase(Locale.ROOT);
        String e = PersonIdentity.normEmail(r.getEmail());
        if (e != null) return "e:" + e;
        return "n:" + PersonIdentity.nameKey(r.getDisplayName());
    }

    /** Chave da linha nova: conta do Jira; senão o e-mail; senão "manual-squad-nome" (mesma regra de SquadTeamService). */
    private static String rosterKey(String squadId, List<ProjectMemberRole> group, User linked, String email, String name) {
        for (ProjectMemberRole r : group) if (notBlank(r.getJiraAccountId())) return r.getJiraAccountId().trim();
        if (linked != null && notBlank(linked.getJiraAccountId())) return linked.getJiraAccountId().trim();
        if (email != null) return email;
        return "manual-" + squadId + "-" + slug(name);
    }

    private static String firstEmail(List<ProjectMemberRole> group, User linked) {
        for (ProjectMemberRole r : group) {
            String e = PersonIdentity.normEmail(r.getEmail());
            if (e != null) return e;
        }
        return linked != null ? PersonIdentity.normEmail(linked.getEmail()) : null;
    }

    private static String firstName(List<ProjectMemberRole> group, User linked) {
        for (ProjectMemberRole r : group) {
            String n = PersonIdentity.cleanName(r.getDisplayName());
            if (n != null) return n;
        }
        return linked != null ? PersonIdentity.cleanName(linked.getName()) : null;
    }

    private static SquadMember copy(SquadMember m) {
        return SquadMember.builder().dbId(m.getDbId()).squadId(m.getSquadId()).jiraAccountId(m.getJiraAccountId())
                .displayName(m.getDisplayName()).email(m.getEmail()).role(m.getRole())
                .capacityHoursPerDay(m.getCapacityHoursPerDay())
                .systemCalculatedCapacityHoursPerDay(m.getSystemCalculatedCapacityHoursPerDay())
                .calibrationNotes(m.getCalibrationNotes()).overrideType(m.getOverrideType())
                .claimedByUid(m.getClaimedByUid()).updatedAt(m.getUpdatedAt()).build();
    }

    private static String slug(String name) {
        String s = name == null ? "" : PersonIdentity.nameKey(name).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return s.isEmpty() ? "pessoa" : s;
    }

    private static String nz(String s) {
        return s == null ? "\u0000" : s;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
