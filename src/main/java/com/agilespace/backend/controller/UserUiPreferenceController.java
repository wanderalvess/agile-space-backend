package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.UserUiPreferenceService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Preferências de tela da pessoa logada. O dono é sempre quem chama: não há id de usuário na rota. */
@RestController
@RequestMapping("/api/me/preferences")
@RequiredArgsConstructor
public class UserUiPreferenceController {

    private final UserUiPreferenceService service;

    private String userId(HttpServletRequest request) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (attr == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida.");
        return attr.toString();
    }

    @GetMapping("/{key}")
    public Map<String, Object> get(@PathVariable String key, HttpServletRequest request) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", key);
        out.put("value", service.get(userId(request), key));
        return out;
    }

    @PutMapping("/{key}")
    public Map<String, Object> put(@PathVariable String key, @RequestBody JsonNode body, HttpServletRequest request) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", key);
        out.put("value", service.put(userId(request), key, body == null ? null : body.get("value")));
        return out;
    }
}
