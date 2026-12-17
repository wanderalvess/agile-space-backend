package com.agilespace.backend.config;

import com.agilespace.backend.domain.AuditLog;
import com.agilespace.backend.repository.AuditLogRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SecurityAuditInterceptorTest {

    @Mock
    private AuditLogRepository auditLogRepository;

    @InjectMocks
    private SecurityAuditInterceptor interceptor;

    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private MockHttpServletRequest adminRequest() {
        return new MockHttpServletRequest("DELETE", "/api/admin/users/u1");
    }

    @Test
    void usesEmailAttributeWhenPresent() throws Exception {
        MockHttpServletRequest request = adminRequest();
        request.setAttribute(JwtAuthenticationFilter.ATTR_USER_EMAIL, "admin@agilespace.com");
        request.setAttribute(JwtAuthenticationFilter.ATTR_USER_ID, "user-123");

        interceptor.preHandle(request, response, new Object());

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        assertEquals("admin@agilespace.com", captor.getValue().getPerformedBy());
    }

    @Test
    void fallsBackToUserIdWhenEmailAttributeIsAbsent() throws Exception {
        MockHttpServletRequest request = adminRequest();
        request.setAttribute(JwtAuthenticationFilter.ATTR_USER_ID, "user-123");

        interceptor.preHandle(request, response, new Object());

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        assertEquals("user-123", captor.getValue().getPerformedBy());
    }

    @Test
    void fallsBackToAnonymousWhenNoAuthAttributesArePresent() throws Exception {
        MockHttpServletRequest request = adminRequest();

        interceptor.preHandle(request, response, new Object());

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        assertEquals("anonymous", captor.getValue().getPerformedBy());
    }

    @Test
    void leiturasComunsDaTelaNaoEntramNoRegistro() throws Exception {
        for (String uri : new String[]{"/api/admin/password-resets", "/api/admin/link-requests", "/api/admin/stats", "/api/admin/sessions", "/api/admin/audit-logs"}) {
            interceptor.preHandle(new MockHttpServletRequest("GET", uri), response, new Object());
        }
        verify(auditLogRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void acoesQueAlteramEleituraSensivelDeVinculoEntram() {
        assertTrue(SecurityAuditInterceptor.deveAuditar("POST", "/api/admin/announcements", null));
        assertTrue(SecurityAuditInterceptor.deveAuditar("PUT", "/api/admin/configs/companyName", null));
        assertTrue(SecurityAuditInterceptor.deveAuditar("DELETE", "/api/admin/sessions/1", null));
        assertTrue(SecurityAuditInterceptor.deveAuditar("GET", "/api/admin/membership/authz-diff", null));
        assertTrue(SecurityAuditInterceptor.deveAuditar("GET", "/api/admin/membership/report.csv", null));
    }

    @Test
    void ensaioDoRebaixamentoNaoEntraMasAplicarSim() {
        assertFalse(SecurityAuditInterceptor.deveAuditar("POST", "/api/admin/membership/lead-demotion", null));
        assertFalse(SecurityAuditInterceptor.deveAuditar("POST", "/api/admin/membership/lead-demotion", "false"));
        assertTrue(SecurityAuditInterceptor.deveAuditar("POST", "/api/admin/membership/lead-demotion", "true"));
        assertTrue(SecurityAuditInterceptor.deveAuditar("POST", "/api/admin/membership/lead-restore", null));
    }

    @Test
    void ipRealSoValeAtrasDeProxyConfiavel() throws Exception {
        MockHttpServletRequest sem = adminRequest();
        sem.setRemoteAddr("172.18.0.3");
        sem.addHeader("X-Forwarded-For", "10.20.30.40");
        interceptor.preHandle(sem, response, new Object());

        interceptor.setTrustedProxies("172.16.0.0/12");
        MockHttpServletRequest com = adminRequest();
        com.setRemoteAddr("172.18.0.3");
        com.addHeader("X-Forwarded-For", "10.20.30.40");
        interceptor.preHandle(com, response, new Object());

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertTrue(captor.getAllValues().get(0).getDetails().endsWith("172.18.0.3"), "sem proxy declarado o cabeçalho é ignorado");
        assertTrue(captor.getAllValues().get(1).getDetails().endsWith("10.20.30.40"));
    }
}
