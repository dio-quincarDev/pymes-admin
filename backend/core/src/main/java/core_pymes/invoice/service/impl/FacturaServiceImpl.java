package core_pymes.invoice.service.impl;

import core_pymes.invoice.domain.EstadoFactura;
import core_pymes.invoice.domain.Factura;
import core_pymes.invoice.domain.ItemFactura;
import core_pymes.invoice.domain.Proveedor;
import core_pymes.costos.domain.Collaborador;
import core_pymes.costos.repository.CollaboradorRepository;
import core_pymes.invoice.dto.*;
import core_pymes.invoice.event.FacturaCreadaEvent;
import core_pymes.invoice.event.FacturaPagadaEvent;
import core_pymes.invoice.mapper.FacturaMapper;
import core_pymes.invoice.repository.FacturaRepository;
import core_pymes.invoice.repository.ProveedorRepository;
import core_pymes.invoice.service.FacturaService;
import core_pymes.invoice.service.InvoiceCalculator;
import core_pymes.common.exception.custom.InvalidInputException;
import core_pymes.common.exception.custom.ResourceNotFoundException;
import core_pymes.common.service.RecomputeDebounceService;
import core_pymes.product.domain.Presentacion;
import core_pymes.product.repository.PresentacionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class FacturaServiceImpl implements FacturaService {

    private final ProveedorRepository proveedorRepository;
    private final CollaboradorRepository collaboradorRepository;
    private final FacturaRepository facturaRepository;
    private final FacturaMapper mapper;
    private final ApplicationEventPublisher eventPublisher;
    private final RecomputeDebounceService recomputeService;
    private final JdbcTemplate jdbc;
    private final PresentacionRepository presentacionRepository;

    // -- Proveedores --

    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "proveedores", key = "#tenantId")
    public List<ProveedorResponse> findAllProveedores(UUID tenantId) {
        return mapper.toProveedorResponseList(proveedorRepository.findByTenantId(tenantId));
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "proveedores", key = "#tenantId + ':' + #id")
    public ProveedorResponse findProveedor(UUID id, UUID tenantId) {
        return mapper.toProveedorResponse(getProveedor(id, tenantId));
    }

    @Override
    @Transactional
    @CacheEvict(cacheNames = "proveedores", allEntries = true)
    public ProveedorResponse createProveedor(UUID tenantId, ProveedorRequest request) {
        var proveedor = Proveedor.builder()
                .tenantId(tenantId)
                .name(request.name())
                .contactName(request.contactName())
                .contactPhone(request.contactPhone())
                .contactEmail(request.contactEmail())
                .build();
        proveedor = proveedorRepository.save(proveedor);
        return mapper.toProveedorResponse(proveedor);
    }

    @Override
    @Transactional
    @CacheEvict(cacheNames = "proveedores", allEntries = true)
    public ProveedorResponse updateProveedor(UUID id, UUID tenantId, ProveedorRequest request) {
        var proveedor = getProveedor(id, tenantId);
        proveedor.setName(request.name());
        proveedor.setContactName(request.contactName());
        proveedor.setContactPhone(request.contactPhone());
        proveedor.setContactEmail(request.contactEmail());
        proveedor = proveedorRepository.save(proveedor);
        return mapper.toProveedorResponse(proveedor);
    }

    @Override
    @Transactional
    @CacheEvict(cacheNames = "proveedores", allEntries = true)
    public void deleteProveedor(UUID id, UUID tenantId) {
        getProveedor(id, tenantId);
        proveedorRepository.deleteById(id);
    }

    // -- Facturas --

    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "facturas", key = "#tenantId")
    public List<FacturaResponse> findAllFacturas(UUID tenantId) {
        return facturaRepository.findByTenantIdAndStatusNotOrderByCreatedAtDesc(tenantId, EstadoFactura.ANULADA).stream()
                .map(f -> mapper.toResponse(f, mapper.toItemResponseList(f.getItems())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "facturas", key = "#tenantId + ':' + #id")
    public FacturaResponse findFactura(UUID id, UUID tenantId) {
        var factura = getFactura(id, tenantId);
        return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
    }

    @Override
    @Transactional
    @Caching(evict = {
        @CacheEvict(cacheNames = "facturas", allEntries = true),
        @CacheEvict(cacheNames = "productos", allEntries = true)
    })
    public FacturaResponse createFactura(UUID tenantId, FacturaRequest request) {
        Proveedor proveedor = null;
        if (request.proveedorId() != null) {
            proveedor = proveedorRepository.findById(request.proveedorId())
                    .orElseThrow(() -> new ResourceNotFoundException("Proveedor not found: " + request.proveedorId()));
        }

        var invoiceNumber = generateInvoiceNumber(tenantId, request.fecha().getYear());

        var factura = Factura.builder()
                .tenantId(tenantId)
                .providerId(request.proveedorId())
                .proveedor(proveedor)
                .invoiceNumber(invoiceNumber)
                .issueDate(request.fecha())
                .type(request.tipo())
                .globalDiscount(request.descuentoGlobal() != null ? request.descuentoGlobal() : BigDecimal.ZERO)
                .paymentMethod(request.metodoPago())
                .category(request.category())
                .status(EstadoFactura.REGISTRADA)
                .total(BigDecimal.ZERO)
                .build();

        if (isGastoSinItems(request)) {
            // ponytail: gasto operativo con monto directo, sin items de producto (ej: servicios, salarios)
            Collaborador colaborador = null;
            if (request.colaboradorId() != null) {
                colaborador = collaboradorRepository.findById(request.colaboradorId())
                        .orElseThrow(() -> new ResourceNotFoundException("Colaborador not found: " + request.colaboradorId()));
                if (!colaborador.getTenantId().equals(tenantId)) {
                    throw new ResourceNotFoundException("Colaborador not found: " + request.colaboradorId());
                }
            }
            factura.setColaboradorId(request.colaboradorId());
            factura.setColaborador(colaborador);
            factura.setSubtotalExento(BigDecimal.ZERO);
            factura.setSubtotalGravado(BigDecimal.ZERO);
            factura.setItbmsTotal(BigDecimal.ZERO);
            // DS-011: gasto sin items exige monto propio; el descuento global se valida en netTotal
            if (request.total() == null || request.total().signum() <= 0) {
                throw new InvalidInputException("Un gasto operativo sin items requiere total mayor que cero");
            }
            factura.setTotal(netTotal(request.total(), request.descuentoGlobal(), true));
            factura = facturaRepository.save(factura);
            eventPublisher.publishEvent(new FacturaCreadaEvent(factura));
            return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
        }

        if (request.items() == null || request.items().isEmpty()) {
            throw new InvalidInputException("Factura debe tener al menos un item");
        }

        var productIds = request.items().stream().map(ItemFacturaRequest::productoId).distinct().toList();
        var inClause = productIds.stream().map(id -> "?").collect(Collectors.joining(","));
        var productNameMap = new HashMap<UUID, String>();
        // ponytail: string concat for IN clause is safe — `inClause` is only `?,?` from validated UUIDs
        jdbc.query(
            "SELECT id, name FROM core.products WHERE id IN (" + inClause + ")",
            (rs, row) -> productNameMap.put(UUID.fromString(rs.getString("id")), rs.getString("name")),
            productIds.toArray());

        // Batch load presentaciones
        var presentacionIds = request.items().stream()
                .map(ItemFacturaRequest::presentacionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, Presentacion> presentacionMap = Collections.emptyMap();
        if (!presentacionIds.isEmpty()) {
            presentacionMap = presentacionRepository.findAllById(presentacionIds).stream()
                    .collect(Collectors.toMap(Presentacion::getId, p -> p));
        }

        BigDecimal subtotalNet = BigDecimal.ZERO;
        BigDecimal itbmsTotal = BigDecimal.ZERO;
        BigDecimal exento = BigDecimal.ZERO;
        BigDecimal gravado = BigDecimal.ZERO;
        for (var itemReq : request.items()) {
            var calc = buildItem(itemReq, productNameMap, presentacionMap, factura, tenantId, request.fecha());
            subtotalNet = subtotalNet.add(calc.subtotal());
            itbmsTotal = itbmsTotal.add(calc.itbmsMonto());
            if (calc.itbmsTasa() == 0) exento = exento.add(calc.subtotal());
            else gravado = gravado.add(calc.subtotal());
        }
        factura.setSubtotalExento(exento);
        factura.setSubtotalGravado(gravado);
        factura.setItbmsTotal(itbmsTotal);
        factura.setTotal(netTotal(subtotalNet.add(itbmsTotal), factura.getGlobalDiscount(), false));
        factura = facturaRepository.save(factura);

        eventPublisher.publishEvent(new FacturaCreadaEvent(factura));
        log.debug("Factura created: {} for tenant {}", factura.getId(), factura.getTenantId());

        return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
    }

    @Override
    @Transactional
    @Caching(evict = {
        @CacheEvict(cacheNames = "facturas", allEntries = true),
        @CacheEvict(cacheNames = "productos", allEntries = true)
    })
    public FacturaResponse updateFactura(UUID id, UUID tenantId, FacturaRequest request) {
        var factura = getFactura(id, tenantId);
        if (factura.getStatus() != EstadoFactura.REGISTRADA) {
            throw new InvalidInputException("Solo facturas en estado REGISTRADA pueden editarse");
        }

        if (isGastoSinItems(request)) {
            // ponytail: gasto operativo con monto directo, sin items de producto
            Collaborador colaborador = null;
            if (request.colaboradorId() != null) {
                colaborador = collaboradorRepository.findById(request.colaboradorId())
                        .orElseThrow(() -> new ResourceNotFoundException("Colaborador not found: " + request.colaboradorId()));
                if (!colaborador.getTenantId().equals(tenantId)) {
                    throw new ResourceNotFoundException("Colaborador not found: " + request.colaboradorId());
                }
            }
            reverseProductStats(factura.getItems(), tenantId, factura.getId());
            factura.getItems().clear();
            factura.setProviderId(request.proveedorId());
            factura.setColaboradorId(request.colaboradorId());
            factura.setColaborador(colaborador);
            factura.setIssueDate(request.fecha());
            factura.setType(request.tipo());
            factura.setGlobalDiscount(request.descuentoGlobal() != null ? request.descuentoGlobal() : BigDecimal.ZERO);
            factura.setPaymentMethod(request.metodoPago());
            factura.setCategory(request.category());
            factura.setSubtotalExento(BigDecimal.ZERO);
            factura.setSubtotalGravado(BigDecimal.ZERO);
            factura.setItbmsTotal(BigDecimal.ZERO);
            // DS-011: gasto sin items exige monto propio; el descuento global se valida en netTotal
            if (request.total() == null || request.total().signum() <= 0) {
                throw new InvalidInputException("Un gasto operativo sin items requiere total mayor que cero");
            }
            factura.setTotal(netTotal(request.total(), request.descuentoGlobal(), true));
            factura = facturaRepository.save(factura);
            return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new InvalidInputException("Factura debe tener al menos un item");
        }
        reverseProductStats(factura.getItems(), tenantId, factura.getId());

        // 2. Clear old items (orphanRemoval=true deletes from DB)
        factura.getItems().clear();

        // 3. Build product name map AND presentacion map for new items
        var productIds = request.items().stream().map(ItemFacturaRequest::productoId).distinct().toList();
        var inClause = productIds.stream().map(p -> "?").collect(Collectors.joining(","));
        var productNameMap = new HashMap<UUID, String>();
        jdbc.query(
            "SELECT id, name FROM core.products WHERE id IN (" + inClause + ")",
            (rs, row) -> productNameMap.put(UUID.fromString(rs.getString("id")), rs.getString("name")),
            productIds.toArray());

        // Batch load presentaciones
        var presentacionIds = request.items().stream()
                .map(ItemFacturaRequest::presentacionId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, Presentacion> presentacionMap = Collections.emptyMap();
        if (!presentacionIds.isEmpty()) {
            presentacionMap = presentacionRepository.findAllById(presentacionIds).stream()
                    .collect(Collectors.toMap(Presentacion::getId, p -> p));
        }

        // 4. Create new items using InvoiceCalculator
        BigDecimal subtotalNet = BigDecimal.ZERO;
        BigDecimal itbmsTotal = BigDecimal.ZERO;
        BigDecimal exento = BigDecimal.ZERO;
        BigDecimal gravado = BigDecimal.ZERO;
        for (var itemReq : request.items()) {
            var calc = buildItem(itemReq, productNameMap, presentacionMap, factura, tenantId, request.fecha());
            subtotalNet = subtotalNet.add(calc.subtotal());
            itbmsTotal = itbmsTotal.add(calc.itbmsMonto());
            if (calc.itbmsTasa() == 0) exento = exento.add(calc.subtotal());
            else gravado = gravado.add(calc.subtotal());
        }

        // 5. Update header
        factura.setProviderId(request.proveedorId());
        factura.setIssueDate(request.fecha());
        factura.setType(request.tipo());
        factura.setGlobalDiscount(request.descuentoGlobal() != null ? request.descuentoGlobal() : BigDecimal.ZERO);
        factura.setPaymentMethod(request.metodoPago());
        factura.setCategory(request.category());
        factura.setSubtotalExento(exento);
        factura.setSubtotalGravado(gravado);
        factura.setItbmsTotal(itbmsTotal);
        factura.setTotal(netTotal(subtotalNet.add(itbmsTotal), factura.getGlobalDiscount(), false));

        factura = facturaRepository.save(factura);
        log.debug("Factura updated: {} for tenant {}", factura.getId(), factura.getTenantId());

        return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
    }

    private InvoiceCalculator.CalculatedItem buildItem(ItemFacturaRequest itemReq,
                                                         Map<UUID, String> productNameMap,
                                                         Map<UUID, Presentacion> presentacionMap,
                                                         Factura factura,
                                                         UUID tenantId,
                                                         java.time.LocalDate fecha) {
        String productoName = productNameMap.get(itemReq.productoId());

        BigDecimal conversionFactor = BigDecimal.ONE;
        UUID presentacionId = null;
        boolean fueSuelto = Boolean.TRUE.equals(itemReq.fueSuelto());
        if (itemReq.presentacionId() != null) {
            var presentacion = presentacionMap.get(itemReq.presentacionId());
            if (presentacion == null) {
                throw new ResourceNotFoundException("Presentacion not found: " + itemReq.presentacionId());
            }
            if (!presentacion.getProducto().getId().equals(itemReq.productoId())) {
                throw new InvalidInputException("Presentacion does not belong to product " + itemReq.productoId());
            }
            conversionFactor = presentacion.getConversion();
            presentacionId = presentacion.getId();
        } else if (!fueSuelto) {
            throw new InvalidInputException("Item sin presentacion debe marcarse como suelto: " + itemReq.productoId());
        }

        var resolveReq = new InvoiceCalculator.ResolveRequest(
                itemReq.cantidad(),
                itemReq.precioUnitario(),
                itemReq.descuento(),
                itemReq.cantidadPresentacion(),
                itemReq.valorPresentacion(),
                itemReq.precioUnitarioInput(),
                itemReq.descuentoInput(),
                itemReq.descuentoEsPorcentaje(),
                conversionFactor,
                itemReq.itbmsTasa()
        );

        var calc = InvoiceCalculator.resolve(resolveReq);

        var item = ItemFactura.builder()
                .factura(factura)
                .productId(itemReq.productoId())
                .productName(productoName)
                .presentacionId(presentacionId)
                .fueSuelto(fueSuelto)
                .conversionFactor(conversionFactor)
                .quantity(calc.quantity())
                .unitPrice(calc.unitPrice())
                .discount(calc.discount())
                .subtotal(calc.subtotal())
                .cantidadPresentacion(calc.cantidadPresentacionOriginal())
                .valorPresentacion(calc.valorPresentacionOriginal())
                .precioUnitarioInput(calc.precioUnitarioInputOriginal())
                .descuentoInput(calc.descuentoInputOriginal())
                .descuentoEsPorcentaje(calc.descuentoEsPorcentajeOriginal())
                .itbmsTasa(calc.itbmsTasa())
                .itbmsMonto(calc.itbmsMonto())
                .build();
        factura.getItems().add(item);

        // Update product expense stats
        jdbc.update("""
            UPDATE core.products SET
                last_unit_price = ?,
                total_investment = total_investment + ?,
                last_purchase_date = ?
            WHERE id = ? AND tenant_id = ?
            """, calc.unitPrice(), calc.subtotal(), fecha,
                itemReq.productoId(), tenantId);

        return calc;
    }

    private void reverseProductStats(List<ItemFactura> oldItems, UUID tenantId, UUID facturaId) {
        if (oldItems.isEmpty()) return;

        var sql = """
            UPDATE core.products SET
                total_investment = total_investment - ?,
                last_unit_price = (
                    SELECT ii.unit_price FROM core.invoice_items ii
                    JOIN core.invoices i ON i.id = ii.invoice_id
                    WHERE ii.product_id = ? AND i.tenant_id = ? AND i.status != 'ANULADA' AND i.id != ?
                    ORDER BY i.issue_date DESC, i.created_at DESC
                    LIMIT 1
                ),
                last_purchase_date = (
                    SELECT i.issue_date FROM core.invoices i
                    JOIN core.invoice_items ii ON ii.invoice_id = i.id
                    WHERE ii.product_id = ? AND i.tenant_id = ? AND i.status != 'ANULADA' AND i.id != ?
                    ORDER BY i.issue_date DESC, i.created_at DESC
                    LIMIT 1
                )
            WHERE id = ? AND tenant_id = ?
            """;
        var batchArgs = new ArrayList<Object[]>();
        for (var item : oldItems) {
            batchArgs.add(new Object[]{
                item.getSubtotal(), item.getProductId(), tenantId, facturaId,
                item.getProductId(), tenantId, facturaId,
                item.getProductId(), tenantId
            });
        }
        jdbc.batchUpdate(sql, batchArgs);
    }

    @Override
    @Transactional
    @CacheEvict(cacheNames = "facturas", allEntries = true)
    public FacturaResponse pagarFactura(UUID id, UUID tenantId) {
        var factura = getFactura(id, tenantId);
        if (factura.getStatus() != EstadoFactura.REGISTRADA) {
            throw new InvalidInputException("Factura already " + factura.getStatus());
        }
        // DS-011: backstop para facturas legacy negativas — la DB no impone CHECKs de importe
        if (factura.getTotal().signum() < 0) {
            throw new InvalidInputException("Factura con total negativo no puede marcarse PAGADA");
        }
        factura.setStatus(EstadoFactura.PAGADA);
        factura = facturaRepository.save(factura);
        eventPublisher.publishEvent(new FacturaPagadaEvent(factura));
        return mapper.toResponse(factura, mapper.toItemResponseList(factura.getItems()));
    }

    @Override
    @Transactional
    @Caching(evict = {
        @CacheEvict(cacheNames = "facturas", allEntries = true),
        @CacheEvict(cacheNames = "productos", allEntries = true)
    })
    // ponytail: delete/anular cubre REGISTRADA|PAGADA via EstadoFactura enum (PAGADA->ANULADA conserva items, REGISTRADA borra)
    public void deleteFactura(UUID id, UUID tenantId) {
        var factura = getFactura(id, tenantId);
        if (factura.getStatus() == EstadoFactura.ANULADA) {
            throw new InvalidInputException("Cannot delete factura in status " + factura.getStatus());
        }
        // ANULADA conserva items para auditoria (sin cascada); REGISTRADA/PAGADA -> ANULADA
        reverseProductStats(factura.getItems(), tenantId, factura.getId());
        if (factura.getStatus() == EstadoFactura.PAGADA) {
            factura.setStatus(EstadoFactura.ANULADA);
            facturaRepository.save(factura);
        } else {
            facturaRepository.delete(factura);
        }
        // anular no publica ningun evento: metricas y analisis seguirian contando la factura
        var periodo = YearMonth.from(factura.getIssueDate().atStartOfDay(ZoneOffset.UTC)).toString();
        recomputeService.markMetricsDirty(tenantId, periodo);
        recomputeService.markAnalyticsDirty(tenantId, periodo);
    }

    // -- helpers --

    private boolean isGastoSinItems(FacturaRequest request) {
        return "GASTO_OPERATIVO".equals(request.tipo())
                && (request.items() == null || request.items().isEmpty());
    }

    // DS-011: descuento global dentro de [0, base] y total final >= 0;
    // el gasto sin items exige ademas un neto > 0
    private BigDecimal netTotal(BigDecimal base, BigDecimal descuentoGlobal, boolean gastoSinItems) {
        BigDecimal d = descuentoGlobal != null ? descuentoGlobal : BigDecimal.ZERO;
        if (d.signum() < 0 || d.compareTo(base) > 0) {
            throw new InvalidInputException("El descuento global debe estar entre 0 y el importe de la factura");
        }
        BigDecimal neto = base.subtract(d);
        if (gastoSinItems && neto.signum() <= 0) {
            throw new InvalidInputException("El total del gasto menos el descuento global debe ser mayor que cero");
        }
        return neto;
    }

    private Proveedor getProveedor(UUID id, UUID tenantId) {
        var proveedor = proveedorRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Proveedor not found: " + id));
        if (!proveedor.getTenantId().equals(tenantId)) {
            throw new ResourceNotFoundException("Proveedor not found: " + id);
        }
        return proveedor;
    }

    private Factura getFactura(UUID id, UUID tenantId) {
        var factura = facturaRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Factura not found: " + id));
        if (!factura.getTenantId().equals(tenantId)) {
            throw new ResourceNotFoundException("Factura not found: " + id);
        }
        return factura;
    }

    private String generateInvoiceNumber(UUID tenantId, int year) {
        // ponytail: global lock por tenant, per-tenant lock si throughput lo pide. Evita MAX+1 carrera sin secuencia nueva.
        // pg_advisory_xact_lock retorna void -> queryForObject(Void.class) falla con PGobject; usar execute con param
        jdbc.execute((java.sql.Connection con) -> {
            try (var ps = con.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
                ps.setString(1, tenantId.toString());
                ps.execute();
            }
            return null;
        });
        var prefix = "F-PROV-" + year + "-";
        var max = facturaRepository.findMaxInvoiceNumber(tenantId, prefix + "%");
        var next = max.map(s -> Integer.parseInt(s.substring(prefix.length())) + 1).orElse(1);
        return prefix + String.format("%04d", next);
    }
}
