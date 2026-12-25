package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.NossoAnoService;
import com.agilespace.backend.service.SquadAccessService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * "Nosso (ano)" e o Mural da Virada. O mural e a história compartilhada são de quem tem conta no portal; o rascunho, só
 * da squad; montar, compartilhar e mandar no Google Chat, só de quem gerencia a squad.
 */
@RestController
@RequestMapping("/api/nosso-ano/{ano}")
@RequiredArgsConstructor
public class NossoAnoController {

    private final NossoAnoService service;
    private final SquadAccessService access;

    public record Texto(String texto) {}

    @GetMapping("/mural")
    public NossoAnoService.Mural mural(@PathVariable int ano, HttpServletRequest req) {
        return service.mural(ano, userId(req));
    }

    @GetMapping("/squads/{squadId}")
    public NossoAnoService.Historia historia(@PathVariable int ano, @PathVariable String squadId, HttpServletRequest req) {
        return ver(ano, squadId, req);
    }

    @PutMapping("/squads/{squadId}")
    public NossoAnoService.Historia montar(@PathVariable int ano, @PathVariable String squadId,
            @RequestBody(required = false) NossoAnoService.Montagem body, HttpServletRequest req) {
        exigirGestao(squadId, req);
        service.montar(squadId, ano, body);
        return ver(ano, squadId, req);
    }

    /** Põe no mural e, na primeira vez, avisa a squad. */
    @PostMapping("/squads/{squadId}/compartilhar")
    public NossoAnoService.Historia compartilhar(@PathVariable int ano, @PathVariable String squadId, HttpServletRequest req) {
        exigirGestao(squadId, req);
        if (service.compartilhar(squadId, ano, userId(req))) service.mandarNoChat(squadId, ano);
        return ver(ano, squadId, req);
    }

    @DeleteMapping("/squads/{squadId}/compartilhar")
    public NossoAnoService.Historia tirar(@PathVariable int ano, @PathVariable String squadId, HttpServletRequest req) {
        exigirGestao(squadId, req);
        service.tirarDoMural(squadId, ano);
        return ver(ano, squadId, req);
    }

    @PostMapping("/squads/{squadId}/google-chat")
    public Map<String, NossoAnoService.NoChat> googleChat(@PathVariable int ano, @PathVariable String squadId, HttpServletRequest req) {
        exigirGestao(squadId, req);
        return Map.of("resultado", service.mandarNoChat(squadId, ano));
    }

    @PutMapping("/squads/{squadId}/minhas-frases/{tipo}")
    public NossoAnoService.Historia minhaFrase(@PathVariable int ano, @PathVariable String squadId, @PathVariable String tipo,
            @RequestBody(required = false) Texto body, HttpServletRequest req) {
        access.requireSquadReadAccess(squadId, req);
        service.minhaFrase(squadId, ano, userId(req), tipo, body == null ? null : body.texto());
        return ver(ano, squadId, req);
    }

    @PutMapping("/squads/{squadId}/reacoes/{tipo}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reagir(@PathVariable int ano, @PathVariable String squadId, @PathVariable String tipo, HttpServletRequest req) {
        service.reagir(squadId, ano, userId(req), tipo, true);
    }

    @DeleteMapping("/squads/{squadId}/reacoes/{tipo}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void tirarReacao(@PathVariable int ano, @PathVariable String squadId, @PathVariable String tipo, HttpServletRequest req) {
        service.reagir(squadId, ano, userId(req), tipo, false);
    }

    @PostMapping("/squads/{squadId}/recados")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recado(@PathVariable int ano, @PathVariable String squadId, @RequestBody(required = false) Texto body, HttpServletRequest req) {
        service.deixarRecado(squadId, ano, userId(req), body == null ? null : body.texto());
    }

    @DeleteMapping("/squads/{squadId}/recados/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void apagarRecado(@PathVariable int ano, @PathVariable String squadId, @PathVariable String id, HttpServletRequest req) {
        service.apagarRecado(squadId, ano, id, userId(req), access.canManageSquad(squadId, req));
    }

    private NossoAnoService.Historia ver(int ano, String squadId, HttpServletRequest req) {
        boolean monta = access.canManageSquad(squadId, req);
        return service.historia(squadId, ano, userId(req), monta || access.matchesSquad(squadId, req), monta);
    }

    private void exigirGestao(String squadId, HttpServletRequest req) {
        if (!access.canManageSquad(squadId, req)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança da squad monta e compartilha a história.");
        }
    }

    private static String userId(HttpServletRequest req) {
        String id = (String) req.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Entre para continuar.");
        return id;
    }
}
