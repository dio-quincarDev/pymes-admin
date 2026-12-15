package core_pymes.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: el tenant solo se deriva del contexto autenticado")
class TenantIsolationHardeningIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    @DisplayName("Sin X-Tenant-Id en ruta de negocio → 403")
    void missingTenantHeaderForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/core/productos"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("?tenantId distinto del header → 403")
    void queryParamMismatchForbidden() throws Exception {
        var tenantA = UUID.randomUUID();
        var tenantB = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/core/productos")
                        .header("X-Tenant-Id", tenantA)
                        .param("tenantId", tenantB.toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("El tenantId del body no manda: el producto nace en el tenant del header")
    void bodyTenantIsIgnored() throws Exception {
        var tenantA = UUID.randomUUID();
        var tenantB = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/core/productos")
                        .header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantB.toString(),
                                "name", "Producto de A",
                                "sku", "A-001"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenantA.toString()));

        mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("La caché de detalle incluye el tenant en la clave")
    void cacheKeyIncludesTenant() throws Exception {
        var tenantA = UUID.randomUUID();
        var tenantB = UUID.randomUUID();

        var created = mockMvc.perform(post("/api/v1/core/productos")
                        .header("X-Tenant-Id", tenantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Cache B", "sku", "CB-001"))))
                .andExpect(status().isOk())
                .andReturn();
        var id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();

        // Calienta la caché de detalle con B
        mockMvc.perform(get("/api/v1/core/productos/{id}", id).header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk());

        // A pide el mismo id: el check se ejecuta, no hay hit cross-tenant
        mockMvc.perform(get("/api/v1/core/productos/{id}", id).header("X-Tenant-Id", tenantA))
                .andExpect(status().isNotFound());

        var keys = redisTemplate.keys("productos*");
        assertThat(keys).isNotNull();
        assertThat(keys).anyMatch(k -> k.equals("productos::" + tenantB + ":" + id));
        assertThat(keys).noneMatch(k -> k.endsWith("::" + id));
    }
}
