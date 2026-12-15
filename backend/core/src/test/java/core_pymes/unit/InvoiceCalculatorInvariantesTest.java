package core_pymes.unit;

import core_pymes.common.exception.custom.InvalidInputException;
import core_pymes.invoice.service.InvoiceCalculator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DS-011 (DEXA): las facturas no admiten cantidades, importes y descuentos
 * incompatibles. El calculator es el trust boundary de los importes por item.
 */
@DisplayName("Unit: DS-011 — invariantes de importe por item")
class InvoiceCalculatorInvariantesTest {

    private InvoiceCalculator.CalculatedItem item(BigDecimal cantidad, BigDecimal precio, BigDecimal descuento) {
        return InvoiceCalculator.resolve(new InvoiceCalculator.ResolveRequest(
                cantidad, precio, descuento, null, null, null, null, null, BigDecimal.ONE, 0));
    }

    private InvoiceCalculator.CalculatedItem itemPct(BigDecimal cantidad, BigDecimal precio, BigDecimal pct) {
        return InvoiceCalculator.resolve(new InvoiceCalculator.ResolveRequest(
                cantidad, precio, null, null, null, null, pct, true, BigDecimal.ONE, 0));
    }

    @Test
    @DisplayName("descuento > importe → rechazo (DEXA: 1×100 con descuento 200, total −100)")
    void descuentoMayorQueImporte() {
        assertThatThrownBy(() -> item(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("200")))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("exceder el importe");
    }

    @Test
    @DisplayName("descuento negativo → rechazo")
    void descuentoNegativo() {
        assertThatThrownBy(() -> item(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("-10")))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("negativo");
    }

    @Test
    @DisplayName("cantidad cero o negativa → rechazo")
    void cantidadInvalida() {
        assertThatThrownBy(() -> item(BigDecimal.ZERO, new BigDecimal("100"), null))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("mayor que cero");
        assertThatThrownBy(() -> item(new BigDecimal("-1"), new BigDecimal("100"), null))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("mayor que cero");
    }

    @Test
    @DisplayName("precio unitario negativo → rechazo")
    void precioNegativo() {
        assertThatThrownBy(() -> item(new BigDecimal("1"), new BigDecimal("-100"), null))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("negativo");
    }

    @Test
    @DisplayName("descuento porcentual fuera de 0..100 → rechazo")
    void porcentajeFueraDeRango() {
        assertThatThrownBy(() -> itemPct(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("101")))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("entre 0 y 100");
        assertThatThrownBy(() -> itemPct(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("-1")))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("entre 0 y 100");
    }

    @Test
    @DisplayName("importe sobre el tope DECIMAL(12,2) → rechazo en 400, no overflow de DB")
    void magnitudExcedida() {
        assertThatThrownBy(() -> item(new BigDecimal("1"), new BigDecimal("10000000000"), null))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("máximo admitido");
    }

    @Test
    @DisplayName("descuento igual al importe → válido, subtotal 0")
    void descuentoIgualAImporte() {
        var c = item(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("100"));
        assertThat(c.subtotal()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("porcentaje 100 → válido, subtotal 0")
    void porcentajeCien() {
        var c = itemPct(new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("100"));
        assertThat(c.subtotal()).isEqualByComparingTo("0");
    }
}
