package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("SquadCockpitService - chave do cache de leitura")
class SquadCockpitInputsCacheTest {

    static Squad squad(String sprint, String sync, String updated) {
        Squad s = new Squad();
        s.setActiveSprintId(sprint);
        s.setLastSyncAt(sync);
        s.setUpdatedAt(updated);
        return s;
    }

    @Test
    @DisplayName("sincronizar, mudar a squad, trocar a sprint, o dia ou a visão de liderança fazem ler de novo")
    void chave() {
        LocalDate hoje = LocalDate.of(2026, 12, 17);
        String base = SquadCockpitService.inputsKey(squad("10", "t1", "u1"), "S", true, hoje);
        assertEquals(base, SquadCockpitService.inputsKey(squad("10", "t1", "u1"), "S", true, hoje));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("10", "t2", "u1"), "S", true, hoje));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("10", "t1", "u2"), "S", true, hoje));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("11", "t1", "u1"), "S", true, hoje));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("10", "t1", "u1"), "S", false, hoje));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("10", "t1", "u1"), "S", true, hoje.plusDays(1)));
        assertNotEquals(base, SquadCockpitService.inputsKey(squad("10", "t1", "u1"), "OUTRA", true, hoje));
    }
}
