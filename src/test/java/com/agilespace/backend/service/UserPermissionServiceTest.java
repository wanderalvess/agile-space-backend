package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.UserPermission;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.repository.UserPermissionRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserPermissionServiceTest {

    private UserPermissionRepository repo;
    private UserRepository users;
    private AuditLogRepository audit;
    private UserPermissionService service;
    private final User admin = User.builder().id("adm").email("adm@x.com").role("ADMIN").build();
    private final User ana = User.builder().id("ana").email("ana@x.com").build();

    @BeforeEach
    void setUp() {
        repo = mock(UserPermissionRepository.class);
        users = mock(UserRepository.class);
        audit = mock(AuditLogRepository.class);
        when(users.findById("ana")).thenReturn(Optional.of(ana));
        service = new UserPermissionService(repo, users, audit);
    }

    @Test
    @DisplayName("Dar a permissão grava e audita; dar de novo não duplica")
    void grant() {
        when(repo.existsByUserIdAndPermission("ana", UserPermissionService.CRIAR_EQUIPES)).thenReturn(false, true);
        service.set("ana", UserPermissionService.CRIAR_EQUIPES, true, admin);
        service.set("ana", UserPermissionService.CRIAR_EQUIPES, true, admin);
        verify(repo, times(1)).save(any(UserPermission.class));
        verify(audit, times(1)).save(any());
    }

    @Test
    @DisplayName("Tirar a permissão apaga e audita")
    void revoke() {
        when(repo.existsByUserIdAndPermission("ana", UserPermissionService.CRIAR_EQUIPES)).thenReturn(true);
        service.set("ana", UserPermissionService.CRIAR_EQUIPES, false, admin);
        verify(repo).deleteById(new UserPermission.Key("ana", UserPermissionService.CRIAR_EQUIPES));
        verify(audit).save(any());
    }

    @Test
    @DisplayName("Permissão fora do catálogo é recusada; conta inexistente dá 404")
    void rejectsUnknown() {
        assertThrows(ResponseStatusException.class, () -> service.set("ana", "VIRAR_ADMIN", true, admin));
        assertThrows(ResponseStatusException.class, () -> service.set("ninguem", UserPermissionService.CRIAR_EQUIPES, true, admin));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("has e of leem do banco")
    void reads() {
        when(repo.existsByUserIdAndPermission("ana", UserPermissionService.CRIAR_EQUIPES)).thenReturn(true);
        when(repo.findByUserId("ana")).thenReturn(List.of(UserPermission.builder().userId("ana").permission("CRIAR_EQUIPES").build()));
        assertTrue(service.has(ana, UserPermissionService.CRIAR_EQUIPES));
        assertFalse(service.has(null, UserPermissionService.CRIAR_EQUIPES));
        assertEquals(List.of("CRIAR_EQUIPES"), service.of("ana"));
    }
}
