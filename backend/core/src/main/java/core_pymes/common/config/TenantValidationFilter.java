package core_pymes.common.config;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@Order(1)
public class TenantValidationFilter implements Filter {

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;

        String headerTenantId = request.getHeader("X-Tenant-Id");
        String paramTenantId = request.getParameter("tenantId");

        boolean businessRoute = request.getRequestURI().startsWith("/api/v1/core");

        // El tenant solo puede venir del contexto autenticado (header inyectado por el gateway).
        if (businessRoute && (headerTenantId == null || headerTenantId.isBlank())) {
            forbidden(response, "Missing authenticated tenant");
            return;
        }

        if (headerTenantId != null && paramTenantId != null && !headerTenantId.equals(paramTenantId)) {
            forbidden(response, "Tenant ID mismatch");
            return;
        }

        chain.doFilter(servletRequest, servletResponse);
    }

    private static void forbidden(HttpServletResponse response, String error) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + error + "\",\"status\":403}");
    }
}