package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.service.SquadSprintPhotoStore.Item;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("HorasUnicas: história e subtarefas não somam a mesma hora duas vezes")
class HorasUnicasTest {

    private static final long H = 3600;

    private static SquadIssueSnapshot item(String key, String pai, long totalH, Long proprioH, String categoria) {
        return SquadIssueSnapshot.builder().jiraKey(key).parentKey(pai).sprintId("10").statusCategory(categoria)
                .estimateSec(totalH * H).remainingSec(totalH * H).loggedSec(totalH * H)
                .ownOriginalEstimateSec(proprioH == null ? null : proprioH * H)
                .ownRemainingSec(proprioH == null ? null : proprioH * H).build();
    }

    /** DEV 10h + QA 4h numa história sem estimativa própria: o Jira manda 14h na história. */
    private static List<SquadIssueSnapshot> historia(Long propria) {
        return List.of(item("A-1", null, 14 + (propria == null ? 0 : propria), propria, "indeterminate"),
                item("A-2", "A-1", 10, 10L, "done"), item("A-3", "A-1", 4, 4L, "new"));
    }

    @Test
    @DisplayName("DEV 10h + QA 4h dá 14h, e não 28h; o entregue é só a subtarefa pronta")
    void contaUmaVez() {
        Map<String, Long> est = HorasUnicas.estimativa(historia(null));
        assertEquals(14 * H, HorasUnicas.soma(est));
        assertEquals(0L, est.get("A-1"));
        assertEquals(10 * H, HorasUnicas.somaConcluidos(historia(null), est));
        assertEquals(14 * H, HorasUnicas.soma(HorasUnicas.restante(historia(null))));
        assertEquals(14 * H, HorasUnicas.soma(HorasUnicas.lancado(historia(null))));
    }

    @Test
    @DisplayName("Horas próprias da história entram, como no total do Jira")
    void historiaComHorasProprias() {
        assertEquals(16 * H, HorasUnicas.soma(HorasUnicas.estimativa(historia(2L))));
        assertEquals(16 * H, HorasUnicas.soma(HorasUnicas.lancado(historia(2L))));
    }

    @Test
    @DisplayName("História cujas subtarefas não estão no conjunto mantém o total")
    void semSubtarefasNoConjunto() {
        assertEquals(14 * H, HorasUnicas.soma(HorasUnicas.estimativa(historia(null).subList(0, 1))));
        assertEquals(0, HorasUnicas.soma(HorasUnicas.estimativa(List.of())));
    }

    @Test
    @DisplayName("Dia gravado na conta antiga é convertido na leitura; o novo e o objeto original não mudam")
    void historicoAntigo() {
        SquadDailySnapshot antigo = SquadDailySnapshot.builder().sprintId("10").scopeEstimateSec(28 * H).doneEstimateSec(10 * H)
                .remainingSec(28 * H).loggedSec(28 * H).doneIssues(1).build();
        SquadDailySnapshot novo = SquadDailySnapshot.builder().sprintId("10").scopeEstimateSec(14 * H).loggedSec(14 * H).horasUnicas(true).build();
        List<SquadDailySnapshot> out = HorasUnicas.historico(List.of(antigo, novo), historia(null));
        assertEquals(14 * H, out.get(0).getScopeEstimateSec());
        assertEquals(10 * H, out.get(0).getDoneEstimateSec());
        assertEquals(14 * H, out.get(0).getLoggedSec());
        assertEquals(1, out.get(0).getDoneIssues());
        assertEquals(28 * H, antigo.getScopeEstimateSec());
        assertSame(novo, out.get(1));
        assertEquals(28 * H, HorasUnicas.historico(List.of(antigo), List.of()).get(0).getScopeEstimateSec());
    }

    @Test
    @DisplayName("Foto antiga tira da história o que é das subtarefas; foto nova já nasce certa")
    void fotos() {
        List<Item> antiga = List.of(new Item("A-1", "t", "História", "s", "new", "Ana", 14 * H),
                new Item("A-2", "t", "Sub", "s", "new", "Ana", 10 * H), new Item("A-3", "t", "Sub", "s", "new", "Ana", 4 * H),
                new Item("A-4", "t", "Sub", "s", "new", "Ana", null));
        List<Item> ok = SquadSprintPhotoStore.semRepeticao(antiga, Map.of("A-2", "A-1", "A-3", "A-1"));
        assertEquals(14 * H, ok.stream().mapToLong(Item::estimate).sum());
        assertNull(ok.get(3).estimateSec());
        assertEquals(14 * H, SquadSprintPhotoStore.itemsOf(historia(null)).stream().mapToLong(Item::estimate).sum());
    }
}
