package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.RetrospectivaDoAnoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Os números do ano da pessoa logada. O dono é sempre quem chama: não há id de usuário na rota. */
@RestController
@RequestMapping("/api/me/retrospectiva-do-ano")
@RequiredArgsConstructor
public class RetrospectivaDoAnoController {

    private final RetrospectivaDoAnoService service;

    @GetMapping("/{ano}")
    public ResponseEntity<RetrospectivaDoAnoService.Numeros> numeros(@PathVariable int ano, HttpServletRequest request) {
        Object userId = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida.");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.numeros(userId.toString(), ano));
    }
}
