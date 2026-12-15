package core_pymes.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import core_pymes.common.config.IdempotencyFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: idempotencia de POST (DS-031)")
class IdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    // DS-031: @ConditionalOnBean se evalúa antes de la auto-configuración, así que el filtro
    // nunca se registra. required=false para que el rojo sea la aserción, no el contexto.
    @Autowired(required = false)
    private IdempotencyFilter idempotencyFilter;

    @Test
    @DisplayName("El filtro de idempotencia está registrado (DS-031)")
    void idempotencyFilterIsRegistered() {
        assertThat(idempotencyFilter).isNotNull();
    }

    @Test
    @DisplayName("Mismo Idempotency-Key → replay y un solo efecto (DS-031)")
    void sameKeyReplaysAndDoesNotDuplicate() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();
        var body = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "name", "Replay SA",
                "contactName", "Dio Replay",
                "contactPhone", "555-0100",
                "contactEmail", "replay@pymeq.test"));

        postProveedor(tenantId, key, body).andExpect(status().isOk());
        postProveedor(tenantId, key, body).andExpect(status().isOk());

        var providers = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM core.providers WHERE tenant_id = ? AND name = ?",
                Integer.class, tenantId, "Replay SA");
        assertThat(providers).isEqualTo(1);

        assertThat(redisTemplate.hasKey("idempotency:" + tenantId + ":" + key)).isTrue();
    }

    private ResultActions postProveedor(UUID tenantId, String key, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/core/proveedores")
                .header("X-Tenant-Id", tenantId)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }
}
