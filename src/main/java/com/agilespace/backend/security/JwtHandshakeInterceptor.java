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
    private final UserSessionGuard sessionGuard;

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

        // Mesma regra das rotas REST: conta apagada, inativa ou com sessão encerrada não abre canal ao vivo.
        String userId = claims.get("sub").asText();
        long iat = claims.hasNonNull("iat") ? claims.get("iat").asLong() : 0L;
        if (!sessionGuard.accepts(userId, iat)) {
            response.setStatusCode(org.springframework.http.HttpStatus.UNAUTHORIZED);
            return false;
        }
        String role = sessionGuard.lookup(userId).map(UserSessionGuard.State::role).filter(r -> r != null && !r.isBlank()).orElse("MEMBER");

        attributes.put("userId", userId);
        attributes.put("role", role);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                WebSocketHandler wsHandler, Exception exception) {
    }
}
