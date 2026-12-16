package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.DiscrepanciaAvisoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Aviso automatico de discrepancias da sprint (frequencia definida pela lideranca da squad). So lideranca. */
@RestController
@RequestMapping("/api/squads/{squadId}/discrepancias/aviso")
@RequiredArgsConstructor
public class DiscrepanciaAvisoController {

    private final DiscrepanciaAvisoService service;

    @GetMapping
    public DiscrepanciaAvisoService.Aviso get(@PathVariable String squadId, HttpServletRequest request) {
        return service.get(squadId, userId(request), role(request));
    }

    @PutMapping
    public DiscrepanciaAvisoService.Aviso put(@PathVariable String squadId,
                                              @RequestBody DiscrepanciaAvisoService.AvisoRequest body,
                                              HttpServletRequest request) {
        return service.salvar(squadId, userId(request), role(request), body);
    }

    @PostMapping("/testar")
    public DiscrepanciaAvisoService.TesteResposta testar(@PathVariable String squadId, HttpServletRequest request) {
        return service.testar(squadId, userId(request), role(request));
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
