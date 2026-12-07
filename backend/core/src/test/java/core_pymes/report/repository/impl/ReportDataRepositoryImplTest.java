package core_pymes.report.repository.impl;

import core_pymes.report.dto.ReportData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ReportDataRepositoryImpl: ventas sin desglose aparecen como 'Sin método'")
class ReportDataRepositoryImplTest {

    @Test
    @DisplayName("Venta sin desglose: agrega la fila faltante con el monto exacto")
    void agregaSinMetodo() {
        var metodos = List.of(new ReportData.MetodoTotal("Efectivo", new BigDecimal("23452.05")));
        var out = ReportDataRepositoryImpl.conSinMetodo(new BigDecimal("24607.14"), metodos);

        assertThat(out).hasSize(2);
        assertThat(out.get(1).metodo()).isEqualTo("Sin método");
        assertThat(out.get(1).total()).isEqualByComparingTo("1155.09");
    }

    @Test
    @DisplayName("Cuadra exacto: no agrega nada")
    void cuadraExacto() {
        var metodos = List.of(new ReportData.MetodoTotal("Efectivo", new BigDecimal("100.00")));
        assertThat(ReportDataRepositoryImpl.conSinMetodo(new BigDecimal("100.00"), metodos))
                .isSameAs(metodos);
    }

    @Test
    @DisplayName("Desglose mayor que la venta (dato malo): no agrega fila negativa")
    void noAgregaNegativo() {
        var metodos = List.of(new ReportData.MetodoTotal("Efectivo", new BigDecimal("150.00")));
        assertThat(ReportDataRepositoryImpl.conSinMetodo(new BigDecimal("100.00"), metodos))
                .isSameAs(metodos);
    }
}
