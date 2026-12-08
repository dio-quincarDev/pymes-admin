package core_pymes.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DS-011 (DEXA): una factura no puede quedar con importes incompatibles —
 * descuento mayor al importe, descuento global excesivo, gasto sin items sin
 * total. Todo rechazo es atómico: no inserta factura ni items.
 */
@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: DS-011 — facturas rechazan importes incompatibles")
class FacturaMontosIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String crearProducto(UUID tenantId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/core/productos")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(),
                                "name", "Producto DS-011",
                                "sku", "SKU-DS011-" + UUID.randomUUID()))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private Map<String, Object> item(String productId, Number cantidad, Number precio, Number descuento) {
        var item = new HashMap<String, Object>();
        item.put("productoId", productId);
        item.put("fueSuelto", true);
        item.put("cantidad", cantidad);
        item.put("precioUnitario", precio);
        item.put("itbmsTasa", 0);
        if (descuento != null) item.put("descuento", descuento);
        return item;
    }

    private Map<String, Object> facturaBody(UUID tenantId, String tipo, Number descuentoGlobal,
                                            Number total, List<Map<String, Object>> items) {
        var body = new HashMap<String, Object>();
        body.put("tenantId", tenantId.toString());
        body.put("fecha", "2026-06-01");
        body.put("tipo", tipo);
        if (descuentoGlobal != null) body.put("descuentoGlobal", descuentoGlobal);
        if (total != null) body.put("total", total);
        if (items != null) body.put("items", items);
        return body;
    }

    private ResultActions crear(UUID tenantId, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/core/facturas")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)));
    }

    private Integer countFacturas(UUID tenantId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM invoices WHERE tenant_id = ?", Integer.class, tenantId);
    }

    @Test
    @DisplayName("item 1×100 con descuento 200 → 400, sin factura ni items (caso DEXA)")
    void descuentoExcesivoPorItem() throws Exception {
        var tenantId = UUID.randomUUID();
        var productId = crearProducto(tenantId);

        crear(tenantId, facturaBody(tenantId, "FACTURA", null, null,
                        List.of(item(productId, 1, 100, 200))))
                .andExpect(status().isBadRequest());

        assertThat(countFacturas(tenantId)).isZero();
    }

    @Test
    @DisplayName("descuento global 150 sobre base 100 → 400, sin factura")
    void descuentoGlobalExcesivo() throws Exception {
        var tenantId = UUID.randomUUID();
        var productId = crearProducto(tenantId);

        crear(tenantId, facturaBody(tenantId, "FACTURA", 150, null,
                        List.of(item(productId, 1, 100, null))))
                .andExpect(status().isBadRequest());

        assertThat(countFacturas(tenantId)).isZero();
    }

    @Test
    @DisplayName("gasto sin items sin total → 400, sin factura")
    void gastoSinItemsTotalAusente() throws Exception {
        var tenantId = UUID.randomUUID();

        crear(tenantId, facturaBody(tenantId, "GASTO_OPERATIVO", null, null, null))
                .andExpect(status().isBadRequest());

        assertThat(countFacturas(tenantId)).isZero();
    }

    @Test
    @DisplayName("gasto total 100 con descuento global 150 → 400, sin factura")
    void gastoDescuentoGlobalExcesivo() throws Exception {
        var tenantId = UUID.randomUUID();

        crear(tenantId, facturaBody(tenantId, "GASTO_OPERATIVO", 150, 100, null))
                .andExpect(status().isBadRequest());

        assertThat(countFacturas(tenantId)).isZero();
    }

    @Test
    @DisplayName("factura válida sigue funcionando: 1×100 ITBMS 7 → total 107")
    void facturaValida() throws Exception {
        var tenantId = UUID.randomUUID();
        var productId = crearProducto(tenantId);
        var validItem = item(productId, 1, 100, null);
        validItem.put("itbmsTasa", 7);

        crear(tenantId, facturaBody(tenantId, "FACTURA", null, null, List.of(validItem)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(107.0))
                .andExpect(jsonPath("$.status").value("REGISTRADA"));
    }

    @Test
    @DisplayName("pagar una factura legacy con total −100 → 400 (backstop), queda REGISTRADA")
    void pagarFacturaLegacyNegativa() throws Exception {
        var tenantId = UUID.randomUUID();
        var facturaId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO invoices (id, tenant_id, invoice_number, issue_date, type, global_discount, status, total)
                VALUES (?, ?, 'F-LEGACY-0001', '2026-06-01', 'FACTURA', 0, 'REGISTRADA', -100)
                """, facturaId, tenantId);

        mockMvc.perform(post("/api/v1/core/facturas/{id}/pagar", facturaId)
                        .header("X-Tenant-Id", tenantId))
                .andExpect(status().isBadRequest());

        String estado = jdbcTemplate.queryForObject(
                "SELECT status FROM invoices WHERE id = ?", String.class, facturaId);
        assertThat(estado).isEqualTo("REGISTRADA");
        BigDecimal total = jdbcTemplate.queryForObject(
                "SELECT total FROM invoices WHERE id = ?", BigDecimal.class, facturaId);
        assertThat(total).isEqualByComparingTo("-100");
    }
}
