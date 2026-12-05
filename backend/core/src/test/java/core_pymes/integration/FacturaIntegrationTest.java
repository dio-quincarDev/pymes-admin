package core_pymes.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: Factura")
class FacturaIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Create and get provider")
    void createAndGetProvider() throws Exception {
        var tenantId = UUID.randomUUID();

        var body = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "name", "Distribuidora ABC",
                "contactName", "Carlos Perez",
                "contactPhone", "555-0100",
                "contactEmail", "carlos@abc.com"));

        var result = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Distribuidora ABC"))
                .andExpect(jsonPath("$.contactName").value("Carlos Perez"))
                .andExpect(jsonPath("$.contactPhone").value("555-0100"))
                .andExpect(jsonPath("$.contactEmail").value("carlos@abc.com"))
                .andReturn();

        var id = objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/core/proveedores/{id}", id).header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Distribuidora ABC"));
    }

    @Test
    @DisplayName("Create invoice with items calculates total and generates number")
    void createInvoiceWithItems() throws Exception {
        var tenantId = UUID.randomUUID();

        // Create product
        var prodBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(), "name", "Arroz", "sku", "ARR-INT-001"));
        var prodResult = mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(prodBody))
                .andExpect(status().isOk()).andReturn();
        var productId = objectMapper.readTree(prodResult.getResponse().getContentAsString()).get("id").asText();

        // Create presentation
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Bolsa de 1 Kg", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();

        // Create provider
        var provBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(), "name", "Distribuidora XYZ"));
        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(provBody))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();

        // Create invoice
        var item = Map.of(
                "productoId", productId,
                "presentacionId", presentacionId,
                "cantidad", 10,
                "precioUnitario", 5.50,
                "descuento", 0);
        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-01",
                "tipo", "FACTURA",
                "metodoPago", "EFECTIVO",
                "descuentoGlobal", 0,
                "items", List.of(item)));

        mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invoiceBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiceNumber").value("F-PROV-2026-0001"))
                .andExpect(jsonPath("$.total").value(58.85))
                .andExpect(jsonPath("$.itbmsTotal").value(3.85))
                .andExpect(jsonPath("$.subtotalGravado").value(55.0))
                .andExpect(jsonPath("$.status").value("REGISTRADA"))
                .andExpect(jsonPath("$.items[0].productName").value("Arroz"))
                .andExpect(jsonPath("$.items[0].subtotal").value(55.0))
                .andExpect(jsonPath("$.items[0].itbmsTasa").value(7))
                .andExpect(jsonPath("$.items[0].itbmsMonto").value(3.85));
    }

    @Test
    @DisplayName("Pay invoice changes status to PAGADA")
    void payInvoice() throws Exception {
        var tenantId = UUID.randomUUID();

        // Create product
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Fideos", "sku", "FID-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantId)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();

        // Create presentation
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Paquete", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();

        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Mayorista SA"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();

        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-15",
                "tipo", "FACTURA",
                "items", List.of(Map.of(
                        "productoId", productId,
                        "presentacionId", presentacionId,
                        "cantidad", 2,
                        "precioUnitario", 10,
                        "descuento", 0))));
        var invResult = mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(invoiceBody))
                .andExpect(status().isOk()).andReturn();
        var invoiceId = objectMapper.readTree(invResult.getResponse().getContentAsString()).get("id").asText();

        // Pay
        mockMvc.perform(post("/api/v1/core/facturas/{id}/pagar", invoiceId).header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAGADA"));

        // Verify persisted
        mockMvc.perform(get("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAGADA"));
    }

    @Test
    @DisplayName("Tenant isolation — invoices are scoped by tenantId")
    void tenantIsolation() throws Exception {
        var tenantA = UUID.randomUUID();
        var tenantB = UUID.randomUUID();

        // Create product + presentation + provider + invoice for tenant A
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.toString(), "name", "Azúcar", "sku", "AZU-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantA)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();

        var presBody = objectMapper.writeValueAsString(Map.of("name", "Bolsa", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();

        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.toString(), "name", "Prov A"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.toString(),
                                "proveedorId", providerId,
                                "fecha", "2026-06-01",
                                "tipo", "FACTURA",
                                "items", List.of(Map.of(
                                        "productoId", productId,
                                        "presentacionId", presentacionId,
                                        "cantidad", 1,
                                        "precioUnitario", 10,
                                        "descuento", 0))))))
                .andExpect(status().isOk());

        // Tenant B sees no invoices
        mockMvc.perform(get("/api/v1/core/facturas").header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Tenant B sees no providers
        mockMvc.perform(get("/api/v1/core/proveedores").header("X-Tenant-Id", tenantB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("Cross-tenant IDOR — factura/proveedor de otro tenant retorna 404")
    void crossTenantIdorReturns404() throws Exception {
        var tenantA = UUID.randomUUID();
        var tenantB = UUID.randomUUID();

        // Crear provider para tenant A
        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.toString(), "name", "Prov IDOR"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();

        // Tenant B intenta leer provider de A → 404
        mockMvc.perform(get("/api/v1/core/proveedores/{id}", providerId).header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound());

        // Crear producto + presentacion + factura para tenant A
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantA.toString(), "name", "Prod IDOR", "sku", "IDOR-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantA)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Unidad", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();
        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantA.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-15",
                "tipo", "FACTURA",
                "items", List.of(Map.of(
                        "productoId", productId,
                        "presentacionId", presentacionId,
                        "cantidad", 1,
                        "precioUnitario", 10,
                        "descuento", 0))));
        var invResult = mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantA)
                        .contentType(MediaType.APPLICATION_JSON).content(invoiceBody))
                .andExpect(status().isOk()).andReturn();
        var invoiceId = objectMapper.readTree(invResult.getResponse().getContentAsString()).get("id").asText();

        // Tenant B intenta leer factura de A → 404
        mockMvc.perform(get("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound());
        // Tenant B intenta pagar factura de A → 404
        mockMvc.perform(post("/api/v1/core/facturas/{id}/pagar", invoiceId).header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound());
        // Tenant B intenta borrar factura de A → 404 (no 403, evita enumeración)
        mockMvc.perform(delete("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantB))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Delete REGISTRADA succeeds (OWNER soft-delete)")
    void deleteRegistradaSucceeds() throws Exception {
        var tenantId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Borrable", "sku", "BOR-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantId)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Unidad", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();
        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Prov Del"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();
        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-20",
                "tipo", "FACTURA",
                "items", List.of(Map.of(
                        "productoId", productId,
                        "presentacionId", presentacionId,
                        "cantidad", 1,
                        "precioUnitario", 10,
                        "descuento", 0))));
        var invResult = mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(invoiceBody))
                .andExpect(status().isOk()).andReturn();
        var invoiceId = objectMapper.readTree(invResult.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(delete("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantId))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/core/facturas").header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("Delete PAGADA succeeds (anular pagada) - ponytail: REGISTRADA|PAGADA via soft-delete")
    void deletePagadaSucceeds() throws Exception {
        var tenantId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "PagadaDel", "sku", "PAG-DEL-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantId)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Unidad", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();
        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Prov Pagada"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();
        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-21",
                "tipo", "FACTURA",
                "items", List.of(Map.of(
                        "productoId", productId,
                        "presentacionId", presentacionId,
                        "cantidad", 2,
                        "precioUnitario", 5,
                        "descuento", 0))));
        var invResult = mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(invoiceBody))
                .andExpect(status().isOk()).andReturn();
        var invoiceId = objectMapper.readTree(invResult.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/core/facturas/{id}/pagar", invoiceId).header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAGADA"));

        mockMvc.perform(delete("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantId))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/core/facturas").header("X-Tenant-Id", tenantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("Delete forbidden for non-OWNER (RBAC) - hasRole OWNER only")
    void deleteForbiddenForNonOwner() throws Exception {
        var tenantId = UUID.randomUUID();
        // create invoice as OWNER first
        mockMvc.perform(post("/api/v1/core/productos").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Prod RBAC", "sku", "RBAC-001"))))
                .andExpect(status().isOk());
        var productId = objectMapper.readTree(mockMvc.perform(get("/api/v1/core/productos").header("X-Tenant-Id", tenantId)).andReturn()
                .getResponse().getContentAsString()).get(0).get("id").asText();
        var presBody = objectMapper.writeValueAsString(Map.of("name", "Unidad", "conversion", 2));
        var presResult = mockMvc.perform(post("/api/v1/core/productos/{id}/presentaciones", productId).header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(presBody))
                .andExpect(status().isOk()).andReturn();
        var presentacionId = objectMapper.readTree(presResult.getResponse().getContentAsString()).get("id").asText();
        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Prov RBAC"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();
        var invoiceBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-22",
                "tipo", "FACTURA",
                "items", List.of(Map.of(
                        "productoId", productId,
                        "presentacionId", presentacionId,
                        "cantidad", 1,
                        "precioUnitario", 10,
                        "descuento", 0))));
        var invResult = mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON).content(invoiceBody))
                .andExpect(status().isOk()).andReturn();
        var invoiceId = objectMapper.readTree(invResult.getResponse().getContentAsString()).get("id").asText();

        // try delete as non-OWNER -> 403
        mockMvc.perform(delete("/api/v1/core/facturas/{id}", invoiceId).header("X-Tenant-Id", tenantId)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("other").roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Create GASTO_OPERATIVO without items uses direct total")
    void createGastoOperativoSinItems() throws Exception {
        var tenantId = UUID.randomUUID();

        var provResult = mockMvc.perform(post("/api/v1/core/proveedores").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantId", tenantId.toString(), "name", "Servicios Generales"))))
                .andExpect(status().isOk()).andReturn();
        var providerId = objectMapper.readTree(provResult.getResponse().getContentAsString()).get("id").asText();

        var gastoBody = objectMapper.writeValueAsString(Map.of(
                "tenantId", tenantId.toString(),
                "proveedorId", providerId,
                "fecha", "2026-06-10",
                "tipo", "GASTO_OPERATIVO",
                "metodoPago", "TRANSFERENCIA",
                "total", 250.50));

        mockMvc.perform(post("/api/v1/core/facturas").header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gastoBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("GASTO_OPERATIVO"))
                .andExpect(jsonPath("$.total").value(250.50))
                .andExpect(jsonPath("$.status").value("REGISTRADA"))
                .andExpect(jsonPath("$.items.length()").value(0));
    }
}
