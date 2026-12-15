package core_pymes.common.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * ponytail: 1 filtro, Redis, replay respuesta — sin tabla nueva, sin lib nueva.
 * DS-008: la clave se RESERVA (IN_PROGRESS, 30s) antes de chain.doFilter; 2xx → DONE 6h,
 * error → se libera. Fingerprint (ruta+body+identidad) para no replayear otra request.
 * DS-031: @ConditionalOnBean en un @Component se evalúa antes de la auto-configuración y
 * nunca matchea (mismo caso que documentó CacheConfig). Redis es obligatorio en core: si
 * falta, que reviente el arranque, no que el filtro desaparezca en silencio.
 */
@Component
@Order(0)
@RequiredArgsConstructor
@Slf4j
public class IdempotencyFilter extends OncePerRequestFilter {

    private final StringRedisTemplate stringRedisTemplate;
    private static final Duration DONE_TTL = Duration.ofHours(6);
    private static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(30);
    private static final String HEADER = "Idempotency-Key";
    private static final String PREFIX = "idempotency:";
    private static final String IN_PROGRESS = "IN_PROGRESS|";
    private static final String DONE = "DONE";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        // ponytail: solo POST creaciones/pagos — PUT/DELETE ya idempotentes por PK, GET no cachea
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        String key = request.getHeader(HEADER);
        if (key == null || key.isBlank()) {
            chain.doFilter(request, response);
            return;
        }

        // scope por tenant para no colisionar entre pymes
        String tenant = request.getHeader("X-Tenant-Id");
        String redisKey = PREFIX + (tenant != null ? tenant + ":" : "") + key;

        // DS-008: el body se lee una vez — el replay también necesita el fingerprint para comparar
        var cachedRequest = new CachedBodyHttpServletRequest(request);
        String fingerprint = fingerprint(cachedRequest);

        String entry = stringRedisTemplate.opsForValue().get(redisKey);
        if (entry != null) {
            if (entry.startsWith(IN_PROGRESS)) {
                conflict(response, true);
                return;
            }
            String[] parts = entry.split("\\|", 5);
            if (parts.length == 5 && DONE.equals(parts[0]) && parts[1].equals(fingerprint)) {
                log.debug("Idempotency replay key={} tenant={}", key, tenant);
                response.setStatus(Integer.parseInt(parts[2]));
                response.setContentType(parts[3]);
                response.getWriter().write(parts[4]);
                return;
            }
            // formato viejo (3 partes) o fingerprint distinto: 409 seguro, expira solo en ≤6h
            conflict(response, false);
            return;
        }

        // DS-008: reservar ANTES de mutar — el primero gana, el concurrente con la misma clave 409
        Boolean reserved = stringRedisTemplate.opsForValue()
                .setIfAbsent(redisKey, IN_PROGRESS + fingerprint, IN_PROGRESS_TTL);
        if (!Boolean.TRUE.equals(reserved)) {
            conflict(response, true);
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        chain.doFilter(cachedRequest, wrapped);

        int status = wrapped.getStatus();
        if (status >= 200 && status < 300) {
            String body = new String(wrapped.getContentAsByteArray(), wrapped.getCharacterEncoding());
            String contentType = wrapped.getContentType() != null ? wrapped.getContentType() : "application/json";
            stringRedisTemplate.opsForValue()
                    .set(redisKey, DONE + "|" + fingerprint + "|" + status + "|" + contentType + "|" + body, DONE_TTL);
        } else {
            // errores no se cachean ni dejan reserva — el reintento puede ejecutar
            stringRedisTemplate.delete(redisKey);
        }
        wrapped.copyBodyToResponse();
    }

    // DS-008: '#' separa campos porque '|' es el delimitador de la entrada en Redis
    private String fingerprint(CachedBodyHttpServletRequest request) {
        String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(request.getBody()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible", e);
        }
        return String.join("#",
                request.getMethod(),
                request.getRequestURI(),
                request.getQueryString() != null ? request.getQueryString() : "",
                digest,
                request.getHeader("X-User-Id") != null ? request.getHeader("X-User-Id") : "",
                request.getHeader("X-User-Role") != null ? request.getHeader("X-User-Role") : "");
    }

    private void conflict(HttpServletResponse response, boolean retryAfter) throws IOException {
        // retryAfter solo si hay una request en vuelo; el mismatch de fingerprint es permanente
        if (retryAfter) {
            response.setHeader("Retry-After", "1");
        }
        response.sendError(409);
    }
}
