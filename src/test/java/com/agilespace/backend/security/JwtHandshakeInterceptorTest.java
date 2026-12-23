package com.agilespace.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("JwtHandshakeInterceptor - WebSocket segue o estado vivo da conta, como o HTTP")
class JwtHandshakeInterceptorTest {

    private final JwtTokenUtil tokenUtil = mock(JwtTokenUtil.class);
    private final UserSessionGuard guard = mock(UserSessionGuard.class);
    private final JwtHandshakeInterceptor interceptor = new JwtHandshakeInterceptor(tokenUtil);
    private final Map<String, Object> attributes = new HashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        interceptor.setSessionGuard(guard);
        when(tokenUtil.validateAndExtractClaims(any())).thenReturn(
                new ObjectMapper().readTree("{\"sub\":\"u1\",\"role\":\"ADMIN\",\"iat\":1000}"));
    }

    private boolean open() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws/user");
        req.setQueryString("token=t");
        return interceptor.beforeHandshake(new ServletServerHttpRequest(req),
                new ServletServerHttpResponse(new MockHttpServletResponse()), null, attributes);
    }

    @Test
    @DisplayName("Conta apagada, inativa ou que saiu depois do token não abre a conexão")
    void refusesDeadSessions() {
        when(guard.lookup("u1")).thenReturn(Optional.empty());
        assertFalse(open());
        when(guard.lookup("u1")).thenReturn(Optional.of(new UserSessionGuard.State(false, "MEMBER")));
        assertFalse(open());
        when(guard.lookup("u1")).thenReturn(Optional.of(new UserSessionGuard.State(true, "MEMBER", 2000L)));
        assertFalse(open());
        assertTrue(attributes.isEmpty());
    }

    @Test
    @DisplayName("O papel é o do banco, não o do token; banco fora não dá papel de administrador")
    void roleComesFromTheDatabase() {
        when(guard.lookup("u1")).thenReturn(Optional.of(new UserSessionGuard.State(true, "MEMBER")));
        assertTrue(open());
        assertEquals("MEMBER", attributes.get("role"));

        when(guard.lookup("u1")).thenThrow(new RuntimeException("db fora"));
        assertTrue(open());
        assertEquals("MEMBER", attributes.get("role"));
    }
}
