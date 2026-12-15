package core_pymes.product.controller;

import core_pymes.common.constant.CorePath;
import core_pymes.product.dto.PresentacionRequest;
import core_pymes.product.dto.PresentacionResponse;
import core_pymes.product.dto.ProductoRequest;
import core_pymes.product.dto.ProductoResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Tag(name = "Productos", description = "Product and presentation management")
@RequestMapping(CorePath.V1_ROUTE + CorePath.CORE_ROUTE + CorePath.PRODUCTOS_ROUTE)
public interface ProductoApi {

    @Operation(summary = "List all products for a tenant")
    @GetMapping
    ResponseEntity<List<ProductoResponse>> findAll(@RequestHeader("X-Tenant-Id") UUID tenantId);

    @Operation(summary = "Search products with optional category filter, name search, and pagination")
    @GetMapping("/search")
    ResponseEntity<Page<ProductoResponse>> search(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String search,
            Pageable pageable);

    @Operation(summary = "Get product by ID")
    @GetMapping("/{id}")
    ResponseEntity<ProductoResponse> findById(@PathVariable UUID id, @RequestHeader("X-Tenant-Id") UUID tenantId);

    @Operation(summary = "Create a product")
    @PostMapping
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<ProductoResponse> create(@RequestHeader("X-Tenant-Id") UUID tenantId, @Valid @RequestBody ProductoRequest request);

    @Operation(summary = "Update a product")
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<ProductoResponse> update(@PathVariable UUID id, @RequestHeader("X-Tenant-Id") UUID tenantId,
                                            @Valid @RequestBody ProductoRequest request);

    @Operation(summary = "Delete a product")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<Void> delete(@PathVariable UUID id, @RequestHeader("X-Tenant-Id") UUID tenantId);

    @Operation(summary = "List presentations for a product")
    @GetMapping("/{id}/presentaciones")
    ResponseEntity<List<PresentacionResponse>> findPresentaciones(@PathVariable UUID id,
                                                                  @RequestHeader("X-Tenant-Id") UUID tenantId);

    @Operation(summary = "Add a presentation to a product")
    @PostMapping("/{id}/presentaciones")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<PresentacionResponse> addPresentacion(@PathVariable UUID id, @RequestHeader("X-Tenant-Id") UUID tenantId,
                                                         @Valid @RequestBody PresentacionRequest request);

    @Operation(summary = "Delete a presentation")
    @DeleteMapping("/presentaciones/{presentacionId}")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<Void> deletePresentacion(@PathVariable UUID presentacionId, @RequestHeader("X-Tenant-Id") UUID tenantId);
}
