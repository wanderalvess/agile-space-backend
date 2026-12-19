package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.AcoesAvisoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Aviso diário das ações da sprint ("O que fazer agora"). Só a liderança da squad. */
@RestController
@RequestMapping("/api/squads/{squadId}/acoes/aviso")
@RequiredArgsConstructor
public class AcoesAvisoController {

    private final AcoesAvisoService service;

    @GetMapping
    public AcoesAvisoService.Aviso get(@PathVariable String squadId, HttpServletRequest request) {
        return service.get(squadId, userId(request), role(request));
    }

    @PutMapping
    public AcoesAvisoService.Aviso put(@PathVariable String squadId, @RequestBody AcoesAvisoService.AvisoRequest body,
                                       HttpServletRequest request) {
        return service.salvar(squadId, userId(request), role(request), body);
    }

    @PostMapping("/testar")
    public AcoesAvisoService.TesteResposta testar(@PathVariable String squadId, HttpServletRequest request) {
        return service.testar(squadId, userId(request), role(request));
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
