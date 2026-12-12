package com.agilespace.backend.controller;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.UserPermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Permissões por conta (Usuários & Acesso). Fica sob /api/admin: só administrador (filtro JWT). */
@RestController
@RequestMapping("/api/admin/permissions")
@RequiredArgsConstructor
public class AdminPermissionController {

    private final UserPermissionService service;
    private final UserRepository userRepository;

    public record PermissionsView(List<UserPermissionService.PermissionDef> catalog, Map<String, List<String>> byUser) {}

    public record SetRequest(boolean granted) {}

    @GetMapping
    public ResponseEntity<PermissionsView> list() {
        return ResponseEntity.ok(new PermissionsView(UserPermissionService.CATALOG, service.all()));
    }

    @PutMapping("/{userId}/{permission}")
    public ResponseEntity<List<String>> set(@PathVariable String userId, @PathVariable String permission,
                                            @RequestBody SetRequest body, HttpServletRequest request) {
        String actorId = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        User actor = actorId == null ? null : userRepository.findById(actorId).orElse(null);
        return ResponseEntity.ok(service.set(userId, permission, body != null && body.granted(), actor));
    }
}
