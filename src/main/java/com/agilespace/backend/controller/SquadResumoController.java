package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadPainelService;
import com.agilespace.backend.service.SquadResumoService;
import com.agilespace.backend.service.SquadService;
import com.agilespace.backend.service.UserUiPreferenceService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Cartões do Resumo ("Meu painel"). Qualquer membro da squad lê; metas com dono e o cartão de horas só chegam
 * para a liderança. Um endpoint por cartão, todos com a mesma forma de resposta.
 */
@RestController
@RequestMapping("/api/squads/{squadId}/resumo")
@RequiredArgsConstructor
public class SquadResumoController {

    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    private final SquadResumoService resumo;
    private final SquadPainelService painel;
    private final SquadAccessService access;
    private final SquadService squadService;
    private final UserUiPreferenceService prefs;

    private record Caller(String userId, boolean leadership) { }

    private Caller caller(String squadId, HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        String userId = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        String role = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
        return new Caller(userId, access.isSquadLeadership(squadId, userId, role));
    }

    private Integer sprintDays(String squadId) {
        Squad squad = squadService.getSquad(squadId).orElse(null);
        return squad == null ? null : resumo.sprintDays(squad).orElse(null);
    }

    private LocalDate sprintStart(String squadId) {
        Squad squad = squadService.getSquad(squadId).orElse(null);
        return squad == null ? null : resumo.sprintStart(squad).orElse(null);
    }

    @GetMapping("/cartoes/mudou-ontem")
    public SquadResumoService.Card mudou(@PathVariable String squadId, HttpServletRequest request) {
        Caller c = caller(squadId, request);
        return resumo.mudancas(squadId, c.leadership(), LocalDate.now(ZONE), sprintDays(squadId), sprintStart(squadId));
    }

    @GetMapping("/cartoes/{cardId}")
    public SquadResumoService.Card card(@PathVariable String squadId, @PathVariable String cardId, HttpServletRequest request) {
        Caller c = caller(squadId, request);
        if (SquadPainelService.isCustom(cardId)) {
            String role = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
            return painel.card(cardId, squadId, c.userId(), role, c.leadership(), LocalDate.now(ZONE));
        }
        Double goal = null;
        String owner = null;
        if (c.leadership()) {
            JsonNode g = prefs.get(c.userId(), UserUiPreferenceService.SQUAD_SUMMARY_GOALS);
            JsonNode mine = g == null ? null : g.path(squadId).path(cardId);
            if (mine != null && mine.path("valor").isNumber()) {
                goal = mine.path("valor").asDouble();
                owner = mine.path("dono").asText(null);
            }
        }
        return resumo.card(squadId, cardId, c.leadership(), LocalDate.now(ZONE), sprintDays(squadId), sprintStart(squadId), goal, owner);
    }

    @GetMapping("/fora-hoje")
    public SquadResumoService.Ausencias foraHoje(@PathVariable String squadId, HttpServletRequest request) {
        Caller c = caller(squadId, request);
        return resumo.foraHoje(squadId, c.leadership(), LocalDate.now(ZONE));
    }
}
