package core_pymes.gasto.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.LocalDate;

public record GastoRequest(
        @NotNull String categoria,
        String descripcion,
        @NotNull @Positive BigDecimal monto,
        @NotNull LocalDate fecha,
        String metodoPago
) {}
