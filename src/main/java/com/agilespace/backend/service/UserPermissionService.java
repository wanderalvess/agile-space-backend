package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.UserPermission;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.UserPermissionRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Permissões por conta: o que a pessoa pode fazer fora de uma squad, dado por um administrador em Usuários & Acesso.
 * <p>
 * Separa três coisas que antes se misturavam no cargo: o nível de acesso (users.role, ADMIN/MEMBER), o papel em cada
 * squad (project_member_roles, que libera liderança DENTRO da squad) e estas permissões (o que vale sem squad, como
 * criar a primeira equipe). O cargo (users.job_title) é só um rótulo, calculado do papel ({@link CargoService}).
 * Administrador pode tudo e não precisa delas.
 */
@Service
@RequiredArgsConstructor
public class UserPermissionService {

    public static final String CRIAR_EQUIPES = "CRIAR_EQUIPES";

    public record PermissionDef(String key, String label, String description) {}

    /** Catálogo fechado: só estas chaves são gravadas. */
    public static final List<PermissionDef> CATALOG = List.of(
            new PermissionDef(CRIAR_EQUIPES, "Pode criar equipes",
                    "Cria ou importa do Jira uma equipe nova e entra nela como Agile Master. Para quem ainda não gere nenhuma squad."));

    private final UserPermissionRepository repository;
    private final UserRepository userRepository;
    private final AuditLogRepository auditLogRepository;

    public boolean has(User user, String permission) {
        if (user == null || user.getId() == null) return false;
        return repository.existsByUserIdAndPermission(user.getId(), permission);
    }

    public List<String> of(String userId) {
        if (userId == null) return List.of();
        return new ArrayList<>(new TreeSet<>(repository.findByUserId(userId).stream().map(UserPermission::getPermission).toList()));
    }

    /** userId -> permissões, para a tabela do Admin (só quem tem alguma). */
    @Transactional(readOnly = true)
    public Map<String, List<String>> all() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (UserPermission p : repository.findAll()) {
            out.computeIfAbsent(p.getUserId(), k -> new ArrayList<>()).add(p.getPermission());
        }
        out.values().forEach(l -> l.sort(null));
        return out;
    }

    @Transactional
    public List<String> set(String userId, String permission, boolean granted, User actor) {
        if (CATALOG.stream().noneMatch(d -> d.key().equals(permission))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Permissão desconhecida.");
        }
        User target = userRepository.findById(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuário não encontrado."));
        boolean has = repository.existsByUserIdAndPermission(userId, permission);
        if (granted && !has) {
            repository.save(UserPermission.builder().userId(userId).permission(permission)
                    .grantedBy(actor != null ? actor.getId() : null).grantedAt(LocalDateTime.now()).build());
            audit(actor, "USER_PERMISSION_GRANTED", target, permission);
        } else if (!granted && has) {
            repository.deleteById(new UserPermission.Key(userId, permission));
            audit(actor, "USER_PERMISSION_REVOKED", target, permission);
        }
        return of(userId);
    }

    private void audit(User actor, String action, User target, String permission) {
        if (auditLogRepository == null) return;
        String who = actor == null ? "sistema" : actor.getEmail() != null ? actor.getEmail() : actor.getId();
        auditLogRepository.save(AuditLog.builder().id(UUID.randomUUID().toString()).action(action).performedBy(who)
                .details("Conta " + (target.getEmail() != null ? target.getEmail() : target.getId()) + ": " + permission)
                .createdAt(LocalDateTime.now()).build());
    }
}
