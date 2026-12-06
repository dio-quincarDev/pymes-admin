package core_pymes.report.controller;

import core_pymes.common.constant.CorePath;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "Reportes", description = "Monthly report generation and delivery")
@RequestMapping(CorePath.V1_ROUTE + CorePath.CORE_ROUTE + CorePath.REPORTES_ROUTE)
public interface MonthlyReportApi {

    @Operation(summary = "Generate the monthly report for the authenticated tenant only (dryRun validates without sending)")
    @PostMapping("/monthly")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    ResponseEntity<String> monthly(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @RequestParam String period,
            @RequestParam(defaultValue = "true") boolean dryRun);
}
