package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.repository.SquadDailySnapshotRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SquadResumoService - cartões do Meu painel")
class SquadResumoServiceTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 15);

    static SquadDailySnapshot snap(String date, int done, int stale) {
        return SquadDailySnapshot.builder().squadId("SQ").snapshotDate(date).doneIssues(done).staleIssues(stale)
                .inProgressIssues(1).bugIssues(0).loggedSec(36000L).build();
    }

    SquadDailySnapshotRepository repo = mock(SquadDailySnapshotRepository.class);
    SquadCalendarService cal = mock(SquadCalendarService.class);
    SquadMemberRepository members = mock(SquadMemberRepository.class);
    SquadResumoService service = new SquadResumoService(repo, cal, members, org.mockito.Mockito.mock(com.agilespace.backend.repository.SquadIssueSnapshotRepository.class));

    @Test
    @DisplayName("Sem nenhum retrato diário o cartão diz 'sem dado' e não inventa zero")
    void noDataIsNotZero() {
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), List.of(), TODAY, 14, 5.0, "Ana");
        assertEquals("sem-dado", c.estado());
        assertNull(c.valor());
        assertNull(c.meta());
    }

    @Test
    @DisplayName("Compara com o dia anterior e com o mesmo dia da sprint anterior; a conclusão sai do cálculo")
    void variationsAndConclusion() {
        var series = List.of(snap("2026-12-01", 4, 0), snap("2026-12-14", 9, 1), snap("2026-12-15", 12, 1));
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, 14, null, null);
        assertEquals(12.0, c.valor());
        assertEquals(3.0, c.variacao().ontem());
        assertEquals(8.0, c.variacao().sprintAnterior());
        assertEquals("hoje", c.janela());
        assertEquals("12 itens hoje, 3 a mais que o dia anterior e 8 a mais que o mesmo dia da sprint anterior.", c.conclusao());
    }

    @Test
    @DisplayName("Sem retrato do mesmo dia da sprint anterior, essa variação fica nula (sem falso zero)")
    void missingBaseStaysNull() {
        var series = List.of(snap("2026-12-14", 9, 1), snap("2026-12-15", 12, 1));
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, 14, null, null);
        assertNull(c.variacao().sprintAnterior());
        assertNull(SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, null, null, null).variacao().sprintAnterior());
    }

    @Test
    @DisplayName("O dia anterior não atravessa a virada de sprint: retrato de antes do início fica sem comparação")
    void yesterdayDoesNotCrossSprintBoundary() {
        var series = List.of(snap("2026-12-11", 83, 20), snap("2026-12-15", 11, 15));
        var cat = SquadResumoService.CATALOG.get("concluidos");
        var c = SquadResumoService.compute(cat, series, TODAY, 14, java.time.LocalDate.parse("2026-12-14"), null, null);
        assertEquals(11.0, c.valor());
        assertNull(c.variacao().ontem());
        assertFalse(c.conclusao().contains("a menos"));
        // sem o início da sprint (comportamento antigo) a comparação enganosa continuaria
        assertEquals(-72.0, SquadResumoService.compute(cat, series, TODAY, 14, null, null).variacao().ontem());
    }

    @Test
    @DisplayName("Retratos de outra sprint (id diferente) também não valem como dia anterior")
    void yesterdayStopsAtDifferentSprintId() {
        var antes = SquadDailySnapshot.builder().squadId("SQ").snapshotDate("2026-12-14").doneIssues(80).staleIssues(0)
                .inProgressIssues(1).bugIssues(0).loggedSec(0L).sprintId("A").build();
        var hoje = SquadDailySnapshot.builder().squadId("SQ").snapshotDate("2026-12-15").doneIssues(2).staleIssues(0)
                .inProgressIssues(1).bugIssues(0).loggedSec(0L).sprintId("B").build();
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), List.of(antes, hoje), TODAY, null, null, null);
        assertNull(c.variacao().ontem());
    }

    @Test
    @DisplayName("Dentro da mesma sprint o dia anterior continua valendo")
    void yesterdayInsideSameSprintStillWorks() {
        var a = SquadDailySnapshot.builder().squadId("SQ").snapshotDate("2026-12-14").doneIssues(9).staleIssues(1)
                .inProgressIssues(1).bugIssues(0).loggedSec(0L).sprintId("B").build();
        var b = SquadDailySnapshot.builder().squadId("SQ").snapshotDate("2026-12-15").doneIssues(12).staleIssues(1)
                .inProgressIssues(1).bugIssues(0).loggedSec(0L).sprintId("B").build();
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), List.of(a, b), TODAY, 14, java.time.LocalDate.parse("2026-12-14"), null, null);
        assertEquals(3.0, c.variacao().ontem());
        // dentro da sprint, o dia seguinte ao do início também vale mesmo sem sprintId
        var d1 = snap("2026-12-15", 9, 1);
        var d2 = snap("2026-12-16", 12, 1);
        var c2 = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), List.of(d1, d2), LocalDate.parse("2026-12-16"), 14, java.time.LocalDate.parse("2026-12-14"), null, null);
        assertEquals(3.0, c2.variacao().ontem());
    }

    @Test
    @DisplayName("Retrato antigo (sem sprintId) do próprio dia da virada não vale como dia anterior: pode ser da sprint velha")
    void legacySnapshotOnSprintStartDayIsNotTrusted() {
        var series = List.of(snap("2026-12-14", 83, 20), snap("2026-12-15", 11, 15));
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, 14, java.time.LocalDate.parse("2026-12-14"), null, null);
        assertNull(c.variacao().ontem());
    }

    @Test
    @DisplayName("Dado antigo avisa a data do último retrato em vez de dizer 'hoje'")
    void staleWindow() {
        var series = List.of(snap("2026-12-11", 7, 0));
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, null, null, null);
        assertEquals("até 11/12", c.janela());
        assertTrue(c.conclusao().contains("último dado de 11/12"));
    }

    @Test
    @DisplayName("Semáforo é regra fixa: verde na meta, amarelo perto, vermelho longe (maior e menor melhor)")
    void traffic() {
        assertEquals("verde", SquadResumoService.semaforo(SquadResumoService.Direction.HIGHER, 10, 10));
        assertEquals("amarelo", SquadResumoService.semaforo(SquadResumoService.Direction.HIGHER, 8, 10));
        assertEquals("vermelho", SquadResumoService.semaforo(SquadResumoService.Direction.HIGHER, 7, 10));
        assertEquals("verde", SquadResumoService.semaforo(SquadResumoService.Direction.LOWER, 0, 0));
        assertEquals("amarelo", SquadResumoService.semaforo(SquadResumoService.Direction.LOWER, 1, 0));
        assertEquals("vermelho", SquadResumoService.semaforo(SquadResumoService.Direction.LOWER, 2, 0));
    }

    @Test
    @DisplayName("Meta chega com dono e semáforo só para a liderança; cartão neutro nunca tem meta")
    void goalOnlyForLeadership() {
        when(repo.findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq("SQ"), any()))
                .thenReturn(List.of(snap("2026-12-15", 12, 3)));
        var lead = service.card("SQ", "parados", true, TODAY, null, null, 1.0, "Ana");
        assertEquals("Ana", lead.meta().dono());
        assertEquals("vermelho", lead.meta().semaforo());
        assertNull(service.card("SQ", "parados", false, TODAY, null, null, 1.0, "Ana").meta());
        assertNull(service.card("SQ", "em-andamento", true, TODAY, null, null, 1.0, "Ana").meta());
    }

    @Test
    @DisplayName("Horas são só da liderança; cartão desconhecido é 404")
    void hoursAndUnknown() {
        when(repo.findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq("SQ"), any()))
                .thenReturn(List.of(snap("2026-12-15", 1, 0)));
        assertThrows(ResponseStatusException.class, () -> service.card("SQ", "horas", false, TODAY, null, null, null, null));
        assertEquals(10.0, service.card("SQ", "horas", true, TODAY, null, null, null, null).valor());
        assertThrows(ResponseStatusException.class, () -> service.card("SQ", "xyz", true, TODAY, null, null, null, null));
    }

    @Test
    @DisplayName("O que mudou: sem horas para o membro comum e sem dado quando há um retrato só")
    void changes() {
        when(repo.findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq("SQ"), any()))
                .thenReturn(List.of(snap("2026-12-14", 9, 1), snap("2026-12-15", 12, 1)));
        var member = service.mudancas("SQ", false, TODAY, null, null);
        assertTrue(member.itens().stream().noneMatch(i -> i.rotulo().contains("Horas")));
        assertTrue(service.mudancas("SQ", true, TODAY, null, null).itens().stream().anyMatch(i -> i.rotulo().contains("Horas")));
        when(repo.findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq("SQ"), any()))
                .thenReturn(List.of(snap("2026-12-15", 12, 1)));
        assertEquals("sem-dado", service.mudancas("SQ", true, TODAY, null, null).estado());
    }

    @Test
    @DisplayName("Quem está fora: nome sempre, motivo só para a liderança, nunca conta do Jira nem e-mail")
    void outToday() {
        var calendar = new SquadCalendarService.Calendar(Map.of(), Map.of("acc1", Map.of(TODAY, "Férias")));
        when(cal.forSquad("SQ", TODAY, TODAY)).thenReturn(calendar);
        when(members.findBySquadIdOrderByDisplayNameAsc("SQ")).thenReturn(List.of(
                SquadMember.builder().jiraAccountId("ACC1").displayName("Ana").email("ana@x.com").build(),
                SquadMember.builder().jiraAccountId("ACC2").displayName("Bia").build()));
        var asMember = service.foraHoje("SQ", false, TODAY);
        assertEquals(1, asMember.pessoas().size());
        assertEquals("Ana", asMember.pessoas().get(0).nome());
        assertNull(asMember.pessoas().get(0).motivo());
        assertEquals("Férias", service.foraHoje("SQ", true, TODAY).pessoas().get(0).motivo());
    }

    @Test
    @DisplayName("Sem variação a conclusão concorda: igual ao dia anterior")
    void unchangedWordingAgrees() {
        var series = List.of(snap("2026-12-14", 9, 1), snap("2026-12-15", 9, 1));
        var c = SquadResumoService.compute(SquadResumoService.CATALOG.get("concluidos"), series, TODAY, null, null, null);
        assertEquals("9 itens hoje, igual ao dia anterior.", c.conclusao());
    }
}
