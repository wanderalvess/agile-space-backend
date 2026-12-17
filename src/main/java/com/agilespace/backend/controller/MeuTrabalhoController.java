package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MeuTrabalhoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** "Meu trabalho no Jira" da pessoa logada: cada um só lê e escreve o que é seu. */
@RestController
@RequestMapping("/api/me/meu-trabalho")
@RequiredArgsConstructor
public class MeuTrabalhoController {

    private final MeuTrabalhoService service;

    @GetMapping
    public ResponseEntity<MeuTrabalhoService.Resultado> list(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate,
            HttpServletRequest request) {
        return noStore(service.listar(userId(request), de, ate));
    }

    @PutMapping("/{chave}")
    public ResponseEntity<MeuTrabalhoService.Nota> save(@PathVariable String chave, @RequestBody MeuTrabalhoService.NotaRequest body,
                                                        HttpServletRequest request) {
        return noStore(service.salvarNota(userId(request), chave, body));
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
