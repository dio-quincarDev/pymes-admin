package core_pymes.unit;

import core_pymes.common.config.BusinessAuditInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class BusinessAuditInterceptorTest {

    @Mock JdbcTemplate jdbc;
    private BusinessAuditInterceptor interceptor;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID resourceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        interceptor = new BusinessAuditInterceptor(jdbc);
    }

    @Test
    void deleteExitoso_persisteFilaDeAuditoriaConIdentidadDelHeader() {
        var request = deleteRequest(resourceId.toString());
        request.addHeader("CF-Connecting-IP", "203.0.113.7");
        var response = new MockHttpServletResponse(); // status 200 por defecto

        interceptor.afterCompletion(request, response, new Object(), null);

        verify(jdbc).update(contains("INSERT INTO auth.audit_log"),
                eq(tenantId), eq(userId), eq("/api/v1/core/productos/{id}"),
                eq(resourceId), eq("203.0.113.7"), eq("jest-agent"));
    }

    @Test
    void deleteSinCloudflare_usaRemoteAddr() {
        var response = new MockHttpServletResponse();

        interceptor.afterCompletion(deleteRequest(resourceId.toString()), response, new Object(), null);

        verify(jdbc).update(contains("INSERT INTO auth.audit_log"),
                eq(tenantId), eq(userId), eq("/api/v1/core/productos/{id}"),
                eq(resourceId), eq("127.0.0.1"), eq("jest-agent"));
    }

    @Test
    void getNoDejaRastro() {
        var request = deleteRequest(resourceId.toString());
        request.setMethod("GET");
        var response = new MockHttpServletResponse();

        interceptor.afterCompletion(request, response, new Object(), null);

        verifyNoInteractions(jdbc);
    }

    @Test
    void deleteFallidoNoDejaRastro() {
        var response = new MockHttpServletResponse();
        response.setStatus(404);

        interceptor.afterCompletion(deleteRequest(resourceId.toString()), response, new Object(), null);

        verifyNoInteractions(jdbc);
    }

    @Test
    void pathSinUuidNoAuditaYNoExplota() {
        // Llamada TM-06 forjada con id basura: el parse muere y el catch lo traga.
        var response = new MockHttpServletResponse();

        interceptor.afterCompletion(deleteRequest("reboot"), response, new Object(), null);

        verifyNoInteractions(jdbc);
    }

    private MockHttpServletRequest deleteRequest(String lastSegment) {
        var request = new MockHttpServletRequest("DELETE", "/api/v1/core/productos/" + lastSegment);
        request.addHeader("X-Tenant-Id", tenantId.toString());
        request.addHeader("X-User-Id", userId.toString());
        request.addHeader("User-Agent", "jest-agent");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/core/productos/{id}");
        return request;
    }
}
