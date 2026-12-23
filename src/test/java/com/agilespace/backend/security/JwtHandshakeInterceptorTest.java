package com.agilespace.backend.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JwtHandshakeInterceptorTest {

    private final JwtTokenUtil jwt = new JwtTokenUtil("segredo-de-teste-com-mais-de-32-bytes!!", 3600);
    private final UserRepository users = mock(UserRepository.class);
    private final Map<String, Object> attrs = new HashMap<>();

    private boolean open(User user) {
        when(users.findById(any())).thenReturn(Optional.ofNullable(user));
        attrs.clear();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws/user");
        req.setQueryString("token=" + jwt.generateToken("u1", "a@b.com", "A", "ADMIN", null, null, null));
        return new JwtHandshakeInterceptor(jwt, new UserSessionGuard(users)).beforeHandshake(new ServletServerHttpRequest(req),
                new ServletServerHttpResponse(new MockHttpServletResponse()), null, attrs);
    }

    @Test
    @DisplayName("canal ao vivo segue a conta: apagada, inativa ou com sessão encerrada não abre, e o papel é o atual")
    void followsAccountState() {
        assertFalse(open(null));
        assertFalse(open(User.builder().id("u1").active(false).build()));
        assertFalse(open(User.builder().id("u1").active(true).tokensValidAfter(4_000_000_000L).build()));
        assertTrue(open(User.builder().id("u1").active(true).role("MEMBER").build()));
        assertEquals("MEMBER", attrs.get("role"));
        assertEquals("u1", attrs.get("userId"));
    }
}
