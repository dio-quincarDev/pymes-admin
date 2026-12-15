# API Gateway — PyMes Admin

Spring Cloud Gateway (WebFlux). Punto de entrada único, validador JWT en el edge y enrutador a los microservicios internos.

`Source: backend/gateway-pymes/pom.xml`, `backend/gateway-pymes/src/main/resources/application.yaml`, `docker-compose.yml`

## Responsibility

**Hace:** valida JWT (firma + expiración + blacklist Redis), inyecta headers de identidad,
enruta a `auth` / `core`, mantiene la whitelist de rutas públicas, aplica CORS global y agrega
Swagger UI.

**NO hace:** emitir tokens, persistir datos de negocio ni tocar PostgreSQL. Solo usa Redis para
la blacklist.

Arquitectura: [`docs/architecture/architecture.md`](../../docs/architecture/architecture.md) · [CI/CD](../../docs/architecture/ci-cd.md).

## Stack

| Tecnología | Versión |
|---|---|
| Spring Boot | 3.5.14 |
| Spring Cloud | 2025.0.0 |
| Java | 21 |
| WebFlux / Netty | reactivo |
| ReactiveRedisTemplate | blacklist no bloqueante |
| JJWT | 0.12.6 |
| springdoc-openapi | Swagger UI agregado |

## Quick start

```bash
cd backend/gateway-pymes
cp .env.example .env
./mvnw spring-boot:run -Pdev
```

Verificar: `curl http://localhost:8080/actuator/health`.
Swagger UI: `http://localhost:8080/swagger-ui.html` (en WebFlux `/swagger-ui/index.html` no funciona).

## Configuration

| Variable | Propósito | Ejemplo dev |
|---|---|---|
| `JWT_SECRET` | Misma secret que auth (mín. 256 bits) | placeholder |
| `REDIS_HOST` | Redis para blacklist | `localhost` / `pymes-redis-auth` (Docker) |
| `AUTH_SERVICE_HOST` | Host interno de auth | `localhost` / `pymes-auth-service` |
| `CORE_SERVICE_HOST` | Host interno de core | `localhost` / `pymes-core-service` |
| `CORS_ALLOWED_ORIGINS` | Orígenes permitidos (exactos, no patterns) | `http://localhost:9200` |
| `SERVER_PORT` | Puerto | `8080` |

Perfiles: `dev` (por defecto), `stg`, `prod` (Swagger deshabilitado).

## Commands

| Comando | Hace |
|---|---|
| `./mvnw test -B` | Unitarios + tests de routing con `WebTestClient` / `MockWebServer` (sin Docker) |
| `./mvnw spring-boot:run -Pdev` | Ejecuta en `:8080` |

## Request flow

```mermaid
flowchart LR
    Q["Request externo"] --> RV["RouterValidator<br/>whitelist"]
    RV -->|pública| UP["downstream sin JWT"]
    RV -->|protegida| JW["JwtUtils.getClaims<br/>firma / expiración"]
    JW --> BL["Redis blacklist<br/>token revocado"]
    BL --> IH["X-User-Id / Email / Tenant / Role / Plan"]
    IH --> DS["auth:8081 · core:8082"]
```

`Source: backend/gateway-pymes/src/main/java/dev/dioquincar/gateway_pymes/filter/AuthenticationFilter.java`,
`RouterValidator.java`, `util/JwtUtils.java`

1. `RouterValidator.isSecured(path)` decide si la ruta es pública.
2. Extrae `Authorization: Bearer <token>`; falta de header, prefijo o token → 401.
3. `JwtUtils.getClaims` valida firma y expiración; token malformado → 401.
4. Consulta la blacklist en Redis; revocado → 401.
5. Token válido → inyecta `X-User-Id`, `X-User-Email`, `X-Tenant-Id`, `X-User-Role`, `X-User-Plan`
   (solo si el valor no es nulo; `set()` sobrescribe intentos de falsificación).
6. Los refresh tokens no tienen `role` → se rechazan con `401 Access tokens only`.

## Identity headers

| Header | Tipo | Descripción |
|---|---|---|
| `X-User-Id` | String | ID del usuario autenticado |
| `X-User-Email` | String | Email (subject del JWT) |
| `X-Tenant-Id` | String | Tenant activo |
| `X-User-Role` | String | Rol jerárquico |
| `X-User-Plan` | String | Plan FREE/PRO del tenant activo |

