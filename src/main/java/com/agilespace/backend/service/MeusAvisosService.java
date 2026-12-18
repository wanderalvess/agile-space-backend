package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoConfig;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.DiscrepanciaAvisoConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Leitura dos avisos por squad para as duas visões unificadas:
 * <ul>
 *   <li><b>Meu espaço › Notificações › Minhas squads</b>: uma linha por squad em que a pessoa tem vínculo, dizendo o
 *       que vale para ela ali (se lidera, se a squad tem Chat, se a conta do Jira dela é reconhecida);</li>
 *   <li><b>Administração</b>: todas as squads, só leitura, para o administrador ver quem tem o quê ligado.</li>
 * </ul>
 * Só booleanos e horários: nunca o webhook nem horas de ninguém. Nada aqui grava.
 */
@Service
public class MeusAvisosService {

    private final MembershipService membershipService;
    private final SquadRepository squadRepository;
    private final SquadChatService chatService;
    private final JiraIdentityService jiraIdentityService;
    private final DiscrepanciaAvisoConfigRepository discrepanciaRepository;
    private final ProjectMemberRoleRepository projectMemberRoleRepository;
    private final boolean horasEnvioAtivo;
    private final boolean discrepanciasEnvioAtivo;

    public MeusAvisosService(MembershipService membershipService, SquadRepository squadRepository, SquadChatService chatService,
                             JiraIdentityService jiraIdentityService, DiscrepanciaAvisoConfigRepository discrepanciaRepository,
                             ProjectMemberRoleRepository projectMemberRoleRepository,
                             @Value("${app.jira-hours-digest.enabled:false}") boolean horasEnvioAtivo,
                             @Value("${app.discrepancias-aviso.enabled:false}") boolean discrepanciasEnvioAtivo) {
        this.membershipService = membershipService;
        this.squadRepository = squadRepository;
        this.chatService = chatService;
        this.jiraIdentityService = jiraIdentityService;
        this.discrepanciaRepository = discrepanciaRepository;
        this.projectMemberRoleRepository = projectMemberRoleRepository;
        this.horasEnvioAtivo = horasEnvioAtivo;
        this.discrepanciasEnvioAtivo = discrepanciasEnvioAtivo;
    }

    // ---------------------------------------------------------------- contrato

    /**
     * Uma squad da pessoa. {@code horasParaLideranca}: o envio diário de horas está ligado no servidor e a squad tem
     * projeto do Jira. {@code contaJiraReconhecida}: a conta do Jira da pessoa nesta squad é conhecida (ver
     * {@link JiraIdentityService}).
     */
    public record MinhaSquad(String squadId, String name, String key, boolean lidero, boolean horasParaLideranca,
                             boolean chatDaSquad, boolean contaJiraReconhecida) { }

    public record MinhasSquads(List<MinhaSquad> squads, boolean horasEnvioAtivo, boolean discrepanciasEnvioAtivo) { }

    /** Aviso de discrepâncias da squad, como a liderança configurou. */
    public record AdminDiscrepancias(boolean ativo, boolean canalChat, boolean canalSino, String hora, String frequencia) { }

    /** {@code discrepancias} nulo: a liderança nunca salvou o aviso. {@code liderancas}: pessoas com vínculo de liderança. */
    public record AdminSquad(String squadId, String name, String key, boolean chatConfigurado, boolean horasDigestAtivo,
                             AdminDiscrepancias discrepancias, int liderancas) { }

    public record AdminSquads(List<AdminSquad> squads, boolean horasEnvioAtivo, boolean discrepanciasEnvioAtivo) { }

    // ---------------------------------------------------------------- Minhas squads

    /** Squads em que a pessoa tem vínculo, na ordem dos vínculos. Administrador sem vínculo recebe lista vazia. */
    @Transactional(readOnly = true)
    public MinhasSquads minhasSquads(User user) {
        List<MinhaSquad> out = new ArrayList<>();
        Set<String> vistos = new HashSet<>();
        for (MembershipDto m : membershipService.membershipsOf(user)) {
            String id = m.projectId();
            if (id == null || id.isBlank() || !vistos.add(id.trim().toUpperCase(Locale.ROOT))) continue;
            Squad squad = squadRepository.findById(id).orElse(null);
            String name = squad != null && notBlank(squad.getName()) ? squad.getName() : notBlank(m.projectName()) ? m.projectName() : id;
            String key = squad != null && notBlank(squad.getJiraProjectKey()) ? squad.getJiraProjectKey() : null;
            out.add(new MinhaSquad(id, name, key, m.leadership(), horasEnvioAtivo && key != null,
                    chatService.status(id).configured(), jiraIdentityService.contaNaSquad(user.getId(), id) != null));
        }
        return new MinhasSquads(out, horasEnvioAtivo, discrepanciasEnvioAtivo);
    }

    // ---------------------------------------------------------------- administração (só leitura)

    /** Todas as squads, por nome. Quem chama já foi conferido como ADMIN. */
    @Transactional(readOnly = true)
    public AdminSquads todasAsSquads() {
        Map<String, DiscrepanciaAvisoConfig> configs = new HashMap<>();
        for (DiscrepanciaAvisoConfig c : discrepanciaRepository.findAll()) {
            if (c.getSquadId() != null) configs.put(c.getSquadId(), c);
        }
        Map<String, Set<String>> lideres = new HashMap<>();
        for (ProjectMemberRole r : projectMemberRoleRepository.findLeadershipRows()) {
            if (!r.isLeadership() || r.getProjectId() == null || !notBlank(r.getUserId())) continue;
            lideres.computeIfAbsent(r.getProjectId().trim().toUpperCase(Locale.ROOT), k -> new LinkedHashSet<>()).add(r.getUserId());
        }

        List<AdminSquad> out = new ArrayList<>();
        for (Squad s : squadRepository.findAll()) {
            String key = notBlank(s.getJiraProjectKey()) ? s.getJiraProjectKey() : null;
            DiscrepanciaAvisoConfig c = configs.get(s.getId());
            AdminDiscrepancias d = c == null ? null
                    : new AdminDiscrepancias(c.isAtivo(), c.isCanalChat(), c.isCanalSino(), c.getHora(), c.getFrequencia());
            Set<String> pessoas = new HashSet<>(lideres.getOrDefault(upper(s.getId()), Set.of()));
            if (key != null) pessoas.addAll(lideres.getOrDefault(upper(key), Set.of()));
            out.add(new AdminSquad(s.getId(), notBlank(s.getName()) ? s.getName() : s.getId(), key,
                    chatService.status(s.getId()).configured(), horasEnvioAtivo && key != null, d, pessoas.size()));
        }
        Comparator<String> porNome = Comparator.nullsLast(SquadHoursService.collator()::compare);
        out.sort(Comparator.comparing(AdminSquad::name, porNome).thenComparing(AdminSquad::squadId, Comparator.nullsLast(String::compareTo)));
        return new AdminSquads(out, horasEnvioAtivo, discrepanciasEnvioAtivo);
    }

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
