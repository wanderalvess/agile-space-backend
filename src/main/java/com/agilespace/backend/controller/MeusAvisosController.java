package com.agilespace.backend.controller;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.MeusAvisosService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Meu espaço › Notificações › Minhas squads: uma linha por squad em que quem chama tem vínculo. As squads vêm dos vínculos
 * de quem chama (nunca de parâmetro); administrador sem vínculo recebe lista vazia. Ver docs/avisos-api.md.
 */
@RestController
@RequestMapping("/api/me/avisos")
@RequiredArgsConstructor
public class MeusAvisosController {

    private final AcompanhamentoAccess access;
    private final MeusAvisosService service;

    @GetMapping("/squads")
    public ResponseEntity<MeusAvisosService.MinhasSquads> squads(HttpServletRequest request) {
        User user = access.currentUser(request);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(service.minhasSquads(user));
    }
}
