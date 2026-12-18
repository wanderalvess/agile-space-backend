package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.service.SquadCalendarService.Calendar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("SquadPainelService - cartões de horas sem apontamento e de capacidade")
class SquadPainelServiceTest {

    // 2026-12-17 é quinta-feira; o último dia útil antes é quarta, 16/12.
    static final LocalDate HOJE = LocalDate.of(2026, 12, 17);
    static final LocalDate QUARTA = LocalDate.of(2026, 12, 16);

    static SquadMember membro(String conta, String nome) {
        return SquadMember.builder().jiraAccountId(conta).displayName(nome).role("Developer").build();
    }

    static SquadWorklogDay horas(String conta, LocalDate dia, long seg) {
        return SquadWorklogDay.builder().authorId(conta).workDay(dia).seconds(seg).build();
    }

    static SquadCockpitService.Inputs entrada(Calendar cal, LocalDate inicio, List<SquadMember> roster, List<SquadWorklogDay> logs) {
        return new SquadCockpitService.Inputs("s1", "sp1", "Sprint 14", HOJE, inicio, inicio == null ? null : inicio.plusDays(13), cal,
                List.of(), List.of(), false, List.<SquadDailySnapshot>of(), roster, 6.0, logs, List.of(), Map.of(), List.of(), true);
    }

    @Test
    @DisplayName("lista quem não lançou nada no último dia útil e ordena por nome")
    void listaQuemFaltou() {
        var roster = List.of(membro("b", "Bruno"), membro("a", "Ana"), membro("c", "Carla"));
        var logs = List.of(horas("c", QUARTA, 3600), horas("a", QUARTA.minusDays(1), 3600));
        var card = SquadPainelService.semApontamento(entrada(Calendar.empty(), LocalDate.of(2026, 12, 7), roster, logs), roster);
        assertEquals("ok", card.estado());
        assertEquals(2.0, card.valor());
        assertEquals(List.of("Ana", "Bruno"), card.itens().stream().map(i -> i.rotulo()).toList());
        assertTrue(card.conclusao().contains("16/12"), card.conclusao());
    }

    @Test
    @DisplayName("quem estava de folga no dia não conta como faltando")
    void folgaNaoConta() {
        var roster = List.of(membro("a", "Ana"), membro("b", "Bruno"));
        var cal = new Calendar(Map.of(), Map.of("a", Map.of(QUARTA, "férias")));
        var card = SquadPainelService.semApontamento(entrada(cal, LocalDate.of(2026, 12, 7), roster, List.of()), roster);
        assertEquals(1.0, card.valor());
        assertEquals("Bruno", card.itens().get(0).rotulo());
    }

    @Test
    @DisplayName("feriado pula para o dia útil anterior")
    void feriadoPula() {
        var roster = List.of(membro("a", "Ana"));
        var cal = new Calendar(Map.of(QUARTA, "Feriado"), Map.of());
        var card = SquadPainelService.semApontamento(entrada(cal, LocalDate.of(2026, 12, 7), roster, List.of()), roster);
        assertTrue(card.conclusao().contains("15/12"), card.conclusao());
    }

    @Test
    @DisplayName("sem dado quando o último dia útil é anterior ao início da sprint")
    void antesDaSprint() {
        var roster = List.of(membro("a", "Ana"));
        var card = SquadPainelService.semApontamento(entrada(Calendar.empty(), HOJE, roster, List.of()), roster);
        assertEquals("sem-dado", card.estado());
        assertEquals(null, card.valor());
    }

    @Test
    @DisplayName("todos lançaram: valor zero e frase de confirmação")
    void todosLancaram() {
        var roster = List.of(membro("a", "Ana"));
        var card = SquadPainelService.semApontamento(entrada(Calendar.empty(), LocalDate.of(2026, 12, 7), roster,
                List.of(horas("a", QUARTA, 7200))), roster);
        assertEquals(0.0, card.valor());
        assertTrue(card.conclusao().startsWith("Todas as 1 pessoas"), card.conclusao());
    }

    @Test
    @DisplayName("capacidade conta quem passa de 120% e ordena do mais carregado")
    void capacidadeAcima() {
        var pessoas = List.of(
                new SquadCockpitService.Pessoa("Ana", "Developer", 10.0, 10.0, 90.0, 1, null),
                new SquadCockpitService.Pessoa("Bruno", "Developer", 10.0, 10.0, 128.0, 2, "carga alta"),
                new SquadCockpitService.Pessoa("Carla", "QA", 10.0, 10.0, null, 0, null));
        var card = SquadPainelService.capacidade(pessoas);
        assertEquals(1.0, card.valor());
        assertEquals("Bruno", card.itens().get(0).rotulo());
        assertEquals(2, card.itens().size());
        assertTrue(card.conclusao().contains("Vale redistribuir"), card.conclusao());
    }

    @Test
    @DisplayName("capacidade sem nenhuma carga calculável volta sem dado")
    void capacidadeSemDado() {
        var card = SquadPainelService.capacidade(List.of(new SquadCockpitService.Pessoa("Ana", "Developer", 0.0, 0.0, null, 0, null)));
        assertEquals("sem-dado", card.estado());
    }

    @Test
    @DisplayName("horas concluídas em % lê do retrato e some sem escopo")
    void progressoHoras() {
        var def = SquadResumoService.CATALOG.get("progresso-horas");
        var s = new SquadDailySnapshot();
        s.setScopeEstimateSec(117L * 3600);
        s.setDoneEstimateSec(30L * 3600);
        assertEquals(25.6, def.read().apply(s));
        s.setScopeEstimateSec(0L);
        assertEquals(null, def.read().apply(s));
    }

    @Test
    @DisplayName("sprint já terminou antes do último dia útil: sem dado, não acusa todo mundo")
    void depoisDoFimDaSprint() {
        var roster = List.of(membro("a", "Ana"));
        var in = new SquadCockpitService.Inputs("s1", "sp1", "Sprint 14", HOJE, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 11), Calendar.empty(),
                List.of(), List.of(), false, List.<SquadDailySnapshot>of(), roster, 6.0, List.of(), List.of(), Map.of(), List.of(), true);
        assertEquals("sem-dado", SquadPainelService.semApontamento(in, roster).estado());
    }

    @Test
    @DisplayName("leitura de horas de antes do fim do dia: sem dado; leitura boa: confere")
    void leituraDasHoras() {
        var roster = List.of(membro("a", "Ana"));
        var in = entrada(Calendar.empty(), LocalDate.of(2026, 12, 7), roster, List.of());
        var velha = com.agilespace.backend.domain.SquadWorklogSync.builder().squadId("s1").status("OK")
                .syncedAt(QUARTA.atTime(15, 0)).windowFrom(QUARTA.minusDays(10)).windowTo(QUARTA).build();
        assertEquals("sem-dado", SquadPainelService.semApontamento(in, roster, velha).estado());
        assertEquals("sem-dado", SquadPainelService.semApontamento(in, roster, null).estado());
        var boa = com.agilespace.backend.domain.SquadWorklogSync.builder().squadId("s1").status("OK")
                .syncedAt(HOJE.atTime(7, 30)).windowFrom(QUARTA.minusDays(10)).windowTo(QUARTA).build();
        assertEquals("ok", SquadPainelService.semApontamento(in, roster, boa).estado());
    }
}
