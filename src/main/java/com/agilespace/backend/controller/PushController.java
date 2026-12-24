package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.PushService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Avisos no aparelho: cada pessoa só vê e muda os próprios aparelhos. Ver docs/avisos-no-aparelho-api.md. */
@RestController
@RequestMapping("/api/me/aparelhos")
@RequiredArgsConstructor
public class PushController {

    private final PushService service;

    public record Chaves(String p256dh, String auth) {}

    public record Body(String endpoint, Chaves keys, String nome) {}

    @GetMapping
    public ResponseEntity<PushService.Situacao> situacao(HttpServletRequest request) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(service.situacao(userId(request)));
    }

    @PostMapping
    public PushService.Aparelho ligar(@RequestBody Body body, HttpServletRequest request) {
        if (body == null || body.endpoint() == null || body.keys() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Faltam os dados do aparelho.");
        }
        return service.ligar(userId(request), body.endpoint(), body.keys().p256dh(), body.keys().auth(), body.nome());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> desligar(@PathVariable String id, HttpServletRequest request) {
        service.desligar(userId(request), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/teste")
    public PushService.Teste testar(@PathVariable String id, HttpServletRequest request) {
        return service.testar(userId(request), id);
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }
}
