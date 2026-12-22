package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.service.SquadSprintPhotoStore.Item;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Fotos da sprint (V125): quando tirar, e a comparação do que entrou, saiu e mudou de estimativa. */
class SquadSprintPhotoServiceTest {

    private static final long H = 3600;

    @Mock private SquadSprintPhotoStore store;
    private SquadSprintPhotoService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new SquadSprintPhotoService(store);
    }

    private static Item item(String key, long hours, String category) {
        return new Item(key, "Título " + key, "Task", "Status", category, "Ana", hours < 0 ? null : hours * H);
    }

    private static SquadIssueSnapshot row(String key) {
        return SquadIssueSnapshot.builder().jiraKey(key).title("t").statusCategory("new").estimateSec(6 * H).build();
    }

    @Test
    void comparaOQueEntrouSaiuEMudouDeEstimativa() {
        List<Item> start = List.of(item("A-1", 6, "new"), item("A-2", 4, "new"), item("A-3", 8, "new"));
        List<Item> end = List.of(item("A-1", 9, "done"), item("A-3", 8, "done"), item("A-4", 5, "done"));

        SquadSprintPhotoService.Diff d = SquadSprintPhotoService.diff(start, end);

        assertEquals(List.of("A-4"), d.added().stream().map(SquadSprintPhotoService.Line::key).toList());
        assertEquals(List.of("A-2"), d.removed().stream().map(SquadSprintPhotoService.Line::key).toList());
        assertEquals(1, d.changed().size());
        assertEquals("A-1", d.changed().get(0).key());
        assertEquals(6 * H, d.changed().get(0).fromSec());
        assertEquals(9 * H, d.changed().get(0).toSec());
        assertEquals(5 * H, d.addedSec());
        assertEquals(4 * H, d.removedSec());
        assertEquals(3 * H, d.changedNetSec());
        // concluídos: A-1 e A-3 eram da foto; A-4 entrou depois
        assertEquals(2, d.deliveredFromStart().count());
        assertEquals(17 * H, d.deliveredFromStart().estimateSec());
        assertEquals(1, d.deliveredAdded().count());
        assertEquals(5 * H, d.deliveredAdded().estimateSec());
    }

    @Test
    void oTotalFinalFechaComInicioMaisEntrouMenosSaiuMaisMudancas() {
        List<Item> start = List.of(item("A-1", 6, "new"), item("A-2", 4, "new"), item("A-3", 8, "new"));
        List<Item> end = List.of(item("A-1", 9, "new"), item("A-3", 8, "new"), item("A-4", 5, "new"));
        SquadSprintPhotoService.Diff d = SquadSprintPhotoService.diff(start, end);
        long startTotal = 18 * H, endTotal = 22 * H;
        assertEquals(endTotal, startTotal + d.addedSec() - d.removedSec() + d.changedNetSec());
    }

    @Test
    void semEstimativaContaComoZeroEAparecePorMudar() {
        SquadSprintPhotoService.Diff d = SquadSprintPhotoService.diff(
                List.of(item("A-1", -1, "new")), List.of(item("A-1", 3, "new")));
        assertEquals(1, d.changed().size());
        assertNull(d.changed().get(0).fromSec());
        assertEquals(3 * H, d.changed().get(0).toSec());
        assertEquals(3 * H, d.changedNetSec());
    }

    @Test
    void sprintIgualNaoTemDiferencas() {
        List<Item> same = List.of(item("A-1", 6, "new"));
        SquadSprintPhotoService.Diff d = SquadSprintPhotoService.diff(same, same);
        assertTrue(d.added().isEmpty() && d.removed().isEmpty() && d.changed().isEmpty());
    }

    @Test
    void ultimoDiaLeOFimNoFusoDaSquad() {
        // 31/12 02:00Z = 30/12 23:00 em São Paulo: o último dia é 30, não 31
        assertEquals(LocalDate.of(2026, 12, 30), SquadSprintPhotoService.dayOf("2026-12-31T02:00:00.000Z"));
        assertEquals(LocalDate.of(2026, 12, 18), SquadSprintPhotoService.dayOf("2026-12-18"));
        assertNull(SquadSprintPhotoService.dayOf("  "));
        assertNull(SquadSprintPhotoService.dayOf("lixo"));
    }

    @Test
    void fotoDoFimSoValeNoUltimoDiaOuDepois() {
        String end = "2026-12-18T20:00:00.000Z";
        assertFalse(SquadSprintPhotoService.endPhotoDue(end, LocalDate.of(2026, 12, 17)));
        assertTrue(SquadSprintPhotoService.endPhotoDue(end, LocalDate.of(2026, 12, 18)));
        assertTrue(SquadSprintPhotoService.endPhotoDue(end, LocalDate.of(2026, 12, 19)));
        assertFalse(SquadSprintPhotoService.endPhotoDue(null, LocalDate.of(2026, 12, 19)));
    }

    @Test
    void primeiroSyncTiraAFotoDoInicioUmaSoVez() {
        when(store.exists("sq", "10", "START")).thenReturn(false);
        service.onSync("sq", "10", "Sprint 10", "2099-01-01T10:00:00.000Z", "2099-01-14T20:00:00.000Z", List.of(row("A-1")), Instant.now());
        verify(store).save(eq("sq"), eq("10"), eq("START"), eq("Sprint 10"), any(), any(), any(), anyList());
        verify(store, never()).save(any(), any(), eq("END"), any(), any(), any(), any(), anyList());

        reset(store);
        when(store.exists("sq", "10", "START")).thenReturn(true);
        service.onSync("sq", "10", "Sprint 10", "2099-01-01T10:00:00.000Z", "2099-01-14T20:00:00.000Z", List.of(row("A-1")), Instant.now());
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any(), anyList());
    }

    @Test
    void noUltimoDiaARefazACadaSync() {
        when(store.exists("sq", "10", "START")).thenReturn(true);
        service.onSync("sq", "10", "S", "2020-01-01T10:00:00.000Z", "2020-01-14T20:00:00.000Z", List.of(row("A-1")), Instant.now());
        service.onSync("sq", "10", "S", "2020-01-01T10:00:00.000Z", "2020-01-14T20:00:00.000Z", List.of(row("A-1"), row("A-2")), Instant.now());
        verify(store, times(2)).save(eq("sq"), eq("10"), eq("END"), any(), any(), any(), any(), anyList());
    }

    @Test
    void falhaAoGravarNaoDerrubaOSync() {
        when(store.exists(any(), any(), any())).thenThrow(new RuntimeException("banco fora"));
        assertDoesNotThrow(() -> service.onSync("sq", "10", "S", null, null, List.of(row("A-1")), Instant.now()));
    }

    @Test
    void naViradaTiraOFimSoSeFaltaEExisteOInicio() {
        SquadSprintPhotoStore.Photo start = new SquadSprintPhotoStore.Photo("10", "START", "S", "a", "b", Instant.now(), List.of());
        when(store.exists("sq", "10", "END")).thenReturn(false);
        when(store.load("sq", "10", "START")).thenReturn(Optional.of(start));
        service.onRollover("sq", "10", List.of(row("A-1")), Instant.now());
        verify(store).save(eq("sq"), eq("10"), eq("END"), eq("S"), any(), any(), any(), anyList());

        reset(store);
        when(store.exists("sq", "10", "END")).thenReturn(true);
        service.onRollover("sq", "10", List.of(row("A-1")), Instant.now());
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any(), anyList());

        reset(store);
        when(store.exists("sq", "10", "END")).thenReturn(false);
        when(store.load("sq", "10", "START")).thenReturn(Optional.empty());
        service.onRollover("sq", "10", List.of(row("A-1")), Instant.now());
        verify(store, never()).save(any(), any(), any(), any(), any(), any(), any(), anyList());
    }

    @Test
    void sprintAtivaSemFotoDoFimComparaComAgoraESemInicioNaoCompara() {
        SquadSprintPhotoStore.Photo start = new SquadSprintPhotoStore.Photo("10", "START", "S", "a", "b", Instant.now(),
                List.of(item("A-1", 6, "new")));
        when(store.load("sq", "10", "START")).thenReturn(Optional.of(start));
        when(store.load("sq", "10", "END")).thenReturn(Optional.empty());

        SquadSprintPhotoService.Comparison c = service.compare("sq", "10", true, List.of(row("A-1"), row("A-2"))).orElseThrow();
        assertEquals("AGORA", c.endKind());
        assertEquals(1, c.diff().added().size());

        SquadSprintPhotoService.Comparison closed = service.compare("sq", "10", false, null).orElseThrow();
        assertNull(closed.endKind());
        assertNull(closed.diff());

        when(store.load("sq", "99", "START")).thenReturn(Optional.empty());
        assertTrue(service.compare("sq", "99", true, List.of()).isEmpty());
    }

    @Test
    void resumeASprintComCrescimentoERotatividade() {
        List<Item> start = List.of(item("A-1", 6, "new"), item("A-2", 4, "new"), item("A-3", 8, "new")); // 18 h
        List<Item> end = List.of(item("A-1", 9, "done"), item("A-3", 8, "done"), item("A-4", 5, "done")); // 22 h
        SquadSprintPhotoService.Comparison c = new SquadSprintPhotoService.Comparison("10", "S10", null, null, false,
                Instant.now(), Instant.now(), "FIM", new SquadSprintPhotoService.Totals(3, 18 * H),
                new SquadSprintPhotoService.Totals(3, 22 * H), SquadSprintPhotoService.diff(start, end));

        SquadSprintPhotoService.SprintChange r = SquadSprintPhotoService.summarize(c);

        assertEquals(1, r.addedCount());
        assertEquals(5 * H, r.addedSec());
        assertEquals(1, r.removedCount());
        assertEquals(4 * H, r.removedSec());
        assertEquals(3 * H, r.changedAbsSec());
        assertEquals(22.2, r.growthPct()); // (22-18)/18
        assertEquals(66.7, r.churnPct()); // (5+4+3)/18
    }

    @Test
    void mudancaDeEstimativaParaBaixoContaEmModuloNaRotatividade() {
        List<Item> start = List.of(item("A-1", 10, "new"));
        List<Item> end = List.of(item("A-1", 4, "new"));
        SquadSprintPhotoService.Comparison c = new SquadSprintPhotoService.Comparison("10", "S10", null, null, false,
                Instant.now(), Instant.now(), "FIM", new SquadSprintPhotoService.Totals(1, 10 * H),
                new SquadSprintPhotoService.Totals(1, 4 * H), SquadSprintPhotoService.diff(start, end));

        SquadSprintPhotoService.SprintChange r = SquadSprintPhotoService.summarize(c);

        assertEquals(6 * H, r.changedAbsSec());
        assertEquals(-60.0, r.growthPct());
        assertEquals(60.0, r.churnPct());
    }

    @Test
    void semHorasNoInicioNaoInventaPercentual() {
        List<Item> start = List.of(item("A-1", -1, "new"));
        List<Item> end = List.of(item("A-1", 3, "new"));
        SquadSprintPhotoService.Comparison c = new SquadSprintPhotoService.Comparison("10", "S10", null, null, false,
                Instant.now(), Instant.now(), "FIM", new SquadSprintPhotoService.Totals(1, 0),
                new SquadSprintPhotoService.Totals(1, 3 * H), SquadSprintPhotoService.diff(start, end));

        SquadSprintPhotoService.SprintChange r = SquadSprintPhotoService.summarize(c);

        assertNull(r.growthPct());
        assertNull(r.churnPct());
    }

    @Test
    void sprintEncerradaSemFotoDoFimDevolveSoOInicio() {
        SquadSprintPhotoService.Comparison c = new SquadSprintPhotoService.Comparison("10", "S10", null, null, false,
                Instant.now(), null, null, new SquadSprintPhotoService.Totals(3, 18 * H), null, null);

        SquadSprintPhotoService.SprintChange r = SquadSprintPhotoService.summarize(c);

        assertEquals(3, r.startCount());
        assertEquals(0, r.endCount());
        assertNull(r.endKind());
        assertNull(r.growthPct());
    }
}
