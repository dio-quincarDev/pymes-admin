package core_pymes.product.dto;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;
import java.util.UUID;

public record ProductoRequest(
        @NotBlank String name,
        String sku,
        String category,
        String baseUnit,
        String imageUrl,
        BigDecimal minQuantity,
        BigDecimal maxQuantity,
        UUID proveedorId
) {}
