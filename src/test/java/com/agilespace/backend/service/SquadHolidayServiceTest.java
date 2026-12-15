package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadHoliday;
import com.agilespace.backend.repository.SquadHolidayRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("SquadHolidayService - feriados cadastrados uma vez por squad")
class SquadHolidayServiceTest {

    SquadHolidayRepository repo = mock(SquadHolidayRepository.class);
    SquadHolidayService service = new SquadHolidayService(repo);

    private static SquadHoliday h(String id, String day, String label, boolean recurring) {
        return SquadHoliday.builder().id(id).squadId("SQ").day(LocalDate.parse(day)).label(label)
                .recurring(recurring).createdAt(LocalDateTime.now()).build();
    }

    @BeforeEach
    void setup() {
        when(repo.save(any(SquadHoliday.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    @DisplayName("Feriado recorrente vale em todo ano; o pontual só no ano em que foi cadastrado")
    void betweenExpandsRecurring() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of(
                h("1", "2020-12-25", "Natal", true), h("2", "2026-12-14", "Ponte", false), h("3", "2025-12-14", "Ponte 25", false)));

        Map<LocalDate, String> out = service.between("SQ", LocalDate.of(2026, 12, 7), LocalDate.of(2027, 1, 8));

        assertEquals(Map.of(LocalDate.of(2026, 12, 25), "Natal", LocalDate.of(2026, 12, 14), "Ponte"), out);
    }

    @Test
    @DisplayName("Janela que atravessa o ano pega o recorrente dos dois anos")
    void betweenAcrossYears() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of(
                h("1", "2024-12-25", "Natal", true), h("2", "2024-01-01", "Confraternização", true)));

        var out = service.between("SQ", LocalDate.of(2026, 12, 21), LocalDate.of(2027, 1, 5));

        assertEquals(2, out.size());
        assertEquals("Natal", out.get(LocalDate.of(2026, 12, 25)));
        assertEquals("Confraternização", out.get(LocalDate.of(2027, 1, 1)));
    }

    @Test
    @DisplayName("daysBetween devolve lista ordenada por dia")
    void daysBetweenSorted() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of(h("1", "2020-12-25", "Natal", true), h("2", "2020-12-08", "Padroeira", true)));

        var out = service.daysBetween("SQ", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertEquals(List.of(new SquadHolidayService.HolidayDay(LocalDate.of(2026, 12, 8), "Padroeira"),
                new SquadHolidayService.HolidayDay(LocalDate.of(2026, 12, 25), "Natal")), out);
    }

    @Test
    @DisplayName("29/02 recorrente só cai em ano bissexto")
    void leapDay() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of(h("1", "2024-02-29", "Bissexto", true)));

        assertTrue(service.between("SQ", LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1)).isEmpty());
        assertEquals(1, service.between("SQ", LocalDate.of(2028, 2, 1), LocalDate.of(2028, 3, 1)).size());
    }

    @Test
    @DisplayName("Janela inválida ou falha de leitura devolve vazio, nunca lança")
    void betweenNeverThrows() {
        assertTrue(service.between(null, LocalDate.now(), LocalDate.now()).isEmpty());
        assertTrue(service.between("SQ", LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 1)).isEmpty());
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenThrow(new RuntimeException("db"));
        assertTrue(service.between("SQ", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10)).isEmpty());
    }

    @Test
    @DisplayName("Cadastra: nome aparado, recorrente por padrão, autor gravado")
    void addDefaults() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of());

        var v = service.add("SQ", new SquadHolidayService.CreateRequest(LocalDate.of(2026, 12, 25), "  Natal ", null), "u1");

        assertEquals("Natal", v.label());
        assertTrue(v.recurring());
        assertNotNull(v.id());
        verify(repo).save(argThat(x -> "u1".equals(x.getCreatedBy()) && "SQ".equals(x.getSquadId())));
    }

    @Test
    @DisplayName("Sem dia, nome longo demais ou dia repetido: 422 e nada é gravado")
    void addRejects() {
        when(repo.findBySquadIdOrderByDayAsc("SQ")).thenReturn(List.of(h("1", "2025-12-25", "Natal", true)));

        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> service.add("SQ", new SquadHolidayService.CreateRequest(null, "x", true), "u")).getStatusCode().value());
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> service.add("SQ", new SquadHolidayService.CreateRequest(LocalDate.of(2026, 1, 1), "x".repeat(121), true), "u")).getStatusCode().value());
        // 25/12 de outro ano colide com o recorrente existente; e um recorrente novo colide com o pontual do mesmo dia/mês
        assertThrows(ResponseStatusException.class,
                () -> service.add("SQ", new SquadHolidayService.CreateRequest(LocalDate.of(2026, 12, 25), "Natal", false), "u"));
        assertThrows(ResponseStatusException.class,
                () -> service.add("SQ", new SquadHolidayService.CreateRequest(LocalDate.of(2025, 12, 25), "Natal", true), "u"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("Remove só feriado da própria squad; senão 404")
    void remove() {
        when(repo.findByIdAndSquadId("1", "SQ")).thenReturn(Optional.of(h("1", "2026-12-25", "Natal", true)));
        when(repo.findByIdAndSquadId("9", "SQ")).thenReturn(Optional.empty());

        service.remove("SQ", "1");
        verify(repo).delete(any(SquadHoliday.class));
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.remove("SQ", "9")).getStatusCode().value());
    }
}
