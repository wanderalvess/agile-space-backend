package com.agilespace.backend.controller;

import com.agilespace.backend.massa.MassaReceitaService;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Receitas de massa de dados da squad (DevTools › Massa de Dados › Tabelas). Integrantes da squad. */
@RestController
@RequestMapping("/api/squads/{squadId}/massa/receitas")
@RequiredArgsConstructor
public class MassaReceitaController {

    private final MassaReceitaService service;

    @GetMapping
    public List<MassaReceitaService.Resumo> listar(@PathVariable String squadId, HttpServletRequest request) {
        return service.listar(squadId, userId(request), role(request));
    }

    @GetMapping("/{id}")
    public MassaReceitaService.Receita obter(@PathVariable String squadId, @PathVariable String id, HttpServletRequest request) {
        return service.obter(squadId, id, userId(request), role(request));
    }

    @PostMapping
    public MassaReceitaService.Receita criar(@PathVariable String squadId, @RequestBody MassaReceitaService.ReceitaRequest body,
                                             HttpServletRequest request) {
        return service.criar(squadId, userId(request), role(request), body);
    }

    @PutMapping("/{id}")
    public MassaReceitaService.Receita atualizar(@PathVariable String squadId, @PathVariable String id,
                                                 @RequestBody MassaReceitaService.ReceitaRequest body, HttpServletRequest request) {
        return service.atualizar(squadId, id, userId(request), role(request), body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> apagar(@PathVariable String squadId, @PathVariable String id, HttpServletRequest request) {
        service.apagar(squadId, id, userId(request), role(request));
        return ResponseEntity.noContent().build();
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
