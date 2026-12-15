package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadHolidayService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("SquadHolidayController - membro lê, só liderança escreve")
class SquadHolidayControllerTest {

    SquadHolidayService service = mock(SquadHolidayService.class);
    SquadAccessService access = mock(SquadAccessService.class);
    SquadHolidayController controller = new SquadHolidayController(service, access);
    HttpServletRequest request = mock(HttpServletRequest.class);

    @BeforeEach
    void setup() {
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("u1");
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn("USER");
    }

    @Test
    @DisplayName("Listar exige acesso de leitura à squad")
    void listUsesReadAccess() {
        when(service.list("sq")).thenReturn(List.of());
        assertTrue(controller.list("sq", request).isEmpty());
        verify(access).requireSquadReadAccess("sq", request);
    }

    @Test
    @DisplayName("Quem não é da squad não lê nem consulta o serviço")
    void listDenied() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireSquadReadAccess("sq", request);
        assertThrows(ResponseStatusException.class, () -> controller.list("sq", request));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Intervalo: membro lê os dias expandidos; intervalo invertido ou longo demais dá 422")
    void betweenRange() {
        var from = LocalDate.of(2026, 12, 1);
        var to = LocalDate.of(2026, 12, 31);
        when(service.daysBetween("sq", from, to)).thenReturn(List.of(new SquadHolidayService.HolidayDay(LocalDate.of(2026, 12, 25), "Natal")));

        assertEquals(1, controller.between("sq", from, to, request).size());
        verify(access).requireSquadReadAccess("sq", request);
        assertThrows(ResponseStatusException.class, () -> controller.between("sq", to, from, request));
        assertThrows(ResponseStatusException.class, () -> controller.between("sq", from, from.plusYears(4), request));
    }

    @Test
    @DisplayName("Liderança cadastra (201) e remove (204)")
    void leadershipWrites() {
        when(access.isSquadLeadership("sq", "u1", "USER")).thenReturn(true);
        var body = new SquadHolidayService.CreateRequest(LocalDate.of(2026, 12, 25), "Natal", true);
        when(service.add("sq", body, "u1")).thenReturn(new SquadHolidayService.HolidayView("1", body.day(), "Natal", true));

        assertEquals(HttpStatus.CREATED, controller.add("sq", body, request).getStatusCode());
        assertEquals(HttpStatus.NO_CONTENT, controller.remove("sq", "1", request).getStatusCode());
        verify(service).remove("sq", "1");
    }

    @Test
    @DisplayName("Quem não é liderança leva 403 e nada é gravado")
    void memberCannotWrite() {
        when(access.isSquadLeadership("sq", "u1", "USER")).thenReturn(false);

        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> controller.add("sq", new SquadHolidayService.CreateRequest(LocalDate.now(), "x", true), request)).getStatusCode());
        assertThrows(ResponseStatusException.class, () -> controller.remove("sq", "1", request));
        verify(service, never()).add(any(), any(), any());
        verify(service, never()).remove(any(), any());
    }
}
