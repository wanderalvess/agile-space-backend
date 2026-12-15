package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadCockpitService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Cockpit da sprint. Qualquer membro da squad lê o veredito e os critérios; a tabela de pessoas e o critério de horas
 * só chegam para a liderança (mesma regra do Resumo e do Acompanhamento).
 */
@RestController
@RequestMapping("/api/squads/{squadId}/cockpit")
@RequiredArgsConstructor
public class SquadCockpitController {

    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    private final SquadCockpitService cockpit;
    private final SquadAccessService access;

    @GetMapping
    public SquadCockpitService.Cockpit get(@PathVariable String squadId, HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        String userId = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        String role = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
        return cockpit.load(squadId, userId, role, LocalDate.now(ZONE));
    }
}
