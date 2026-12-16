package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadMetricasPessoaisService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** "O que está comigo?" (só os itens de quem pergunta) e "Estamos estimando bem?" (agregado, sem nomes). Qualquer membro da squad. */
@RestController
@RequestMapping("/api/squads/{squadId}/metricas")
@RequiredArgsConstructor
public class SquadMetricasPessoaisController {

    private final SquadMetricasPessoaisService service;

    @GetMapping("/meu-trabalho")
    public SquadMetricasPessoaisService.MeuTrabalho meuTrabalho(@PathVariable String squadId, HttpServletRequest request) {
        return service.meuTrabalho(squadId, userId(request), role(request));
    }

    @GetMapping("/estimativas")
    public SquadMetricasPessoaisService.Precisao estimativas(@PathVariable String squadId, HttpServletRequest request) {
        return service.precisao(squadId, userId(request), role(request));
    }

    private static String userId(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static String role(HttpServletRequest r) {
        return (String) r.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE);
    }
}
