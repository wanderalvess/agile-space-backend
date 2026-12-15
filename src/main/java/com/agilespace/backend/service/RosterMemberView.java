package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadMember;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Visão do time para quem não lidera a squad: só nome e papel. Horas, e-mail, conta do Jira, vínculo de conta e notas de
 * calibragem ficam no servidor. A chave da linha vira um código opaco (não dá para chegar na conta do Jira por ele).
 * A linha da própria pessoa segue inteira: é o dado dela.
 */
public final class RosterMemberView {

    private RosterMemberView() {}

    /** Linhas redigidas para quem não é liderança. {@code callerUid}/{@code callerEmail} identificam a linha da própria pessoa. */
    public static List<SquadMember> forMember(List<SquadMember> roster, String squadId, String callerUid, String callerEmail) {
        String me = PersonIdentity.normEmail(callerEmail);
        return roster.stream().map(m -> isSelf(m, callerUid, me) ? m : redact(m, squadId)).toList();
    }

    private static boolean isSelf(SquadMember m, String callerUid, String normCallerEmail) {
        if (callerUid != null && !callerUid.isBlank() && callerUid.equals(m.getClaimedByUid())) return true;
        return normCallerEmail != null && normCallerEmail.equals(PersonIdentity.normEmail(m.getEmail()));
    }

    static SquadMember redact(SquadMember m, String squadId) {
        String code = "m-" + opaque(squadId + "|" + m.getJiraAccountId());
        return SquadMember.builder()
                .dbId(code).squadId(m.getSquadId()).jiraAccountId(code)
                .displayName(m.getDisplayName()).role(m.getRole()).inTeam(m.getInTeam()).build();
    }

    private static String opaque(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", h[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
