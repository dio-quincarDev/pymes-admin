package auth.pymes.integration;

import auth.pymes.service.JwtService;
import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.DockerClientFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TM-08 (security/threat-model.md): con Redis inaccesible la verificación de blacklist debe
 * fallar-open (token permitido, decisión documentada) pero RÁPIDO. Antes del fix el timeout
 * por defecto de Lettuce era 60 s: una caída de Redis colgaba cada request ~2 min.
 * Fix: spring.data.redis.timeout: 3s en application.yaml de auth.
 *
 * Se PAUSA el contenedor en vez de stop/start: stop/start reasigna el puerto mapeado y deja
 * la conexión del contexto compartido apuntando a un puerto muerto para el resto de la suite.
 */
@DisplayName("Integration Tests - Blacklist fail-open rápido con Redis caído (TM-08)")
class TokenBlacklistFailOpenIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private JwtService jwtService;

    @BeforeEach
    void cleanBlacklist() {
        flushRedis();
    }

    @AfterEach
    void unpauseRedis() {
        try {
            docker().unpauseContainerCmd(redis.getContainerId()).exec();
        } catch (Exception e) {
            // no estaba pausado
        }
        flushRedis();
    }

    @Test
    @DisplayName("Redis inaccesible: token revocado pasa (fail-open) en segundos, no colgado 60s")
    void revokedTokenFailsOpenFastWhenRedisIsDown() {
        String token = "tm08-revoked-token";
        jwtService.revokeToken(token);
        assertThat(jwtService.isTokenRevoked(token))
                .as("con Redis arriba, el token revocado está en blacklist")
                .isTrue();

        docker().pauseContainerCmd(redis.getContainerId()).exec();

        long start = System.nanoTime();
        boolean revoked = jwtService.isTokenRevoked(token);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(revoked)
                .as("fail-open documentado: sin Redis el token se permite")
                .isFalse();
        assertThat(elapsedMs)
                .as("timeout 3s debe fallar rápido; antes del fix colgaba 60s. Tardó %d ms", elapsedMs)
                .isLessThan(10_000);
    }

    private static DockerClient docker() {
        return DockerClientFactory.instance().client();
    }
}
