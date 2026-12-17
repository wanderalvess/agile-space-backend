package com.agilespace.backend.controller;

import com.agilespace.backend.domain.ApiKeyScope;
import com.agilespace.backend.massa.MassaGerador;
import com.agilespace.backend.massa.MassaReceitaService;
import com.agilespace.backend.massa.MassaService;
import com.agilespace.backend.security.ApiKeyAccess;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Massa de dados pela API (header X-Api-Key, escopo SQUAD_READ): gera os scripts a partir de um DDL ou de uma receita
 * salva pela squad. Só gera texto; nunca conecta em banco.
 */
@RestController
@RequestMapping("/api/v1/massa")
@RequiredArgsConstructor
public class MassaApiV1Controller {

    private final MassaService massaService;
    private final MassaReceitaService receitaService;

    public record GerarReceitaRequest(Integer quantidade, Long semente) {}

    @PostMapping("/gerar")
    public MassaGerador.Resultado gerar(@RequestBody MassaService.Pedido body, HttpServletRequest request) {
        ApiKeyAccess.requireScope(request, ApiKeyScope.SQUAD_READ);
        try {
            return massaService.gerar(body);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/analisar")
    public MassaGerador.Analise analisar(@RequestBody MassaController.AnaliseRequest body, HttpServletRequest request) {
        ApiKeyAccess.requireScope(request, ApiKeyScope.SQUAD_READ);
        try {
            return massaService.analisar(body == null ? null : body.ddl(), body == null ? null : body.opcoes());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/squads/{squadId}/receitas")
    public List<MassaReceitaService.Resumo> receitas(@PathVariable String squadId, HttpServletRequest request) {
        ApiKeyAccess.requireScope(request, ApiKeyScope.SQUAD_READ);
        ApiKeyAccess.requireSquad(request, squadId);
        return receitaService.listarDaSquad(squadId);
    }

    @PostMapping("/squads/{squadId}/receitas/{id}/gerar")
    public MassaGerador.Resultado gerarReceita(@PathVariable String squadId, @PathVariable String id,
                                               @RequestBody(required = false) GerarReceitaRequest body, HttpServletRequest request) {
        ApiKeyAccess.requireScope(request, ApiKeyScope.SQUAD_READ);
        ApiKeyAccess.requireSquad(request, squadId);
        try {
            return receitaService.gerar(squadId, id, body == null ? null : body.quantidade(), body == null ? null : body.semente());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
