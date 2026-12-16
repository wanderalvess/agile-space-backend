package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.DiscrepanciaAvisoPessoalService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Preferencias PESSOAIS de aviso de discrepancias: qualquer membro da squad configura o proprio aviso (so sino). */
@RestController
@RequestMapping("/api/squads/{squadId}/discrepancias/meu-aviso")
@RequiredArgsConstructor
public class DiscrepanciaAvisoPessoalController {

    private final DiscrepanciaAvisoPessoalService service;

    @GetMapping
    public DiscrepanciaAvisoPessoalService.Aviso get(@PathVariable String squadId, HttpServletRequest request) {
        return service.get(squadId, userId(request), role(request));
    }

    @PutMapping
    public DiscrepanciaAvisoPessoalService.Aviso put(@PathVariable String squadId,
                                                     @RequestBody DiscrepanciaAvisoPessoalService.AvisoRequest body,
                                                     HttpServletRequest request) {
        return service.salvar(squadId, userId(request), role(request), body);
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
