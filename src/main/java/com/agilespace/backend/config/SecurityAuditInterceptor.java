package com.agilespace.backend.config;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.security.TrustedProxies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Auditoria de /api/admin/**: grava o que ALTERA algo (POST, PUT, PATCH, DELETE) e a leitura de dados sensíveis de
 * vínculo (relatórios e comparações de acesso). Não grava o resto das leituras: a tela de Administração consulta
 * redefinições e pedidos de vínculo a cada poucos segundos, e isso enchia o registro de linhas iguais que escondiam as
 * ações que importam (apagar conta, trocar papel). Ensaios que não gravam nada (lead-demotion sem apply, que a tela
 * dispara sozinha) também ficam de fora.
 */
@Component
public class SecurityAuditInterceptor implements HandlerInterceptor {

    private static final Set<String> LEITURA = Set.of("GET", "HEAD", "OPTIONS");
    /** Leituras que entram no registro mesmo sendo GET. */
    private static final List<String> LEITURAS_SENSIVEIS = List.of("/api/admin/membership/");

    private final AuditLogRepository auditLogRepository;
    private TrustedProxies proxies = new TrustedProxies("");

    @Autowired
    public SecurityAuditInterceptor(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    /** Mesmos proxies confiáveis do limite de requisições (TRUSTED_PROXIES): só assim o IP real vale. */
    @Autowired(required = false)
    void setTrustedProxies(@Value("${app.security.trusted-proxies:}") String config) {
        this.proxies = new TrustedProxies(config);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/admin") && deveAuditar(request.getMethod(), uri, request.getParameter("apply"))) {
            AuditLog auditLog = AuditLog.builder()
                    .id(UUID.randomUUID().toString())
                    .action(request.getMethod() + " " + uri)
                    .performedBy(resolvePerformedBy(request))
                    .details("Access to admin endpoint from " + proxies.clientIp(request.getRemoteAddr(), request.getHeader("X-Forwarded-For")))
                    .createdAt(LocalDateTime.now())
                    .build();
            auditLogRepository.save(auditLog);
        }
        return true;
    }

    static boolean deveAuditar(String method, String uri, String apply) {
        if (LEITURA.contains(method.toUpperCase())) {
            return LEITURAS_SENSIVEIS.stream().anyMatch(uri::startsWith);
        }
        // Ensaio (dry-run) do rebaixamento de LEAD: a tela chama ao abrir e não grava nada.
        if (uri.equals("/api/admin/membership/lead-demotion") && !"true".equalsIgnoreCase(apply)) {
            return false;
        }
        return true;
    }

    /**
     * /api/admin/** já exige JWT válido com role=ADMIN antes de chegar aqui (ver
     * JwtAuthenticationFilter, que roda antes deste interceptor e rejeita com
     * 401/403 sem nunca chamar preHandle). Não há Spring Security nesta aplicação,
     * então request.getUserPrincipal() é sempre null; a identidade real vem dos
     * atributos que o filtro JWT expõe no request. O fallback "anonymous" é uma
     * rede de segurança que não deveria disparar em uso normal.
     */
    private static String resolvePerformedBy(HttpServletRequest request) {
        String email = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_EMAIL);
        if (email != null && !email.isBlank()) {
            return email;
        }
        String userId = (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (userId != null && !userId.isBlank()) {
            return userId;
        }
        return "anonymous";
    }
}
