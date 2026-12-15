package core_pymes.invoice.dto;

import jakarta.validation.constraints.NotBlank;


public record ProveedorRequest(
        @NotBlank String name,
        String contactName,
        String contactPhone,
        String contactEmail
) {}
