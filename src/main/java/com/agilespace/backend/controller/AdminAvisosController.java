package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MeusAvisosService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Visão do administrador dos avisos de todas as squads, SÓ LEITURA: os avisos da squad são configurados pela liderança
 * de cada squad, nunca por aqui. O role=ADMIN de /api/admin/** é exigido pelo JwtAuthenticationFilter; o controller
 * confere de novo (defesa em profundidade). Ver docs/avisos-api.md.
 */
@RestController
@RequestMapping("/api/admin/avisos")
@RequiredArgsConstructor
public class AdminAvisosController {

    private final MeusAvisosService service;

    @GetMapping("/squads")
    public ResponseEntity<MeusAvisosService.AdminSquads> squads(HttpServletRequest request) {
        requireAdmin(request);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(service.todasAsSquads());
    }

    private static void requireAdmin(HttpServletRequest request) {
        Object role = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
        if (!(role instanceof String r) || !"ADMIN".equalsIgnoreCase(r)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acesso restrito a administradores");
        }
    }
}
