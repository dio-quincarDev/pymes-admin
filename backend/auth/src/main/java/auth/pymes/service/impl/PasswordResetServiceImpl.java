package auth.pymes.service.impl;

import auth.pymes.common.config.RateLimitService;
import auth.pymes.common.models.entities.UserEntity;
import auth.pymes.repositories.RefreshTokenRepository;
import auth.pymes.repositories.UserEntityRepository;
import auth.pymes.service.PasswordResetService;
import auth.pymes.service.AuditService;
import auth.pymes.service.EmailService;
import auth.pymes.utils.exception.CodigoError;
import auth.pymes.utils.exception.auth.AuthenticationException;
import auth.pymes.utils.exception.auth.PasswordResetTokenInvalidException;
import auth.pymes.utils.exception.custom.InvalidInputException;
import auth.pymes.utils.tools.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordResetServiceImpl implements PasswordResetService {

    private static final String RESET_KEY_PREFIX = "password:reset:";
    private static final Duration TOKEN_TTL = Duration.ofMinutes(15);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RedisTemplate<String, Object> redisTemplate;
    private final UserEntityRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final RateLimitService rateLimitService;
    private final AuditService auditService;

    @Value("${app.frontend.url}")
    private String frontendUrl;

    @Override
    @Transactional
    public boolean generateResetToken(String email, HttpServletRequest httpRequest) {
        // Rate limit: prevent password reset spam (by IP)
        String rateLimitKey = "forgot:" + ClientIpResolver.resolve(httpRequest);
        if (!rateLimitService.isAllowed(rateLimitKey)) {
            log.warn("Rate limit excedido para solicitud de reset de contraseña desde IP: {}", ClientIpResolver.resolve(httpRequest));
            return false;
        }

        UserEntity user = userRepository.findByEmail(email).orElse(null);

        if (user == null) {
            log.warn("Solicitud de reset para email no existente: {}", email);
            simulateProcessingDelay();
            return false;
        }

        String token = generateSecureToken();
        String key = RESET_KEY_PREFIX + token;

        redisTemplate.opsForValue().set(key, user.getEmail(), TOKEN_TTL);
        log.info("Token de reset generado para usuario: {} (TTL: {} min)", user.getEmail(), TOKEN_TTL.toMinutes());

        sendResetEmail(user, token);

        return true;
    }

    private void sendResetEmail(UserEntity user, String token) {
        String baseUrl = frontendUrl.replace(":9000", ":9200");
        String resetUrl = baseUrl + "/#/reset-password?token=" + token;

        Map<String, Object> variables = Map.of(
                "name", user.getName(),
                "url", resetUrl
        );

        emailService.send(user.getEmail(), "Recupera tu contraseña - Pymes Admin", "password-reset", variables);
    }

    @Override
    @Transactional
    public void resetPassword(String token, String newPassword, HttpServletRequest httpRequest) {
        // Validar tamaño del token para evitar claves Redis gigantes / DoS
        if (token == null || token.isBlank() || token.length() > 128) {
            throw new PasswordResetTokenInvalidException();
        }
        String key = RESET_KEY_PREFIX + token;
        Object emailObj = redisTemplate.opsForValue().get(key);

        if (emailObj == null) {
            throw new PasswordResetTokenInvalidException();
        }

        String email = emailObj.toString();
        UserEntity user = userRepository.findByEmail(email)
                .orElseThrow(() -> new AuthenticationException(CodigoError.USER_NOT_FOUND_BY_EMAIL, email));

        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);

        // Revocar todas las sesiones activas tras cambio de contraseña
        try {
            refreshTokenRepository.deleteByUserId(user.getId());
        } catch (Exception e) {
            log.warn("No se pudieron revocar refresh tokens tras reset: {}", e.getMessage());
        }

        redisTemplate.delete(key);
        auditService.record("PASSWORD_RESET", null, user.getId(), "AUTH", null,
                Map.of("provider", "LOCAL"), httpRequest);
        log.info("Contraseña actualizada exitosamente para usuario: {}", email);
    }

    private void simulateProcessingDelay() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
