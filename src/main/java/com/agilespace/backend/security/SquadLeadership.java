package com.agilespace.backend.security;

import java.util.Set;

/**
 * Nomes de papel de squad que valem como liderança/governança. O cargo (User.jobTitle) deixou de contar na Fase 3 dos
 * papéis: é só um rótulo calculado do papel.
 */
public final class SquadLeadership {

    /**
     * Nomes de papel (ProjectMemberRole.roleName / Invite.roleName) que concedem governança. É a mesma lista que o
     * sync do Jira usa pra marcar isLeadership=true (JiraProfieldsService.LEADERSHIP_ROLE_NAMES), mais "ADMIN". (Etapa 4: "LEAD" saiu, o nível de conta LEAD deixou de existir.)
     * "SME" fica de fora: é papel de contribuidor (autoatribuível).
     */
    private static final Set<String> LEADERSHIP_ROLE_NAMES = Set.of(
            "AGILE MASTER", "AGILE COACH", "PRODUCT OWNER", "PRODUCT MANAGER",
            "PEOPLE LEAD", "TRIBE LEAD", "TEAM LEAD", "TECH LEAD", "SCRUM MASTER", "ADMIN"
    );

    private SquadLeadership() {
    }

    /**
     * O nome de papel é de liderança? Normaliza caixa, acento, hífen/underscore e espaços repetidos, pra que
     * "agile_master", "Agile-Master" e "AGILE  MASTER" não escapem (a roleKey de um papel é derivada do nome).
     */
    public static boolean isLeadershipRoleName(String roleName) {
        if (roleName == null || roleName.isBlank()) return false;
        String stripped = java.text.Normalizer.normalize(roleName, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        String key = stripped.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z]+", " ").trim();
        return LEADERSHIP_ROLE_NAMES.contains(key);
    }
}
