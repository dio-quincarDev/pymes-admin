# Core Service — PyMes Admin

Microservicio de negocio: setup/onboarding, productos, facturas con ITBMS, costos, préstamos,
ventas, patrimonio, contabilidad, analítica y reportes PDF.

`Source: backend/core/pom.xml`, `backend/core/src/main/resources/application.yaml`, `docs/api/openapi-core.json`

## Responsibility

**Hace:** persiste el dominio de negocio en el esquema `core`, calcula 9 motores analíticos CTE y
el score de salud financiera, genera reportes mensuales/trimestrales en PDF y aplica
idempotencia, validación de tenant y RBAC sobre las peticiones que llegan del gateway.

**NO hace:** autenticar usuarios (eso es `auth`), validar la firma JWT en el borde (eso es el
`gateway`). Excepción: escribe la auditoría de negocio en `auth.audit_log` (TM-10, ver pipeline).

Arquitectura: [`docs/architecture/architecture.md`](../../docs/architecture/architecture.md) · [CI/CD](../../docs/architecture/ci-cd.md).

## Stack

| Tecnología | Versión | Uso |
|---|---|---|
| Java | 21 | Virtual threads (`spring.threads.virtual.enabled: true`) |
| Spring Boot | 3.5.14 | MVC, Data JPA, Validation, Method Security |
| PostgreSQL | 15 | Esquema `core` + Flyway V1–V9 |
| Redis | 7 | Caché + debounce de recomputo |
| MapStruct | 1.6.3 | Mapeo de DTOs (records) |
| JasperReports | 7.0.7 | Reportes PDF |
| spring-dotenv | — | Carga `.env` en local |
| OpenFeign | — | Declarado (`@EnableFeignClients`) pero **sin ningún `@FeignClient`**: la comunicación real es por eventos y headers del gateway |

## Quick start

```bash
cd backend/core
cp .env.example .env        # rellenar DB_*, REDIS_*, SMTP
./mvnw spring-boot:run -Pdev
```

Requiere PostgreSQL y Redis locales. Verificar: `curl http://localhost:8082/actuator/health`.
Con Docker: `docker compose up -d core-service`.

Perfiles: `dev` (por defecto), `stg`, `prod`. `integration` se activa con
`-Dspring.profiles.active=integration` para los tests con Testcontainers.

## Configuration

| Variable | Propósito | Ejemplo dev |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` / `DB_PASSWORD` | PostgreSQL | `localhost` / `5432` / `pymes_db` / … |
| `REDIS_HOST` / `REDIS_PORT` | Redis | `localhost` / `6379` |
| `AUTH_SERVICE_URL` | URL interna de auth | `http://localhost:8081` |
| `SPRING_MAIL_*` / `MAIL_FROM` | SMTP para reportes | ver `.env.example` |

## Commands

| Comando | Hace |
|---|---|
| `./mvnw test -B` | Unitarios + JPA + report (Surefire, sin Docker para unit) |
| `./mvnw verify -B -Dspring.profiles.active=integration` | `**/integration/**` (Failsafe + Docker) |
| `./mvnw spring-boot:run -Pdev` | Ejecuta en `:8082` |

## Structure

```
backend/core/src/main/java/core_pymes/
├── common/
│   ├── config/      # IdempotencyFilter, TenantValidationFilter, RoleHeaderFilter,
│   │                # SecurityConfig (@EnableMethodSecurity), CacheConfig, EventConfig,
│   │                # BusinessAuditInterceptor + WebMvcConfig (auditoría de DELETEs)
│   ├── constant/    # CorePath
│   ├── exception/   # GlobalExceptionHandler + CodigoError
│   ├── seed/        # SeedDataRunner (industrias + plantillas)
│   └── service/     # RecomputeDebounceService
├── setup/  product/  invoice/  costos/  gasto/  prestamo/  inversion/
├── venta/  accounting/  analytics/  report/
src/main/resources/db/migration/   # V1..V9 (schema core)
```

Cada módulo tiene su propio controller/service/domain/repository. Patrón de controller:
interfaz `XxxApi` + implementación `XxxController`. DTOs como Java records, mapeo con MapStruct.

## Request pipeline

```mermaid
flowchart LR
    H["X-User-* headers del gateway"] --> I["IdempotencyFilter<br/>POST replay 6 h"]
    I --> TN["TenantValidationFilter<br/>X-Tenant-Id vs ?tenantId"]
    TN --> RH["RoleHeaderFilter<br/>X-User-Role → SecurityContext"]
    RH --> BA["BusinessAuditInterceptor<br/>DELETE 2xx → auth.audit_log"]
    BA --> M["Módulos de negocio"]
    M --> DB[("PostgreSQL<br/>schema core")]
    DB --> AN["analytics<br/>9 motores CTE"]
    AN --> AC["accounting<br/>métricas consolidadas"]
    AC --> RE["report<br/>PDF mensual / trimestral"]
```

