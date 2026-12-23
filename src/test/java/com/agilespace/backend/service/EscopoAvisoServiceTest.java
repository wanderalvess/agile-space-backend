package com.agilespace.backend.service;

import com.agilespace.backend.service.SquadSprintPhotoService.SprintChange;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EscopoAvisoServiceTest {

    private static SprintChange sprint(int entraram, long inicioH, long fimH, Double pct) {
        return new SprintChange("10", "S10", null, null, true, "AGORA", 5, inicioH * 3600, 5 + entraram, fimH * 3600,
                entraram, (fimH - inicioH) * 3600, 0, 0, 0, 0, pct, pct);
    }

    @Test
    @DisplayName("Avisa a partir de 10%, um aviso por degrau, e só se entrou item")
    void degraus() {
        assertEquals(0, EscopoAvisoService.degrau(sprint(1, 100, 109, 9.0)));
        assertEquals(10, EscopoAvisoService.degrau(sprint(2, 100, 119, 19.0)));
        assertEquals(20, EscopoAvisoService.degrau(sprint(3, 100, 120, 20.0)));
        assertEquals(0, EscopoAvisoService.degrau(sprint(0, 100, 130, 30.0)));
        assertEquals(0, EscopoAvisoService.degrau(sprint(2, 0, 30, null)));
    }

    @Test
    @DisplayName("Texto diz quantos itens, quantas horas e o total")
    void texto() {
        assertEquals("Entraram 2 itens (15 h). O total foi de 100 h para 115 h, 15% a mais.",
                EscopoAvisoService.texto(sprint(2, 100, 115, 15.0)));
    }

    @Test
    @DisplayName("O tipo aparece na central de notificações e pode ser desligado")
    void catalogo() {
        assertTrue(NotificationCatalog.porDedupeKey(EscopoAvisoService.DEDUPE + "SQ:10:20").orElseThrow().opcional());
    }
}
