package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Uma regra só para "qual é a conta do Jira desta pessoa nesta squad", usada pelos lembretes pessoais, pelo aviso
 * pessoal de discrepâncias e por Meu espaço › Notificações (Minhas squads):
 * <ol>
 *   <li>a linha do time da squad que a pessoa reivindicou ("Sou eu", {@code claimed_by_uid}) e que tem conta do Jira;</li>
 *   <li>senão, {@code users.jira_account_id}, quando bate com uma linha do time daquela squad.</li>
 * </ol>
 * Nome nunca conta (é editável e tem homônimos).
 */
@Service
@RequiredArgsConstructor
public class JiraIdentityService {

    private final SquadMemberRepository memberRepository;
    private final UserRepository userRepository;

    /** As linhas do time que são desta pessoa, uma por squad (com conta do Jira). */
    public List<SquadMember> linhasDaPessoa(String userId) {
        return linhasDaPessoa(memberRepository, userRepository, userId);
    }

    /** A conta do Jira da pessoa na squad, ou null quando não se reconhece. */
    public String contaNaSquad(String userId, String squadId) {
        if (userId == null || squadId == null || squadId.isBlank()) return null;
        for (SquadMember m : linhasDaPessoa(userId)) {
            if (MembershipService.sameSquad(m.getSquadId(), squadId)) return m.getJiraAccountId().trim();
        }
        return null;
    }

    /** Mesma regra para quem monta o serviço à mão (PersonalAlertService guarda os repositórios). */
    static List<SquadMember> linhasDaPessoa(SquadMemberRepository members, UserRepository users, String userId) {
        Map<String, SquadMember> porSquad = new LinkedHashMap<>();
        if (userId == null) return List.of();
        for (SquadMember m : members.findByClaimedByUid(userId)) {
            if (temConta(m)) porSquad.putIfAbsent(m.getSquadId(), m);
        }
        String jira = users.findById(userId).map(User::getJiraAccountId).filter(j -> j != null && !j.isBlank())
                .map(String::trim).orElse(null);
        if (jira != null) {
            for (SquadMember m : members.findByUserIdentifier(jira)) {
                if (temConta(m) && m.getJiraAccountId().trim().equalsIgnoreCase(jira)) porSquad.putIfAbsent(m.getSquadId(), m);
            }
        }
        return new ArrayList<>(porSquad.values());
    }

    private static boolean temConta(SquadMember m) {
        return m != null && m.getSquadId() != null && m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank();
    }
}
