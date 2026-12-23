package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MeuEspacoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** "Meu espaço": leituras da própria pessoa. A identidade vem sempre do token, nunca do pedido. */
@RestController
@RequestMapping("/api/me/meu-espaco")
@RequiredArgsConstructor
public class MeuEspacoController {

    private final MeuEspacoService service;

    @GetMapping("/hoje")
    public ResponseEntity<MeuEspacoService.Hoje> hoje(HttpServletRequest request) {
        return noStore(service.hoje(userId(request), role(request)));
    }

    @GetMapping("/calendario")
    public ResponseEntity<MeuEspacoService.Calendario> calendario(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate,
            HttpServletRequest request) {
        return noStore(service.calendario(userId(request), role(request), de, ate));
    }

    @GetMapping("/historico")
    public ResponseEntity<List<MeuEspacoService.Sessao>> historico(HttpServletRequest request) {
        return noStore(service.historico(userId(request), role(request)));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
