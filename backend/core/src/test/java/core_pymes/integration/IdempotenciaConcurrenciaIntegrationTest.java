package core_pymes.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DS-008 (DEXA): la clave de idempotencia se reserva ANTES de ejecutar la mutación.
 * El fingerprint (ruta+body+identidad) hace que reusar la clave con otro cuerpo,
 * otra ruta u otro rol dé conflicto en vez de replayear una respuesta ajena.
 * El rol va por header X-User-Role (lo que el gateway inyecta): el SecurityContext
 * del test no se propaga a hilos, el header sí corre en cada request.
 */
@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: DS-008 — la clave se reserva antes de ejecutar")
class IdempotenciaConcurrenciaIntegrationTest extends AbstractIntegrationTest {

    private static final String RUTA_PROVEEDORES = "/api/v1/core/proveedores";
    private static final String RUTA_FACTURAS = "/api/v1/core/facturas";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    @DisplayName("20 POST concurrentes con igual clave → una sola fila (criterio DEXA)")
    void veintePostConcurrentesUnaSolaOperacion() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();
        var body = proveedorBody(tenantId, "Concurrente SA");
        int hilos = 20;
        var barrier = new CyclicBarrier(hilos);
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        try {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < hilos; i++) {
                futures.add(pool.submit(postConcurrente(tenantId, key, body, barrier)));
            }
            var statuses = new ArrayList<Integer>();
            for (var future : futures) {
                statuses.add(future.get(30, TimeUnit.SECONDS));
            }
            assertThat(proveedores(tenantId)).isEqualTo(1);
            assertThat(statuses).contains(200);
            assertThat(statuses).allSatisfy(s -> assertThat(s).isIn(200, 409));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("misma clave con otro cuerpo → 409, no replay de la primera respuesta")
    void mismaClaveDistintoCuerpoConflicto() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();

        postProveedor(tenantId, key, proveedorBody(tenantId, "Empresa A"), "OWNER")
                .andExpect(status().isOk());
        postProveedor(tenantId, key, proveedorBody(tenantId, "Empresa B"), "OWNER")
                .andExpect(status().isConflict());

        assertThat(proveedores(tenantId)).isEqualTo(1);
    }

    @Test
    @DisplayName("misma clave en otra ruta → 409, no replay del proveedor en facturas")
    void mismaClaveDistintaRutaConflicto() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();

        postProveedor(tenantId, key, proveedorBody(tenantId, "Empresa A"), "OWNER")
                .andExpect(status().isOk());
        mockMvc.perform(post(RUTA_FACTURAS)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("X-User-Role", "OWNER")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("replay con otro rol → 409: el @PreAuthorize saltado por el replay queda cubierto")
    void replayConOtroRolRechazado() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();
        var body = proveedorBody(tenantId, "Empresa A");

        postProveedor(tenantId, key, body, "OWNER").andExpect(status().isOk());
        postProveedor(tenantId, key, body, "COLLABORADOR").andExpect(status().isConflict());
    }

    @Test
    @DisplayName("un 400 libera la reserva: la clave queda usable para el reintento")
    void errorLiberaReservaYReintentoEjecuta() throws Exception {
        var tenantId = UUID.randomUUID();
        var key = UUID.randomUUID().toString();

        mockMvc.perform(post(RUTA_PROVEEDORES)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("X-User-Role", "OWNER")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{no-json"))
                .andExpect(status().isBadRequest());

        assertThat(redisTemplate.hasKey("idempotency:" + tenantId + ":" + key)).isFalse();

        postProveedor(tenantId, key, proveedorBody(tenantId, "Empresa A"), "OWNER")
                .andExpect(status().isOk());
        assertThat(proveedores(tenantId)).isEqualTo(1);
    }

    private Callable<Integer> postConcurrente(UUID tenantId, String key, String body, CyclicBarrier barrier) {
        return () -> {
            barrier.await(10, TimeUnit.SECONDS);
            MvcResult result = mockMvc.perform(post(RUTA_PROVEEDORES)
                            .header("X-Tenant-Id", tenantId.toString())
                            .header("X-User-Role", "OWNER")
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn();
            return result.getResponse().getStatus();
        };
    }

    private ResultActions postProveedor(UUID tenantId, String key, String body, String role) throws Exception {
        return mockMvc.perform(post(RUTA_PROVEEDORES)
                .header("X-Tenant-Id", tenantId.toString())
                .header("X-User-Role", role)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String proveedorBody(UUID tenantId, String name) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "name", name,
                "contactName", "Contacto DS-008",
                "contactPhone", "555-0100",
                "contactEmail", "ds008@pymeq.test"));
    }

    private Integer proveedores(UUID tenantId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM providers WHERE tenant_id = ?", Integer.class, tenantId);
    }
}
