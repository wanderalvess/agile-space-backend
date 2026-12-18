package com.agilespace.backend.service;

import com.agilespace.backend.domain.AcompanhamentoDesignee;
import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.AcompanhamentoDesigneeRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Designados do Acompanhamento: a liderança de uma squad libera a tela, só para ver as horas, a outras pessoas (pedido de
 * 2026-12-14: os gestores podem querer que outra pessoa faça esse serviço). O designado vê as horas da squad, mas não vira
 * liderança, não recebe os avisos e não configura o Google Chat. Quem pode designar é decidido no controller.
 */
@Service
@RequiredArgsConstructor
public class AcompanhamentoDesigneeService {

    /** Limite por squad: a lista é de poucas pessoas de confiança, não de todo mundo. */
    static final int MAX_PER_SQUAD = 10;

    private final AcompanhamentoDesigneeRepository repository;
    private final UserRepository userRepository;
    private final SquadMemberRepository squadMemberRepository;
    private final SquadRepository squadRepository;
    private final SquadHoursService squadHoursService;
    private final NotificationService notificationService;
    private final MembershipService membershipService;

    public record Person(String userId, String name, String email) { }

    /** {@code outsideSquad}: a pessoa não tem vínculo nesta squad (foi liberada pelo e-mail, de fora do time). */
    public record Designee(String userId, String name, String email, String grantedByName, LocalDateTime grantedAt,
                           boolean outsideSquad) { }

    /** Uma squad: quem já foi designado e quem da squad (com conta no portal) ainda pode ser. */
    public record SquadDesignees(String squadId, String key, String name, List<Designee> designees, List<Person> candidates) { }

    /** Uma squad que a pessoa vê por designação, e quem a liberou. */
    public record Access(String squadId, String key, String name, String grantedByName) { }

    /** Ids das squads em que a pessoa é designada. */
    @Transactional(readOnly = true)
    public Set<String> squadIdsOf(String userId) {
        Set<String> out = new LinkedHashSet<>();
        for (AcompanhamentoDesignee d : repository.findByUserId(userId)) out.add(d.getSquadId());
        return out;
    }

    @Transactional(readOnly = true)
    public List<Access> accessOf(String userId) {
        List<Access> out = new ArrayList<>();
        for (AcompanhamentoDesignee d : repository.findByUserId(userId)) {
            Squad s = squadRepository.findById(d.getSquadId()).orElse(null);
            if (s == null) continue;
            out.add(new Access(s.getId(), s.getJiraProjectKey(), s.getName(), nameOf(d.getGrantedBy())));
        }
        out.sort(Comparator.comparing(a -> String.valueOf(a.key()).toLowerCase(Locale.ROOT)));
        return out;
    }

    @Transactional(readOnly = true)
    public SquadDesignees view(Squad squad) {
        Set<String> leaders = squadHoursService.leadershipUserIds(squad);
        List<AcompanhamentoDesignee> rows = repository.findBySquadId(squad.getId());
        Set<String> already = new LinkedHashSet<>();
        List<Designee> designees = new ArrayList<>();
        for (AcompanhamentoDesignee d : rows) {
            already.add(d.getUserId());
            User u = userRepository.findById(d.getUserId()).orElse(null);
            designees.add(new Designee(d.getUserId(), u == null ? d.getUserId() : display(u), u == null ? null : u.getEmail(),
                    nameOf(d.getGrantedBy()), d.getGrantedAt(), u == null || membershipService.membershipIn(u, squad.getId()) == null));
        }
        designees.sort(Comparator.comparing(Designee::name, SquadHoursService.collator()));

        Map<String, Person> candidates = new LinkedHashMap<>();
        for (SquadMember m : squadMemberRepository.findBySquadIdOrderByDisplayNameAsc(squad.getId())) {
            String uid = m.getClaimedByUid();
            if (uid == null || uid.isBlank() || leaders.contains(uid) || already.contains(uid) || candidates.containsKey(uid)) continue;
            User u = userRepository.findById(uid).orElse(null);
            if (u == null || !u.isActive()) continue;
            candidates.put(uid, new Person(uid, m.getDisplayName() != null && !m.getDisplayName().isBlank() ? m.getDisplayName() : display(u), u.getEmail()));
        }
        return new SquadDesignees(squad.getId(), squad.getJiraProjectKey(), squad.getName(), designees, new ArrayList<>(candidates.values()));
    }

    /**
     * Libera a tela a uma pessoa: de dentro da squad ({@code userId}) ou de fora, pelo e-mail exato de uma conta do portal.
     * Repetir a mesma pessoa não faz nada. A pessoa recebe um aviso no sino dizendo quem liberou.
     */
    @Transactional
    public SquadDesignees add(Squad squad, String userId, String email, User grantor) {
        User target = resolve(userId, email);
        if (squadHoursService.leadershipUserIds(squad).contains(target.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta pessoa já lidera a squad e já vê o Acompanhamento.");
        }
        if (repository.findBySquadIdAndUserId(squad.getId(), target.getId()).isEmpty()) {
            if (repository.findBySquadId(squad.getId()).size() >= MAX_PER_SQUAD) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Cada squad pode ter até " + MAX_PER_SQUAD + " pessoas designadas. Remova alguém antes.");
            }
            repository.save(AcompanhamentoDesignee.builder().squadId(squad.getId()).userId(target.getId())
                    .grantedBy(grantor.getId()).grantedAt(LocalDateTime.now()).build());
            notificationService.notifyUsers(Set.of(target.getId()),
                    new NotificationService.Draft(Notification.REMINDER, "Acesso ao Acompanhamento — " + squad.getJiraProjectKey(),
                            display(grantor) + " liberou para você ver as horas lançadas no Jira da squad "
                                    + (squad.getName() != null && !squad.getName().isBlank() ? squad.getName() : squad.getJiraProjectKey())
                                    + ". É só para ver: abra o Acompanhamento na Home.",
                            JiraHoursDigestService.link(squad.getId()), grantor.getId(), squad.getId(),
                            "ACOMP_DESIGNEE:" + squad.getId() + ":" + target.getId() + ":" + System.currentTimeMillis()),
                    UserSignalService.NOTIFICATION);
        }
        return view(squad);
    }

    @Transactional
    public SquadDesignees remove(Squad squad, String userId) {
        repository.findBySquadIdAndUserId(squad.getId(), userId).ifPresent(repository::delete);
        return view(squad);
    }

    private User resolve(String userId, String email) {
        User u = null;
        if (userId != null && !userId.isBlank()) {
            u = userRepository.findById(userId.trim()).orElse(null);
        } else if (email != null && !email.isBlank()) {
            String e = email.trim();
            u = userRepository.findByEmail(e).or(() -> userRepository.findByEmail(e.toLowerCase(Locale.ROOT))).orElse(null);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Escolha uma pessoa da squad ou informe o e-mail da conta no portal.");
        }
        if (u == null || !u.isActive()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Não encontrei essa pessoa no portal. Ela precisa já ter entrado uma vez.");
        }
        return u;
    }

    private String nameOf(String userId) {
        if (userId == null) return null;
        return userRepository.findById(userId).map(AcompanhamentoDesigneeService::display).orElse(null);
    }

    private static String display(User u) {
        return u.getName() != null && !u.getName().isBlank() ? u.getName() : u.getEmail();
    }
}