Los microservicios internos deben rechazar tráfico que no provenga del gateway o que intente
suplantar estos headers desde el exterior.

## Routes

| Prefijo | Seguridad | Destino |
|---|---|---|
| `/api/v1/core/**` | JWT + Redis | `core-service:8082` (62 operaciones) |
| `/api/v1/auth/**` | whitelist parcial | `auth-service:8081` |
| `/api/v1/**` (resto) | JWT + Redis | `auth-service:8081` |
| `/oauth2/**`, `/login/**` | pública | `auth-service:8081` |
| `/v3/api-docs/auth`, `/swagger-ui.html` | pública | agregador |

La ruta de Core se define **antes** que la genérica de Auth para que `/api/v1/core/**` no sea
capturada por `Path=/api/v1/**` — ver [`docs/CORE_ROUTE.md`](./docs/CORE_ROUTE.md). Con Spring
Cloud 2025 las props de gateway viven bajo `spring.cloud.gateway.server.webflux.*` (el namespace
corto quedó deprecado). `spring.data.redis.timeout: 3s` / `connect-timeout: 2s` acotan el
fail-open de blacklist cuando Redis cae (TM-08).

Rutas públicas: `/api/v1/auth/{register,login,refresh,verify-email,resend-verification,forgot-password,reset-password,exchange,oauth2/**}`,
`/api/v1/invitations/*/{info,register}`, `/login/**`, `/oauth2/**`, `/v3/api-docs/**`,
`/swagger-ui/**`, `/actuator/**`, `/error`.

## CORS

`globalcors` con `allowed-origins` **exactos** (no `allowed-origin-patterns`, que no matchea con
`allowCredentials(true)`) y `DedupeResponseHeader`. Doble capa: el gateway responde el preflight
OPTIONS y auth-service añade ACAO en las requests reales. Ver
[`docs/DAILY_REPORTS_GATEWAY_SOLUTIONS.md`](./docs/DAILY_REPORTS_GATEWAY_SOLUTIONS.md).

## Swagger UI

| URL | Descripción |
|---|---|
| `http://localhost:8080/swagger-ui.html` | UI (recomendado) |
| `http://localhost:8080/v3/api-docs/auth` | Spec de Auth |
| `http://localhost:8080/v3/api-docs/swagger-config` | Config del dropdown |

**Partial:** el agregador solo incluye Auth; `/v3/api-docs/core` da 404 desde el gateway. El spec
de Core se captura directo del contenedor — ver [`docs/api/README.md`](../../docs/api/README.md).

Para agregar un servicio: definir `springdoc.api-docs.path` en el servicio, añadir la ruta en
`application.yaml` y la entrada en `SwaggerAggregatorConfig.java`.

## Tests and quality

`AuthenticationFilterTest`, `RouterValidatorTest`, `JwtUtilsTest`, `GatewayPymesApplicationTests`,
`GatewayIntegrationTest` (routing, CORS, security headers, actuator con `WebTestClient` +
`MockWebServer`) y `SwaggerAggregatorConfigTest`. No requieren Docker. Los conteos se consultan
en los reportes de CI. Gaps: los tests usan `.block()` en vez de `StepVerifier`; sin tests para
esquemas de auth no-Bearer.

## Security / auth

[`security/audit-tenant-isolation.md`](../../security/audit-tenant-isolation.md) ·
[`security/scanners.md`](../../security/scanners.md) · [`SECURITY.md`](../../SECURITY.md).

## Status

**Implemented** (entorno activo: staging). CORS resuelto: el 403 real venía del perfil Maven
`dev` horneado en auth-service, no del gateway; el perfil se inyecta en runtime con
`SPRING_PROFILES_ACTIVE`.

## Docs

- Portal MkDocs (`mkdocs.yml`) · [API contract](../../docs/api/README.md) · [CI/CD](../../docs/architecture/ci-cd.md)
- Propias: [`backend/gateway-pymes/docs/`](./docs/README.md)

**License:** Apache 2.0 — see [`LICENSE`](../../LICENSE). Última verificación: 2026-12-14.
