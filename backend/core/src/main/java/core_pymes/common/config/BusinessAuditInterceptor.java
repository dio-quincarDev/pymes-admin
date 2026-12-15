package core_pymes.common.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.UUID;

/**
 * Auditoría forense de negocio (Lab 3, TM-10 obs 5): todo DELETE exitoso sobre una
 * entidad deja fila en auth.audit_log — el mismo libro donde viven los eventos de
 * identidad (LOGIN, ROLE_CHANGE, ...), para reconstruir "quién borró qué y cuándo".
 *
 * shortcut: write cross-schema a auth.audit_log sin migración (un solo DB_USERNAME
 * es dueño de ambos schemas); revisar si audit_log evoluciona o si la DB se parte
 * por servicio — el catch de abajo escondería el rompimiento.
 */
@Component
public class BusinessAuditInterceptor implements HandlerInterceptor {

    private final JdbcTemplate jdbc;

    public BusinessAuditInterceptor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        if (!"DELETE".equals(request.getMethod()) || response.getStatus() / 100 != 2) {
            return;
        }
        try {
            jdbc.update(
                    "INSERT INTO auth.audit_log "
                            + "(tenant_id, user_id, action, resource, resource_id, ip_address, user_agent) "
                            + "VALUES (?, ?, 'DELETE', ?, ?, ?, ?)",
                    UUID.fromString(request.getHeader("X-Tenant-Id")),
                    UUID.fromString(request.getHeader("X-User-Id")),
                    (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                    UUID.fromString(resourceId(request)),
                    clientIp(request),
                    request.getHeader("User-Agent"));
        } catch (Exception ignored) {
            // Best-effort: la auditoría nunca debe romper el response ya entregado.
            // Ids basura (TM-06) mueren acá o en la FK de auth.audit_log: no dejan fila.
        }
    }

    private static String resourceId(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.substring(uri.lastIndexOf('/') + 1);
    }

    // Misma lección que ClientIpResolver (TM-09/TM-10): CF-Connecting-IP lo sobreescribe
    // Cloudflare; el XFF no se lee porque su primera entrada la controla el cliente.
    private static String clientIp(HttpServletRequest request) {
        String cfIp = request.getHeader("CF-Connecting-IP");
        if (cfIp != null && !cfIp.isBlank()) {
            return cfIp.trim();
        }
        return request.getRemoteAddr();
    }
}
