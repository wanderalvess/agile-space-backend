package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.PersonalAlertService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Avisos pessoais da pessoa logada (lembrete de horas, itens parados, resumo semanal). Cada um só lê e muda o seu.
 */
@RestController
@RequestMapping("/api/me/avisos-pessoais")
@RequiredArgsConstructor
public class PersonalAlertController {

    /** Intervalo mínimo entre dois testes da mesma pessoa: o botão não vira disparador de mensagens. */
    static final long TEST_COOLDOWN_MILLIS = 10_000L;

    private final PersonalAlertService service;
    private final Map<String, Long> lastTestByUser = new ConcurrentHashMap<>();

    @GetMapping
    public ResponseEntity<List<PersonalAlertService.Aviso>> list(HttpServletRequest request) {
        return noStore(service.listar(userId(request)));
    }

    @PutMapping("/{tipo}")
    public ResponseEntity<PersonalAlertService.Aviso> save(@PathVariable String tipo, @RequestBody PersonalAlertService.Request body,
                                                           HttpServletRequest request) {
        return noStore(service.salvar(userId(request), tipo, body));
    }

    @PostMapping("/{tipo}/teste")
    public ResponseEntity<PersonalAlertService.Teste> test(@PathVariable String tipo, HttpServletRequest request) {
        String userId = userId(request);
        long now = System.currentTimeMillis();
        Long last = lastTestByUser.put(userId, now);
        if (last != null && now - last < TEST_COOLDOWN_MILLIS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Aguarde alguns segundos antes de testar de novo.");
        }
        return noStore(service.testar(userId, tipo));
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
