package core_pymes.integration;

import core_pymes.common.exception.custom.InvalidInputException;
import core_pymes.prestamo.dto.PagoPrestamoRequest;
import core_pymes.prestamo.dto.PrestamoRequest;
import core_pymes.prestamo.dto.PrestamoResponse;
import core_pymes.prestamo.service.PrestamoService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DS-010 (DEXA): pagos válidos concurrentes no pueden perder parte de la reducción del
 * saldo. registrarPago es read-modify-write del saldo; sin serialización, dos pagos de
 * $100 sobre $1.000 leen ambos 1000 y escriben ambos 900. Nivel servicio (no MockMvc):
 * el SecurityContext de @WithMockUser no viaja a hilos de trabajo.
 */
@DisplayName("Integration: DS-010 — pagos concurrentes no pierden la reducción del saldo")
class PrestamoPagoConcurrenteIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PrestamoService prestamoService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private PrestamoResponse crearPrestamo(String saldo) {
        var tenantId = UUID.randomUUID();
        return prestamoService.create(tenantId, new PrestamoRequest(
                "Prestamo DS-010", null, new BigDecimal(saldo), BigDecimal.ZERO, 12,
                LocalDate.of(2026, 1, 1)));
    }

    private int pagos(UUID loanId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM loan_payments WHERE loan_id = ?", Integer.class, loanId);
    }

    private BigDecimal saldo(UUID loanId) {
        return jdbcTemplate.queryForObject(
                "SELECT remaining_balance FROM loans WHERE id = ?", BigDecimal.class, loanId);
    }

    private void pagar(List<? extends Future<?>> resultados) throws Exception {
        for (var r : resultados) {
            r.get(60, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("dos pagos paralelos de 100 sobre saldo 1000 → saldo 800 y dos filas")
    void dosPagosParalelosNoPierdenReduccion() throws Exception {
        var prestamo = crearPrestamo("1000");
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var resultados = List.of(
                    pool.submit(pagoCallable(prestamo, "100", barrier)),
                    pool.submit(pagoCallable(prestamo, "100", barrier)));
            pagar(resultados);
        } finally {
            pool.shutdownNow();
        }

        assertThat(pagos(prestamo.id())).isEqualTo(2);
        assertThat(saldo(prestamo.id())).isEqualByComparingTo("800");
    }

    @Test
    @DisplayName("dos pagos paralelos de 100 sobre saldo 150 → uno pasa, el otro rechazado por sobrepago")
    void politicaSobrepagoConsistenteBajoConcurrencia() throws Exception {
        var prestamo = crearPrestamo("150");
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var resultados = List.of(
                    pool.submit(pagoCallable(prestamo, "100", barrier)),
                    pool.submit(pagoCallable(prestamo, "100", barrier)));

            int exitos = 0;
            int rechazos = 0;
            for (var r : resultados) {
                try {
                    r.get(60, TimeUnit.SECONDS);
                    exitos++;
                } catch (ExecutionException e) {
                    rechazos++;
                    // DS-009: capital (100) ya no cabe en el saldo que dejó el primer pago
                    assertThat(e.getCause()).isInstanceOf(InvalidInputException.class);
                }
            }
            assertThat(exitos).isEqualTo(1);
            assertThat(rechazos).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(pagos(prestamo.id())).isEqualTo(1);
        assertThat(saldo(prestamo.id())).isEqualByComparingTo("50");
    }

    private java.util.concurrent.Callable<Void> pagoCallable(PrestamoResponse prestamo, String monto,
                                                             CyclicBarrier barrier) {
        return () -> {
            barrier.await();
            prestamoService.registrarPago(prestamo.id(), prestamo.tenantId(),
                    new PagoPrestamoRequest(new BigDecimal(monto), null, null,
                            LocalDate.of(2026, 2, 1), null));
            return null;
        };
    }
}
