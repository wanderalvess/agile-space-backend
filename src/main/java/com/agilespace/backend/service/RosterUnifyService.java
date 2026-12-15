package com.agilespace.backend.service;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Unificar duas linhas do Time que são a mesma pessoa (mesma conta do Jira ou mesmo e-mail, nunca pelo nome). Numa só
 * transação: a linha escolhida fica, a outra é absorvida (configurações por sprint e vínculos de acesso passam para a que
 * fica; nada é perdido) e o registro de quem unificou vai para a auditoria. A autorização (liderança da squad) é do chamador.
 */
@Service
@RequiredArgsConstructor
public class RosterUnifyService {

    /** De qual linha vem cada campo: "keep" (a que fica) ou "drop" (a que sai). Ausente = "keep". */
    public record Choices(String role, String hours, String access, String email) {}

    public record Request(String keepId, String dropId, Choices choices) {}

    private final SquadMemberRepository memberRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final RosterMergeService mergeService;
    private final AuditLogRepository auditLogRepository;

    @Transactional
    public SquadMember unify(String squadId, User actor, Request req) {
        if (req == null || blank(req.keepId()) || blank(req.dropId()) || req.keepId().trim().equals(req.dropId().trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Escolha duas linhas diferentes do time.");
        }
        SquadMember keep = find(squadId, req.keepId());
        SquadMember drop = find(squadId, req.dropId());
        if (!PersonIdentity.sameAccountOrEmail(keep, drop)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Só dá para unificar linhas com a mesma conta do Jira ou o mesmo e-mail.");
        }
        Choices c = req.choices() == null ? new Choices(null, null, null, null) : req.choices();
        SquadMember roleSrc = pick(c.role(), keep, drop);
        SquadMember hoursSrc = pick(c.hours(), keep, drop);
        SquadMember accessSrc = pick(c.access(), keep, drop);
        SquadMember emailSrc = pick(c.email(), keep, drop);
        // Valores escolhidos, lidos antes de a fusão apagar a linha que sai.
        String role = roleSrc.getRole();
        String email = PersonIdentity.normEmail(emailSrc.getEmail());
        String uid = accessSrc.getClaimedByUid();
        Double cap = hoursSrc.getCapacityHoursPerDay();
        Double sys = hoursSrc.getSystemCalculatedCapacityHoursPerDay();
        String type = hoursSrc.getOverrideType();
        String notes = hoursSrc.getCalibrationNotes();
        String dropId = drop.getJiraAccountId();
        String dropName = drop.getDisplayName();

        SquadMember saved = mergeService.merge(keep, drop);
        if (role != null && !role.isBlank()) saved.setRole(role);
        if (email != null) saved.setEmail(email);
        if (uid != null && !uid.isBlank()) saved.setClaimedByUid(uid);
        if (cap != null) {
            saved.setCapacityHoursPerDay(cap);
            saved.setSystemCalculatedCapacityHoursPerDay(sys);
            saved.setOverrideType(type);
            saved.setCalibrationNotes(notes);
        }
        saved.setUpdatedAt(Instant.now().toString());
        saved = memberRepository.save(saved);

        moveProjectRoles(squadId, dropId, saved.getJiraAccountId());
        audit(actor, squadId, dropName + " (" + dropId + ") unificada em " + saved.getDisplayName() + " (" + saved.getJiraAccountId() + ")");
        return saved;
    }

    /** O vínculo de acesso da conta que saiu passa a apontar para a que fica (nenhuma linha do cadastro é apagada). */
    private void moveProjectRoles(String squadId, String oldId, String newId) {
        if (blank(oldId) || oldId.equals(newId)) return;
        List<ProjectMemberRole> rows = projectMemberRoleRepository.findByProjectId(squadId).stream()
                .filter(r -> oldId.equalsIgnoreCase(r.getJiraAccountId() == null ? null : r.getJiraAccountId().trim())).toList();
        if (rows.isEmpty()) return;
        for (ProjectMemberRole r : rows) r.setJiraAccountId(newId);
        projectMemberRoleRepository.saveAll(rows);
    }

    private SquadMember find(String squadId, String id) {
        return memberRepository.findBySquadIdAndJiraAccountId(squadId, id.trim()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Pessoa não encontrada no time desta squad."));
    }

    private static SquadMember pick(String choice, SquadMember keep, SquadMember drop) {
        return "drop".equalsIgnoreCase(choice) ? drop : keep;
    }

    private void audit(User actor, String squadId, String detail) {
        if (auditLogRepository == null) return;
        auditLogRepository.save(AuditLog.builder().id(UUID.randomUUID().toString()).action("SQUAD_TEAM_MEMBERS_UNIFIED")
                .performedBy(actor.getEmail() != null ? actor.getEmail() : actor.getId())
                .details("Squad " + squadId + ": " + detail).createdAt(LocalDateTime.now()).build());
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
}