`Source: backend/core/src/main/java/core_pymes/common/config/IdempotencyFilter.java`,
`TenantValidationFilter.java`, `RoleHeaderFilter.java`, `BusinessAuditInterceptor.java`, `WebMvcConfig.java`

- **35 endpoints WRITE** llevan `@PreAuthorize` (`hasAnyRole('OWNER','ADMIN')` o `hasRole('OWNER')`);
  CONTABLE y VIEWER solo leen.
- `TenantValidationFilter` devuelve 403 si `X-Tenant-Id` difiere del `?tenantId=` de la query.
- `IdempotencyFilter` aplica `Idempotency-Key` en POST con ventana de 6 h (`SET NX`, solo 2xx).
- La numeración de facturas usa `pg_advisory_xact_lock(hashtext(tenantId))` para evitar carreras.
- Eventos `AFTER_COMMIT` marcan `recompute:{metrics|analytics}:{tenantId}:{period}` en Redis;
  un `@Scheduled(fixedDelay=30s)` consolida un recomputo por tipo/tenant/periodo.
- Solo las facturas `PAGADA` alimentan métricas y analítica.
- **Auditoría de negocio** (TM-10): `BusinessAuditInterceptor` escribe en `auth.audit_log` cada
  DELETE exitoso (2xx) con tenant, usuario, recurso e IP de `CF-Connecting-IP`. Best-effort y
  write cross-schema sin migración (`shortcut` documentado en el propio archivo).

## API

Contrato generado desde el código: [`docs/api/openapi-core.json`](../../docs/api/openapi-core.json)
— **34 paths / 62 operaciones**. Todas las rutas pasan por el gateway (`:8080`) con JWT.

| Ámbito | Rutas |
|---|---|
| Setup | `GET /setup/{tenantId}`, `POST /setup/{tenantId}/onboarding`, `GET /setup/preview/{industry}`, `GET /setup/{tenantId}/categories` |
| Productos | `GET,POST /productos`, `GET /productos/search`, `GET,PUT,DELETE /productos/{id}`, presentaciones |
| Proveedores | `GET,POST /proveedores`, `GET,PUT,DELETE /proveedores/{id}` |
| Facturas | `GET,POST /facturas`, `GET,PUT,DELETE /facturas/{id}`, `POST /facturas/{id}/pagar` |
| Costos | `GET /costos/diario`, `GET,POST /costos/collaboradores`, `GET,POST /costos/gastos-fijos`, `GET,PUT /costos/configuracion` |
| Gastos / Préstamos / Ventas / Patrimonio | `GET,POST /gastos`, `/prestamos` (+ `/{id}/pagos`), `/ventas`, `GET,PUT /patrimonio/{tenantId}` |
| Accounting / Analytics | `GET,POST /accounting/{consultar,recalcular}`, `GET,POST /analytics[/{recalcular}]` |
| Reportes | `POST /reportes/monthly`, `POST /reportes/quarterly` (`?period=YYYY-MM&dryRun=true`) |

ITBMS por ítem: `itbmsTasa 0|7|10` (null → 0 exento) e `itbmsMonto` HALF_UP; cabecera con
`subtotalExento` / `subtotalGravado` / `itbmsTotal`.

## Tests and quality

Unitarios con Mockito, JPA con `@DataJpaTest` + Testcontainers, reportes con PDF real e
integración en `**/integration/**` (PostgreSQL 15-alpine + Redis 7-alpine vía
`AbstractIntegrationTest` / `@ServiceConnection`). Los tests de `report/` viven fuera de
`integration/`, por eso corren en la fase `test`. Los conteos se consultan en los reportes de
CI, no en este archivo.

## Security / auth

Confía en los headers internos del gateway; el spec de Core no declara esquema de seguridad
propio. Ver [`docs/api/README.md`](../../docs/api/README.md), [`docs/GAPS.md`](../../docs/GAPS.md),
[`security/audit-tenant-isolation.md`](../../security/audit-tenant-isolation.md) y
[`security/threat-model.md`](../../security/threat-model.md) (TM-10: auditoría de DELETEs).

## Status

**Implemented.** Swagger de Core en el gateway: **Partial** — el gateway solo agrega el spec de
Auth; `/v3/api-docs/core` da 404 (ver [`docs/api/README.md`](../../docs/api/README.md)).
XLSX del reporte y `PUT/PATCH` de onboarding: **Planned** (ver [Roadmap](../../docs/product/roadmap.md)).

## Docs

- [Arquitectura completa](./docs/CORE.md) · [Analítica](./docs/ANALYTICS.md) · [Motor de costos](./docs/COSTOS_ENGINE.md)
- Portal MkDocs (`mkdocs.yml`) · [API contract](../../docs/api/README.md) · [CI/CD](../../docs/architecture/ci-cd.md)

**License:** Apache 2.0 — see [`LICENSE`](../../LICENSE). Última verificación: 2026-12-14.
