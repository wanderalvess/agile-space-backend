package com.agilespace.backend.controller;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.MeusAvisosService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("MeusAvisosController e AdminAvisosController - leitura dos avisos por squad")
class MeusAvisosControllerTest {

    @Test
    @DisplayName("Minhas squads: as squads vêm de quem chama, sem cache")
    void minhasSquads() {
        AcompanhamentoAccess access = mock(AcompanhamentoAccess.class);
        MeusAvisosService service = mock(MeusAvisosService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        User ana = new User();
        ana.setId("ana");
        when(access.currentUser(request)).thenReturn(ana);
        var body = new MeusAvisosService.MinhasSquads(List.of(), false, false);
        when(service.minhasSquads(ana)).thenReturn(body);

        var resp = new MeusAvisosController(access, service).squads(request);

        assertSame(body, resp.getBody());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
    }

    @Test
    @DisplayName("Sessão inválida: 401 vindo de AcompanhamentoAccess")
    void semSessao() {
        AcompanhamentoAccess access = mock(AcompanhamentoAccess.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(access.currentUser(request)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
        var e = assertThrows(ResponseStatusException.class, () -> new MeusAvisosController(access, mock(MeusAvisosService.class)).squads(request));
        assertEquals(401, e.getStatusCode().value());
    }

    @Test
    @DisplayName("Administração: só ADMIN (403 para os outros papéis e sem papel), sem cache")
    void adminOnly() {
        MeusAvisosService service = mock(MeusAvisosService.class);
        var body = new MeusAvisosService.AdminSquads(List.of(), true, false);
        when(service.todasAsSquads()).thenReturn(body);
        AdminAvisosController controller = new AdminAvisosController(service);

        for (String role : new String[]{"USER", "LEAD", null}) {
            HttpServletRequest r = mock(HttpServletRequest.class);
            when(r.getAttribute(com.agilespace.backend.security.JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn(role);
            var e = assertThrows(ResponseStatusException.class, () -> controller.squads(r));
            assertEquals(403, e.getStatusCode().value());
        }
        verify(service, never()).todasAsSquads();

        HttpServletRequest admin = mock(HttpServletRequest.class);
        when(admin.getAttribute(com.agilespace.backend.security.JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn("ADMIN");
        var resp = controller.squads(admin);
        assertSame(body, resp.getBody());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
    }
}
