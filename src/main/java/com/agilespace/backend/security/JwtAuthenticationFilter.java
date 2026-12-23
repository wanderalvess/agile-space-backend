package com.agilespace.backend.security;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Exige um JWT válido em todas as rotas /api/** (exceto login/register/docs).
 * Endpoints sob /api/admin/** exigem adicionalmente role=ADMIN.
 * Requisições autenticadas expõem userId/userEmail/userRole como atributos do request.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String ATTR_USER_ID = "authUserId";
    public static final String ATTR_USER_EMAIL = "authUserEmail";
    public static final String ATTR_USER_ROLE = "authUserRole";
    /** Instante (epoch, s) do login original da sessão; usado pelo /api/auth/refresh. */
    public static final String ATTR_AUTH_AT = "authSessionStart";

    private static final List<String> PUBLIC_PATHS = List.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/forgot-password",
            // Conclui a redefinição de senha com o token do link (quem usa não tem sessão).
            "/api/auth/reset-password",
            "/api/public",
            // O Sandbox do Jolt roda sem conta (decisão de 2026-11-27): só a execução é pública, protegida por
            // JoltRequestSizeFilter (corpo) e pelo balde próprio de RateLimitFilter. Geração (IA), layouts e engine-info exigem login.
            "/api/jolt/transform",
            // API pública com API key própria (ApiKeyAuthenticationFilter), não JWT de sessão.
            "/api/v1",
            // Changelog é público por design (visível sem login) — ver ChangelogController.
            "/api/changelog"
    );

    private final JwtTokenUtil jwtTokenUtil;
    private final UserSessionGuard sessionGuard;

    @Autowired
    public JwtAuthenticationFilter(JwtTokenUtil jwtTokenUtil, UserSessionGuard sessionGuard) {
        this.jwtTokenUtil = jwtTokenUtil;
        this.sessionGuard = sessionGuard;
    }

    /** Sem checagem do estado da conta no banco: só assinatura e expiração do token. */
    public JwtAuthenticationFilter(JwtTokenUtil jwtTokenUtil) {
        this(jwtTokenUtil, null);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        // Caminhos com segmentos de navegação (/..) nunca são ignorados: o Tomcat normaliza antes de
        // rotear, mas getRequestURI() devolve o texto cru, e um prefixo "público" ou fora de /api/
        // poderia esconder uma rota protegida. doFilterInternal os recusa.
        if (hasPathTricks(request.getRequestURI())) {
            return false;
        }
        String uri = request.getRequestURI();
        if (!uri.startsWith("/api/")) {
            return true;
        }
        return isPublicPath(uri);
    }

    /** Prefixo público só vale como segmento inteiro: "/api/public" e "/api/public/...", nunca "/api/publicX". */
    static boolean isPublicPath(String uri) {
        for (String publicPath : PUBLIC_PATHS) {
            if (uri.equals(publicPath) || uri.startsWith(publicPath + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Letra ou número escritos como %XX (ex.: "/api/%61dmin"). O Spring decodifica antes de rotear, então a rota era
     * encontrada, mas as comparações deste filtro (feitas no texto cru) não a reconheciam: dava para chegar em
     * /api/admin/** sem ser administrador e até sem login. Navegador nenhum codifica letra ou número.
     */
    private static final java.util.regex.Pattern ENCODED_ALNUM =
            java.util.regex.Pattern.compile("%(?:3[0-9]|[46][1-9a-f]|[57][0-9a])", java.util.regex.Pattern.CASE_INSENSITIVE);

    static boolean hasPathTricks(String uri) {
        if (uri == null) {
            return false;
        }
        // ";x=1" (parâmetro de caminho) é descartado pelo Spring ao rotear: "/api;x/admin" chega em /api/admin. O portal
        // não usa; um ";" dentro de um valor vem codificado (%3B) e continua aceito.
        if (uri.indexOf(';') >= 0 || uri.startsWith("//") || ENCODED_ALNUM.matcher(uri).find()) {
            return true;
        }
        String lower = uri.toLowerCase();
        return lower.contains("/../") || lower.contains("/./") || lower.endsWith("/..") || lower.endsWith("/.")
                || lower.contains("%2e") || lower.contains("%5c") || lower.indexOf('\\') >= 0;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (hasPathTricks(request.getRequestURI())) {
            reject(response, HttpServletResponse.SC_BAD_REQUEST, "Caminho de requisição inválido");
            return;
        }
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Token de autenticação ausente");
            return;
        }

        JsonNode claims = jwtTokenUtil.validateAndExtractClaims(authHeader);
        if (claims == null || !claims.hasNonNull("sub")) {
            reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Token de autenticação inválido ou expirado");
            return;
        }

        String role = claims.hasNonNull("role") ? claims.get("role").asText() : "MEMBER";

        // O papel do token vale só até a conta mudar: conta desativada perde a sessão e
        // promoção/rebaixamento feitos no painel valem sem esperar o token expirar.
        if (sessionGuard != null) {
            try {
                UserSessionGuard.State state = sessionGuard.lookup(claims.get("sub").asText()).orElse(null);
                if (state != null) {
                    if (!state.active()) {
                        reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Sessão inválida: conta inativa");
                        return;
                    }
                    // Logout e redefinição de senha invalidam os tokens emitidos antes deles.
                    long iat = claims.hasNonNull("iat") ? claims.get("iat").asLong() : 0L;
                    if (state.tokensValidAfter() > 0 && iat < state.tokensValidAfter()) {
                        reject(response, HttpServletResponse.SC_UNAUTHORIZED, "Sessão encerrada: entre novamente");
                        return;
                    }
                    if (state.role() != null && !state.role().isBlank()) {
                        role = state.role();
                    }
                }
            } catch (RuntimeException e) {
                logger.warn("Não foi possível conferir o estado da conta; mantendo o papel do token", e);
            }
        }

        if (request.getRequestURI().startsWith("/api/admin") && !"ADMIN".equalsIgnoreCase(role)) {
            reject(response, HttpServletResponse.SC_FORBIDDEN, "Acesso restrito a administradores");
            return;
        }

        request.setAttribute(ATTR_USER_ID, claims.get("sub").asText());
        request.setAttribute(ATTR_USER_EMAIL, claims.hasNonNull("email") ? claims.get("email").asText() : null);
        request.setAttribute(ATTR_USER_ROLE, role);
        request.setAttribute(ATTR_AUTH_AT, jwtTokenUtil.authAtOf(claims));

        filterChain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\": \"" + message + "\"}");
    }
}
