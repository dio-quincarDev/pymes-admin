package auth.pymes.service.impl;

import auth.pymes.common.models.dto.response.MemberResponse;
import auth.pymes.common.models.entities.UserEntity;
import auth.pymes.common.models.entities.UserTenant;
import auth.pymes.common.models.enums.RoleName;
import auth.pymes.common.models.mappers.UserMapper;
import auth.pymes.repositories.RefreshTokenRepository;
import auth.pymes.repositories.TenantRepository;
import auth.pymes.repositories.UserEntityRepository;
import auth.pymes.repositories.UserTenantRepository;
import auth.pymes.service.AuditService;
import auth.pymes.service.MemberService;
import auth.pymes.utils.exception.auth.AuthorizationException;
import auth.pymes.utils.exception.custom.InvalidInputException;
import auth.pymes.utils.exception.custom.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

import static auth.pymes.utils.exception.CodigoError.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class MemberServiceImpl implements MemberService {

    private final UserEntityRepository userRepository;
    private final TenantRepository tenantRepository;
    private final UserTenantRepository userTenantRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserMapper userMapper;
    private final AuditService auditService;

    @Override
    public Page<MemberResponse> getTenantUsers(UUID tenantId, Pageable pageable, Object principal) {
        String requesterEmail = extractEmail(principal);
        UserEntity requester = userRepository.findByEmail(requesterEmail)
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_EMAIL, requesterEmail));

        UserTenant requesterRelation = userTenantRepository.findByUserIdAndTenantId(requester.getId(), tenantId)
                .orElseThrow(() -> new AuthorizationException(USER_NOT_IN_TENANT, tenantId));

        if (requesterRelation.getRole() != RoleName.OWNER && requesterRelation.getRole() != RoleName.ADMIN) {
            throw new AuthorizationException(INSUFFICIENT_PERMISSIONS);
        }

        tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(TENANT_NOT_FOUND, tenantId));

        Page<UserTenant> userTenants = userTenantRepository.findByTenantIdAndIsActiveTrue(tenantId, pageable);

        return userTenants.map(ut -> new MemberResponse(
                userMapper.toResponse(ut.getUser()),
                ut.getRole(),
                ut.getAcceptedAt() != null,
                ut.getCreatedAt()
        ));
    }

    @Override
    @Transactional
    public MemberResponse updateUserRole(UUID tenantId, UUID userId, String newRole, Object principal) {
        String requesterEmail = extractEmail(principal);
        UserEntity requester = userRepository.findByEmail(requesterEmail)
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_EMAIL, requesterEmail));

        UserTenant requesterRelation = userTenantRepository.findByUserIdAndTenantId(requester.getId(), tenantId)
                .orElseThrow(() -> new AuthorizationException(USER_NOT_IN_TENANT, tenantId));

        // ponytail: solo OWNER puede editar roles — ADMIN queda lectura
        if (requesterRelation.getRole() != RoleName.OWNER) {
            throw new AuthorizationException(INSUFFICIENT_PERMISSIONS);
        }

        UserTenant targetRelation = userTenantRepository.findByUserIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_IN_TENANT, userId));

        RoleName targetRole = targetRelation.getRole();
        RoleName newRoleEnum;
        try {
            newRoleEnum = RoleName.valueOf(newRole);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException(INVALID_ROLE, newRole);
        }

        if (targetRole == RoleName.OWNER) {
            throw new AuthorizationException(OWNER_CANNOT_BE_REMOVED);
        }

        // ponytail: bloquea crear segundo OWNER y escalada via newRole
        if (newRoleEnum == RoleName.OWNER) {
            throw new AuthorizationException(INSUFFICIENT_PERMISSIONS, "Cannot assign OWNER role");
        }

        targetRelation.setRole(newRoleEnum);
        userTenantRepository.save(targetRelation);
        // Un rol degradado no puede seguir usando el refresh token emitido con el rol anterior.
        refreshTokenRepository.deleteByUserIdAndTenantId(userId, tenantId);

        auditService.record("ROLE_CHANGE", tenantId, requester.getId(), "MEMBER", userId,
                Map.of("from", targetRole.name(), "to", newRoleEnum.name()), null);
        log.info("Usuario {} cambió rol de userId={} a {} en tenant {}",
                requester.getEmail(), userId, newRole, tenantId);

        return new MemberResponse(
                userMapper.toResponse(targetRelation.getUser()),
                targetRelation.getRole(),
                targetRelation.getAcceptedAt() != null,
                targetRelation.getCreatedAt()
        );
    }

    @Override
    @Transactional
    public void deleteUserFromTenant(UUID tenantId, UUID userId, Object principal) {
        String requesterEmail = extractEmail(principal);
        UserEntity requester = userRepository.findByEmail(requesterEmail)
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_BY_EMAIL, requesterEmail));

        UserTenant requesterRelation = userTenantRepository.findByUserIdAndTenantId(requester.getId(), tenantId)
                .orElseThrow(() -> new AuthorizationException(USER_NOT_IN_TENANT, tenantId));

        if (requesterRelation.getRole() != RoleName.OWNER) {
            throw new AuthorizationException(INSUFFICIENT_PERMISSIONS);
        }

        UserTenant targetRelation = userTenantRepository.findByUserIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_IN_TENANT, userId));

        if (targetRelation.getRole() == RoleName.OWNER) {
            throw new AuthorizationException(OWNER_CANNOT_BE_REMOVED);
        }

        if (requester.getId().equals(userId)) {
            throw new AuthorizationException(OWNER_CANNOT_BE_REMOVED,
                    "Owner cannot remove themselves. Transfer ownership first.");
        }

        userTenantRepository.delete(targetRelation);
        // Expulsado: sin refresh token no puede renovar la sesión del tenant.
        refreshTokenRepository.deleteByUserIdAndTenantId(userId, tenantId);

        auditService.record("MEMBER_REMOVED", tenantId, requester.getId(), "MEMBER", userId, null, null);
        log.info("Usuario {} desvinculó userId={} del tenant {}", requester.getEmail(), userId, tenantId);
    }

    private String extractEmail(Object principal) {
        if (principal instanceof OAuth2User oAuth2User) {
            return oAuth2User.getAttribute("email");
        }
        if (principal instanceof UserDetails userDetails) {
            return userDetails.getUsername();
        }
        if (principal instanceof String email) {
            return email;
        }
        throw new AuthorizationException(UNAUTHORIZED_ACCESS, "Could not extract email from principal");
    }
}
