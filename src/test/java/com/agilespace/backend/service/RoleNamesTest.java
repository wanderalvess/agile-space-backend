package com.agilespace.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoleNames - um nome só por papel, sem adivinhar")
class RoleNamesTest {

    @Test
    @DisplayName("QA e Analista de QA, Developer e Desenvolvedor(a) viram um nome só (sem caixa nem acento)")
    void duplicatesBecomeOne() {
        for (String v : new String[] {"QA", "qa", " Analista de QA ", "ANALISTA DE QA", "Quality Assurance"}) {
            assertEquals("QA", RoleNames.canonical(v), v);
            assertEquals("QA", RoleNames.keyOf(v), v);
        }
        for (String v : new String[] {"Developer", "Desenvolvedor(a)", "desenvolvedora", "Dev"}) {
            assertEquals("Developer", RoleNames.canonical(v), v);
            assertEquals("DEVELOPER", RoleNames.keyOf(v), v);
        }
    }

    @Test
    @DisplayName("Sem papel e texto desconhecido: canonical mantém o texto, fromJira não adivinha")
    void noGuessing() {
        assertEquals(RoleNames.SEM_PAPEL, RoleNames.canonical(null));
        assertEquals(RoleNames.SEM_PAPEL, RoleNames.canonical("  "));
        assertEquals("Desenvolvedor Backend", RoleNames.canonical("Desenvolvedor Backend"));
        assertEquals(RoleNames.SEM_PAPEL, RoleNames.fromJira("Desenvolvedor Backend"));
        assertEquals(RoleNames.SEM_PAPEL, RoleNames.fromJira("Administrators"));
        assertEquals("People Lead", RoleNames.fromJira("people lead"));
        assertEquals(RoleNames.SEM_PAPEL_KEY, RoleNames.keyOf(null));
        assertTrue(RoleNames.isSemPapel("sem papel"));
    }
}
