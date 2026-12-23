package com.agilespace.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Recusa (400) endereços escritos de um jeito que os filtros e o Spring leem diferente.
 *
 * <p>Login, administração e limites decidem pelo texto cru de {@code getRequestURI()}, mas o Spring decodifica o caminho
 * antes de escolher o controller: "/%61pi/x" não começa com "/api/" para o filtro e vira "/api/x" para a rota. Sem esta
 * barreira, a rota era alcançada sem login. Navegadores e {@code encodeURIComponent} nunca codificam letras, números
 * nem "-._~", então nenhum cliente legítimo cai aqui. Roda antes de todos os outros filtros de segurança.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestPathGuardFilter extends OncePerRequestFilter {

    /** Controle (%00-%1F, %7F), "-" "." "/" (%2D-%2F), dígitos, letras, "\" (%5C), "_" e "~" codificados. */
    private static final Pattern ENCODED_TRICK = Pattern.compile(
            "%(?:[01][0-9a-f]|7f|2[def]|3[0-9]|4[1-9a-f]|5[0-9acf]|6[1-9a-f]|7[0-9ae])", Pattern.CASE_INSENSITIVE);

    static boolean isAmbiguous(String uri) {
        if (uri == null) return false;
        return uri.indexOf(';') >= 0 || uri.indexOf('\\') >= 0 || uri.contains("//")
                || uri.contains("/./") || uri.contains("/../") || uri.endsWith("/.") || uri.endsWith("/..")
                || ENCODED_TRICK.matcher(uri).find();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isAmbiguous(request.getRequestURI())) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"error\": \"Caminho de requisição inválido\", \"message\": \"Caminho de requisição inválido\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
