package com.agilespace.backend.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

/**
 * Nomes canônicos dos papéis na squad, num lugar só. O Jira e as telas antigas traziam o mesmo papel com grafias
 * diferentes ("QA" e "Analista de QA", "Developer" e "Desenvolvedor(a)"); aqui viram um nome só, e quem o Jira não
 * classifica fica {@link #SEM_PAPEL}: o sistema não adivinha papel pelo texto.
 */
public final class RoleNames {

    public static final String SEM_PAPEL = "Sem papel definido";
    public static final String SEM_PAPEL_KEY = "SEM_PAPEL";

    /** grafia normalizada (sem caixa nem acento) -> nome canônico gravado. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("qa", "QA"),
            Map.entry("analista de qa", "QA"),
            Map.entry("quality assurance", "QA"),
            Map.entry("developer", "Developer"),
            Map.entry("desenvolvedor", "Developer"),
            Map.entry("desenvolvedora", "Developer"),
            Map.entry("desenvolvedor(a)", "Developer"),
            Map.entry("dev", "Developer"),
            Map.entry("sem papel definido", SEM_PAPEL),
            Map.entry("sem papel", SEM_PAPEL));

    /** Papéis que o Jira pode trazer pelo nome exato (além dos aliases acima). */
    private static final Map<String, String> EXACT = Map.ofEntries(
            Map.entry("agile master", "Agile Master"),
            Map.entry("scrum master", "Scrum Master"),
            Map.entry("people lead", "People Lead"),
            Map.entry("product owner", "Product Owner"),
            Map.entry("tech lead", "Tech Lead"),
            Map.entry("designer", "Designer"),
            Map.entry("ux/designer", "UX/Designer"),
            Map.entry("ux", "UX"),
            Map.entry("sme", "SME"),
            Map.entry("stakeholder / observador", "Stakeholder / Observador"));

    private RoleNames() {}

    private static String norm(String v) {
        String t = Normalizer.normalize(v, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return t.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    /** Nome canônico quando o texto é um papel conhecido (por nome exato, nunca por "contém"); senão o texto aparado. */
    public static String canonical(String name) {
        if (name == null || name.isBlank()) return SEM_PAPEL;
        String n = norm(name);
        String hit = ALIASES.get(n);
        if (hit == null) hit = EXACT.get(n);
        return hit != null ? hit : name.trim();
    }

    /** Papel do Jira só vale se for um papel conhecido; qualquer outro texto vira "Sem papel definido" (sem adivinhar). */
    public static String fromJira(String rawJiraRole) {
        if (rawJiraRole == null || rawJiraRole.isBlank()) return SEM_PAPEL;
        String n = norm(rawJiraRole);
        String hit = ALIASES.get(n);
        if (hit == null) hit = EXACT.get(n);
        return hit != null ? hit : SEM_PAPEL;
    }

    public static boolean isSemPapel(String name) {
        return SEM_PAPEL.equals(canonical(name));
    }

    /** Chave do papel: "Sem papel definido" -> SEM_PAPEL, "QA" -> QA, "People Lead" -> PEOPLE_LEAD. */
    public static String keyOf(String roleName) {
        String c = canonical(roleName);
        if (SEM_PAPEL.equals(c)) return SEM_PAPEL_KEY;
        return c.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
    }
}
