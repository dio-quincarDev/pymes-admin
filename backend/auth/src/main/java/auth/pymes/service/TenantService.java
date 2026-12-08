package auth.pymes.service;

import auth.pymes.common.models.dto.request.CreateTenantRequest;
import auth.pymes.common.models.dto.request.SelectTenantRequest;
import auth.pymes.common.models.dto.response.AuthResponse;
import auth.pymes.common.models.dto.response.TenantResponse;
import auth.pymes.common.models.dto.response.UserTenantResponse;
import auth.pymes.common.models.entities.Tenant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;

import java.util.UUID;

public interface TenantService {
    /**
     * Obtiene todos los tenants del usuario (paginado).
     */
    Page<UserTenantResponse> getUserTenants(Pageable pageable, Authentication authentication);

    /**
     * Selecciona un tenant activo y genera nuevos tokens.
     */
    AuthResponse selectTenant(SelectTenantRequest request, Authentication authentication);

    /**
     * Crea un nuevo tenant para el usuario autenticado.
     */
    TenantResponse createTenant(CreateTenantRequest request, Authentication authentication);

    /**
     * DS-030: única puerta de creación de tenants FREE — valida cupo de OWNER (1) con lock
     * sobre el usuario, slug único y fija maxUsers=2 (owner + 1). La usan createTenant,
     * completeRegistration y el flujo OAuth con intent.
     */
    Tenant createFreeTenantForOwner(UUID userId, String name, String slug, String industry);
    /**
     * Realiza el shutdown (soft delete) de un tenant.
     * Solo el OWNER puede ejecutar esta acción.
     * @param tenantId ID del tenant a cerrar
     * @param authentication Contexto de autenticación
     */
    void shutdown(UUID tenantId, Authentication authentication);
}
