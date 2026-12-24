package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.NotificationPreferenceService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Central de notificacoes da propria pessoa: so le e altera as preferencias dela. */
@RestController
@RequestMapping("/api/me/notificacoes/preferencias")
@RequiredArgsConstructor
public class NotificationPreferenceController {

    private final NotificationPreferenceService service;

    public record Body(Boolean ativo) {}

    @GetMapping
    public List<NotificationPreferenceService.Item> listar(HttpServletRequest request) {
        return service.listar(userId(request));
    }

    @PutMapping("/{tipo}")
    public List<NotificationPreferenceService.Item> definir(@PathVariable String tipo, @RequestBody Body body, HttpServletRequest request) {
        return service.definir(userId(request), tipo, body == null ? null : body.ativo());
    }

    /** Só nos aparelhos (celular e computador em que a pessoa ligou os avisos). */
    @PutMapping("/{tipo}/aparelho")
    public List<NotificationPreferenceService.Item> definirNoAparelho(@PathVariable String tipo, @RequestBody Body body, HttpServletRequest request) {
        return service.definirNoAparelho(userId(request), tipo, body == null ? null : body.ativo());
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }
}
