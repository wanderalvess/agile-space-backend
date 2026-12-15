package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadHolidayService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Feriados da squad (Configurações › Datas). Leitura: qualquer membro da squad; escrita: só a liderança da squad
 * (inclui Agile Master) ou um administrador, a mesma regra do Planejamento.
 */
@RestController
@RequestMapping("/api/squads/{squadId}/holidays")
@RequiredArgsConstructor
public class SquadHolidayController {

    private final SquadHolidayService service;
    private final SquadAccessService squadAccessService;

    @GetMapping
    public List<SquadHolidayService.HolidayView> list(@PathVariable String squadId, HttpServletRequest request) {
        squadAccessService.requireSquadReadAccess(squadId, request);
        return service.list(squadId);
    }

    /** Dias de feriado entre duas datas (inclusive), com os recorrentes já repetidos por ano. Máx. 3 anos. */
    @GetMapping("/between")
    public List<SquadHolidayService.HolidayDay> between(@PathVariable String squadId,
            @RequestParam java.time.LocalDate from, @RequestParam java.time.LocalDate to, HttpServletRequest request) {
        squadAccessService.requireSquadReadAccess(squadId, request);
        if (to.isBefore(from) || to.isAfter(from.plusYears(3))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Intervalo inválido (máximo de 3 anos).");
        }
        return service.daysBetween(squadId, from, to);
    }

    @PostMapping
    public ResponseEntity<SquadHolidayService.HolidayView> add(@PathVariable String squadId,
            @RequestBody(required = false) SquadHolidayService.CreateRequest body, HttpServletRequest request) {
        requireLeadership(squadId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(service.add(squadId, body, userId(request)));
    }

    @DeleteMapping("/{holidayId}")
    public ResponseEntity<Void> remove(@PathVariable String squadId, @PathVariable String holidayId, HttpServletRequest request) {
        requireLeadership(squadId, request);
        service.remove(squadId, holidayId);
        return ResponseEntity.noContent().build();
    }

    private void requireLeadership(String squadId, HttpServletRequest request) {
        if (!squadAccessService.isSquadLeadership(squadId, userId(request),
                (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Só a liderança da squad ou um administrador pode alterar os feriados.");
        }
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }
}
