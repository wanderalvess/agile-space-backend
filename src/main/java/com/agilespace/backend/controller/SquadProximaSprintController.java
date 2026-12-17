package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadProximaSprintService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Horas alocadas por papel e por pessoa na próxima sprint do quadro (ainda não iniciada no Jira). Só leitura e só da
 * liderança da squad: mostra horas por pessoa, como o Acompanhamento.
 */
@RestController
@RequestMapping("/api/squads/{squadId}/proxima-sprint")
@RequiredArgsConstructor
public class SquadProximaSprintController {

    private final SquadProximaSprintService service;
    private final SquadAccessService access;

    @GetMapping
    public SquadProximaSprintService.Resultado get(@PathVariable String squadId, HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        String userId = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        String role = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
        if (!access.isSquadLeadership(squadId, userId, role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A próxima sprint é só da liderança da squad.");
        }
        return service.carregar(squadId, userId);
    }
}
