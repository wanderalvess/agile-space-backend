package com.agilespace.backend.controller;

import com.agilespace.backend.massa.MassaGerador;
import com.agilespace.backend.massa.MassaService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * DevTools › Massa de Dados › Tabelas: lê o DDL colado e gera os scripts de INSERT e de limpeza. Só gera texto; nunca
 * conecta em banco. Qualquer pessoa logada usa (não há dado da squad aqui).
 */
@RestController
@RequestMapping("/api/devtools/massa")
@RequiredArgsConstructor
public class MassaController {

    private final MassaService service;

    public record AnaliseRequest(String ddl, MassaGerador.Opcoes opcoes) {}

    @PostMapping("/analisar")
    public MassaGerador.Analise analisar(@RequestBody AnaliseRequest body) {
        try {
            return service.analisar(body == null ? null : body.ddl(), body == null ? null : body.opcoes());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/gerar")
    public MassaGerador.Resultado gerar(@RequestBody MassaService.Pedido body) {
        try {
            return service.gerar(body);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
