package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadDiscrepanciasService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Discrepâncias dos dados do Jira na sprint ativa e a ação de notificar no Jira. Só liderança da squad. */
@RestController
@RequestMapping("/api/squads/{squadId}/discrepancias")
@RequiredArgsConstructor
public class SquadDiscrepanciasController {

    private final SquadDiscrepanciasService service;

    @GetMapping
    public SquadDiscrepanciasService.Resultado listar(@PathVariable String squadId,
                                                      @RequestParam(required = false) String tipo,
                                                      @RequestParam(required = false) String responsavel,
                                                      @RequestParam(required = false) String status,
                                                      HttpServletRequest request) {
        return service.listar(squadId, userId(request), role(request), tipo, responsavel, status);
    }

    @PostMapping("/notificar")
    public SquadDiscrepanciasService.NotificarResposta notificar(@PathVariable String squadId,
                                                                 @RequestBody SquadDiscrepanciasService.NotificarRequest body,
                                                                 HttpServletRequest request) {
        return service.notificar(squadId, userId(request), role(request), body);
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
