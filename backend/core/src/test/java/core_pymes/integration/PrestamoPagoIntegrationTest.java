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
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DS-009 (DEXA): un pago de préstamo no puede cancelar capital sin un
 * desembolso equivalente. El desglose del cliente se valida en el servicio:
 * préstamo ACTIVO, componentes no negativos, monto = capital + interés y
 * capital ≤ saldo. Los rechazos no insertan pagos ni alteran el préstamo.
 */
@AutoConfigureMockMvc
@WithMockUser(roles = "OWNER")
@DisplayName("Integration: DS-009 — pagos de préstamo imponen invariantes de desglose")
class PrestamoPagoIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record Loan(UUID id, UUID tenantId) {}

    private Loan crearPrestamo(double monto) throws Exception {
        var tenantId = UUID.randomUUID();
        MvcResult result = mockMvc.perform(post("/api/v1/core/prestamos")
                        .header("X-Tenant-Id", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "nombre", "Prestamo DS-009",
                                "monto", monto,
                                "fechaInicio", "2026-01-01"))))
                .andExpect(status().isOk())
                .andReturn();
        var id = UUID.fromString(
                objectMapper.readTree(result.getResponse().getContentAsString()).at("/id").asText());
        return new Loan(id, tenantId);
    }

    private Map<String, Object> pagoBody(Number monto, Number capital, Number interes) {
        var body = new HashMap<String, Object>();
        body.put("monto", monto);
        if (capital != null) body.put("capitalPagado", capital);
        if (interes != null) body.put("interesPagado", interes);
        body.put("fechaPago", "2026-02-01");
        return body;
    }

    private ResultActions pagar(Loan loan, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/core/prestamos/" + loan.id() + "/pagos")
                        .header("X-Tenant-Id", loan.tenantId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)));
    }

    private Integer countPagos(Loan loan) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM loan_payments WHERE loan_id = ?", Integer.class, loan.id());
    }

    private BigDecimal saldo(Loan loan) {
        return jdbcTemplate.queryForObject(
                "SELECT remaining_balance FROM loans WHERE id = ?", BigDecimal.class, loan.id());
    }

    private String estado(Loan loan) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM loans WHERE id = ?", String.class, loan.id());
    }

    @Test
    @DisplayName("monto=1 con capital=1000 → 400, sin pago insertado ni saldo alterado")
    void rechazaCapitalSinDesembolsoEquivalente() throws Exception {
        var loan = crearPrestamo(1000);

        pagar(loan, pagoBody(1, 1000, 0))
                .andExpect(status().isBadRequest());

        assertThat(countPagos(loan)).isZero();
        assertThat(saldo(loan)).isEqualByComparingTo("1000");
        assertThat(estado(loan)).isEqualTo("ACTIVO");
    }

    @Test
    @DisplayName("acepta 110 = 100 capital + 10 interés y reduce el capital exactamente 100")
    void aceptaDesgloseValido() throws Exception {
        var loan = crearPrestamo(1000);

        pagar(loan, pagoBody(110, 100, 10))
                .andExpect(status().isOk());

        assertThat(saldo(loan)).isEqualByComparingTo("900");
        Map<String, Object> pago = jdbcTemplate.queryForMap(
                "SELECT principal_paid, interest_paid FROM loan_payments WHERE loan_id = ?",
                loan.id());
        assertThat((BigDecimal) pago.get("principal_paid")).isEqualByComparingTo("100");
        assertThat((BigDecimal) pago.get("interest_paid")).isEqualByComparingTo("10");
    }

    @Test
    @DisplayName("capital negativo → 400 sin insertar")
    void rechazaComponentesNegativos() throws Exception {
        var loan = crearPrestamo(1000);

        pagar(loan, pagoBody(10, -5, 15))
                .andExpect(status().isBadRequest());

        assertThat(countPagos(loan)).isZero();
        assertThat(saldo(loan)).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("pago sobre préstamo PAGADO → 400; sin desglose sigue aplicando todo a capital")
    void rechazaPagoSobrePrestamoPagado() throws Exception {
        var loan = crearPrestamo(1000);

        // La UI actual envía solo monto: derivación capital=monto, interés=0
        pagar(loan, pagoBody(1000, null, null))
                .andExpect(status().isOk());
        assertThat(estado(loan)).isEqualTo("PAGADO");

        pagar(loan, pagoBody(50, null, null))
                .andExpect(status().isBadRequest());

        assertThat(countPagos(loan)).isEqualTo(1);
        assertThat(saldo(loan)).isEqualByComparingTo("0");
    }
}
