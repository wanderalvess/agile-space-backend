package com.agilespace.backend.security;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

/**
 * Exige um JWT válido para abrir qualquer conexão WebSocket (/ws/**).
 * Navegadores não permitem headers customizados no handshake de WebSocket, então o token
 * é passado via query param (?token=...) e validado aqui antes de aceitar a conexão.
 */
@Component
@RequiredArgsConstructor
public class JwtHandshakeInterceptor implements HandshakeInterceptor {

    private final JwtTokenUtil jwtTokenUtil;

    /** Estado vivo da conta, como no filtro HTTP. Opcional: montagem manual (testes) confere só o token. */
    private UserSessionGuard sessionGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionGuard(UserSessionGuard sessionGuard) {
        this.sessionGuard = sessionGuard;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                    WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = UriComponentsBuilder.fromUri(request.getURI())
                .build()
                .getQueryParams()
                .getFirst("token");

        JsonNode claims = jwtTokenUtil.validateAndExtractClaims(token);
        if (claims == null || !claims.hasNonNull("sub")) {
            response.setStatusCode(org.springframework.http.HttpStatus.UNAUTHORIZED);
            return false;
        }

        String role = claims.hasNonNull("role") ? claims.get("role").asText() : "MEMBER";
        if (sessionGuard != null) {
            try {
                UserSessionGuard.State state = sessionGuard.lookup(claims.get("sub").asText()).orElse(null);
                if (UserSessionGuard.refusal(state, claims) != null) {
                    response.setStatusCode(org.springframework.http.HttpStatus.UNAUTHORIZED);
                    return false;
                }
                if (state.role() != null && !state.role().isBlank()) {
                    role = state.role();
                }
            } catch (RuntimeException e) {
                // Banco fora: segue só com o papel comum, como o filtro HTTP.
                role = "MEMBER";
            }
        }

        attributes.put("userId", claims.get("sub").asText());
        attributes.put("role", role);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                WebSocketHandler wsHandler, Exception exception) {
    }
}
