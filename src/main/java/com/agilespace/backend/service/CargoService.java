package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Cargo ({@code users.job_title}) calculado do papel na squad (Fase 3 dos papéis).
 * <p>
 * O cargo é o papel mais alto da pessoa entre todas as squads em que tem vínculo (gestão > liderança > demais; empate:
 * troca manual, depois o mais novo), com o nome canônico ({@link CargoNames}). Quem não tem papel em nenhuma squad
 * mantém o cargo que já tinha. O cargo é só rótulo: não libera nada (permissões fora da squad ficam em
 * {@link UserPermissionService}; liderança dentro da squad vem do próprio papel).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CargoService {

    static final String ACTION = "USER_JOBTITLE_FROM_ROLE";

    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final UserRepository userRepository;
    private final AuditLogRepository auditLogRepository;

    /** Cargos trocados desde a última leitura de {@link #drainChanges()} (para o log da subida contar todos, não só a última passada). */
    private final java.util.concurrent.atomic.AtomicInteger changes = new java.util.concurrent.atomic.AtomicInteger();

    /** Quantos cargos mudaram desde a última chamada, e zera o contador. */
    public int drainChanges() {
        return changes.getAndSet(0);
    }

    /** Cargo que a pessoa deve ter, ou o atual se ela não tem papel em nenhuma squad. */
    public String cargoOf(User user) {
        // "Sem papel definido" não é cargo: quem só tem isso mantém o cargo que já tinha.
        List<ProjectMemberRole> rows = rowsOf(user).stream().filter(r -> !RoleNames.isSemPapel(r.getRoleName())).toList();
        if (rows.isEmpty()) return user.getJobTitle();
        return CargoNames.canonical(TeamRosterSync.primary(rows).getRoleName());
    }

    /** Recalcula e grava se mudou. Devolve se gravou. */
    @Transactional
    public boolean recompute(User user) {
        if (user == null || user.getId() == null) return false;
        String cargo = cargoOf(user);
        if (Objects.equals(cargo, user.getJobTitle())) return false;
        String before = user.getJobTitle();
        user.setJobTitle(cargo);
        user.setUpdatedAt(LocalDateTime.now());
        userRepository.save(user);
        changes.incrementAndGet();
        if (auditLogRepository != null) {
            auditLogRepository.save(AuditLog.builder().id(UUID.randomUUID().toString()).action(ACTION).performedBy("SISTEMA")
                    .details("Conta " + (user.getEmail() != null ? user.getEmail() : user.getId())
                            + " (cargo: " + (before == null ? "(vazio)" : before) + " -> " + cargo + ", pelo papel na squad)")
                    .createdAt(LocalDateTime.now()).build());
        }
        return true;
    }

    /** Recalcula as contas ligadas às linhas do cadastro desta squad (por conta vinculada, e-mail ou Jira). */
    @Transactional
    public int recomputeSquad(List<ProjectMemberRole> squadRows) {
        List<String> ids = new ArrayList<>();
        int changed = 0;
        for (ProjectMemberRole r : squadRows) {
            User u = userOf(r);
            if (u == null || ids.contains(u.getId())) continue;
            ids.add(u.getId());
            if (recompute(u)) changed++;
        }
        return changed;
    }

    /** Todas as contas (subida do backend). */
    @Transactional
    public int recomputeAll() {
        int changed = 0;
        for (User u : userRepository.findAll()) {
            if (recompute(u)) changed++;
        }
        return changed;
    }

    private User userOf(ProjectMemberRole r) {
        if (notBlank(r.getUserId())) {
            User u = userRepository.findById(r.getUserId().trim()).orElse(null);
            if (u != null) return u;
        }
        if (notBlank(r.getEmail())) {
            User u = userRepository.findByEmail(r.getEmail().trim()).orElse(null);
            if (u != null) return u;
        }
        if (notBlank(r.getJiraAccountId())) {
            return userRepository.findByJiraAccountId(r.getJiraAccountId().trim()).orElse(null);
        }
        return null;
    }

    /** Linhas do cadastro da pessoa: conta vinculada, e-mail ou conta do Jira (a mesma regra de JiraProfieldsService). */
    List<ProjectMemberRole> rowsOf(User user) {
        Map<String, ProjectMemberRole> byId = new java.util.LinkedHashMap<>();
        projectMemberRoleRepository.findByUserId(user.getId()).forEach(r -> byId.put(r.getId(), r));
        if (notBlank(user.getEmail())) projectMemberRoleRepository.findByEmailIgnoreCase(user.getEmail().trim()).forEach(r -> byId.put(r.getId(), r));
        if (notBlank(user.getJiraAccountId())) projectMemberRoleRepository.findByJiraAccountId(user.getJiraAccountId().trim()).forEach(r -> byId.put(r.getId(), r));
        List<ProjectMemberRole> out = new ArrayList<>();
        for (ProjectMemberRole r : byId.values()) {
            // Linha de outra conta (userId preenchido com outro id) não é desta pessoa, mesmo com o e-mail igual.
            if (notBlank(r.getUserId()) && !r.getUserId().trim().equals(user.getId())) continue;
            if (notBlank(r.getRoleName())) out.add(r);
        }
        return out;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
