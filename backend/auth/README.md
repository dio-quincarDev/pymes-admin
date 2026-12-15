# Auth Service — PyMes Admin

Servicio de identidad y multi-tenancy de la plataforma: autenticación, sesiones, roles y aislamiento por empresa.

`Source: backend/auth/pom.xml`, `backend/auth/src/main/resources/application.yaml`, `docs/api/openapi-auth.json`

## Responsibility

**Hace:** registro con verificación de correo, login local y OAuth2 Google, JWT con rotación de refresh y blacklist en Redis, RBAC de 4 roles, invitaciones, reset de contraseña y envío de correos Thymeleaf.

**NO hace:** lógica de negocio (eso es `core`), validar JWT en el borde (eso es el `gateway`), ni tocar el esquema `core` de PostgreSQL.

Pieza en la arquitectura: [`docs/architecture/architecture.md`](../../docs/architecture/architecture.md) · [CI/CD](../../docs/architecture/ci-cd.md).

## Stack

| Tecnología | Versión | Uso |
|---|---|---|
| Spring Boot | 3.5.14 | MVC, Security, Data JPA, Validation |
| Java | 21 | — |
| PostgreSQL | 15 | Esquema `auth` + Flyway V1–V4 |
| Redis | 7 | Blacklist, permisos, pending-register, rate limit |
| JJWT | 0.12.6 | Firma/validación HS256 |
| MapStruct | 1.6.3 | Mapeo de DTOs |
| Thymeleaf | — | Plantillas de correo |
| Testcontainers | 1.21.4 | PostgreSQL 15-alpine + Redis 7-alpine en IT |

## Quick start

```bash
cd backend/auth
cp .env.example .env        # rellenar valores reales; .env está git-ignored
./mvnw spring-boot:run -Pdev
```

`spring-dotenv` carga `.env` en local. Requiere PostgreSQL y Redis accesibles (o el stack de
`docker compose up -d`). Verificar: `curl http://localhost:8081/actuator/health`.

## Configuration

| Variable | Propósito | Ejemplo dev |
|---|---|---|
| `JWT_SECRET` | Secreto HS256 (mín. 256 bits) | `openssl rand -base64 32` |
| `JWT_ACCESS_EXPIRATION` / `JWT_REFRESH_EXPIRATION` | TTL de tokens (ms) | `3600000` / `86400000` |
| `DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` / `DB_PASSWORD` | PostgreSQL | `localhost` / `5432` / `pymes_db` / … |
| `REDIS_HOST` / `REDIS_PORT` | Redis | `localhost` / `6379` |
| `SPRING_MAIL_HOST` / `SPRING_MAIL_PORT` / `SPRING_MAIL_USERNAME` / `SPRING_MAIL_PASSWORD` / `MAIL_FROM` | SMTP | ver `.env.example` |
| `APP_FRONTEND_URL` | Base de los links de verificación | `http://localhost:9200` |
| `OAUTH2_REDIRECT_URI` | Base del redirect OAuth2 | `http://localhost:8080` |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | OAuth2 Google | placeholders |
| `FACEBOOK_CLIENT_ID` / `FACEBOOK_CLIENT_SECRET` | OAuth2 Facebook (vacío = deshabilitado) | vacío |

Perfiles Maven: `dev` (por defecto), `stg`, `prod`. El perfil `integration` se activa con
`-Dspring.profiles.active=integration` para los tests con Testcontainers.

## Commands

| Comando | Hace |
|---|---|
| `./mvnw test -B` | Unitarios (Surefire, sin Docker) |
| `./mvnw verify -B -Dspring.profiles.active=integration` | Integración (Failsafe + Docker) |
| `./mvnw spring-boot:run -Pdev` | Ejecuta en `:8081` |
| `./mvnw package -Pstg` / `-Pprod` | Empaqueta para staging / producción |

## Structure

```
backend/auth/src/main/java/auth/pymes/
├── common/config/     # SecurityConfig (WHITE_LIST), CORS, OpenAPI
├── controller/        # AuthApi, UserApi, TenantApi, MemberApi, InvitationApi
├── service/impl/      # AuthServiceImpl, JwtServiceImpl, TokenBlacklistService…
├── domain/            # User, Tenant, UserTenant, Invitation, RefreshToken, AuditLog
├── repository/
├── security/          # JwtAuthenticationFilter, OAuth2 success/failure handlers
└── utils/tools/       # ClientIpResolver (CF-Connecting-IP para rate limit y audit_log)
src/main/resources/db/migration/   # V1..V4 (schema auth)
```

## Auth flow

```mermaid
flowchart LR
    R["POST /auth/register"] --> P["temp-register en Redis<br/>TTL 15 min"]
    P --> E["Correo de verificación"]
    E --> V["POST /auth/verify-email"]
    V --> D[("User + Tenant + UserTenant<br/>creación atómica")]
    D --> L["POST /auth/login<br/>rate limit 5/15 min"]
    L --> T["Access JWT + Refresh<br/>hash SHA-256 en DB"]
    T --> RR["Refresh rotation<br/>reuso = revocar familia"]
    RR --> O["Logout<br/>blacklist Redis"]
```

`Source: backend/auth/src/main/java/auth/pymes/service/impl/AuthServiceImpl.java`,
`JwtServiceImpl.java`, `TokenBlacklistService.java`

- **Registro**: el usuario no existe en DB hasta verificar el correo; el pending token vive en Redis.
- **RTR**: cada uso invalida el refresh anterior; `@Lock(PESSIMISTIC_WRITE)` serializa el
  read-check-write y el reuso dispara `deleteByUserId` en transacción `REQUIRES_NEW`.
- **Rate limit**: 5 intentos / 15 min; el login exitoso borra el balde
  (`RateLimitService.delete`, TM-09).
- **IP del cliente**: `ClientIpResolver` prioriza `CF-Connecting-IP` (Cloudflare lo sobreescribe)
  y **no lee** `X-Forwarded-For`; alimenta rate limit y `audit_log` (TM-09/TM-10).
- **Blacklist**: clave `auth:token_blacklist:{jwt}`, TTL = vida restante del token en **ms**,
  `fail-open` si Redis cae con `timeout: 3s` / `connect-timeout: 2s` (TM-08). Logout es global
  (el `jti` no se persiste → se borran todos los refresh).
- **Ruta inexistente**: 404 `RSC001` (no 500 `ERR999`), vía `NoResourceFoundException`.
- **OAuth2 Google**: `POST /auth/oauth2/intent` guarda `{name, slug}` en Redis; el success handler
  hace JIT provisioning y deja los tokens en `oauth:code:{uuid}` (TTL 2 min); el frontend los
  canjea con `POST /auth/exchange` para no exponer el JWT en la URL.
- **Roles**: OWNER > ADMIN > CONTABLE > VIEWER. Solo OWNER edita roles; asignar un segundo OWNER
  está bloqueado. Plan FREE limita a 1 tenant por usuario.
- **Permisos**: caché Redis `auth:permissions:{userId}:{tenantId}` con TTL 5 min e invalidación
  por tenant o global.

## Endpoints

Ruta base `/api/v1`. Contrato completo generado desde el código:
[`docs/api/openapi-auth.json`](../../docs/api/openapi-auth.json) — **23 paths / 25 operaciones**.

| Método | Ruta | Auth | Descripción |
|---|---|---|---|
| POST | `/auth/register` | No | Pending token en Redis |
| POST | `/auth/verify-email` | No | Crea User + Tenant + UserTenant |
| POST | `/auth/resend-verification` | No | Regenera token |
| POST | `/auth/login` | No | Rate-limited + audit log |
| POST | `/auth/logout` | Sí | Invalida refresh tokens del usuario |
| POST | `/auth/refresh` | No | RTR + reuse detection |
| POST | `/auth/forgot-password` | No | Token Redis TTL 15 min |
| POST | `/auth/reset-password` | No | BCrypt + limpieza de token |
| POST | `/auth/exchange` | No | Canjea `code` OAuth2 por JWT |
| POST | `/auth/oauth2/intent` | No | Pre-registro de tenant |
| GET | `/auth/oauth2/intent/{intentId}` | No | Consulta el intent |
| GET | `/users/me` | Sí | Perfil actual |
| GET, POST | `/tenants` | Sí | Listar / crear tenant |
| POST | `/tenants/select` | Sí | Cambio de contexto + nuevo JWT |
| DELETE | `/tenants/{tenantId}` | Sí | Baja (soft delete) del tenant |
| GET | `/tenants/{tenantId}/members` | Sí | Miembros |
| PUT | `/tenants/{tenantId}/members/{userId}/role` | Sí | Cambio de rol jerárquico |
| DELETE | `/tenants/{tenantId}/members/{userId}` | Sí | Desvincular (solo OWNER) |
| GET, POST | `/invitations` | Sí | Listar / crear |
| POST | `/invitations/accept` | Sí | Aceptar (requiere auth) |
| DELETE | `/invitations/{invitationId}` | Sí | Cancelar |
| GET | `/invitations/{token}/info` | No | Preview público |
| POST | `/invitations/{token}/register` | No | Registro vía invitación |

## Tests and quality

Unitarios con Mockito/H2 (`application-test.yaml`), integración con Testcontainers sobre
`AbstractIntegrationTest` (MockMvc, `@MockitoBean` de `EmailService`). Convención `*Test.java` vs
`**/integration/**`; `TestApiPaths` replica las constantes de rutas para no hardcodearlas.
`TESTCONTAINERS_RYUK_DISABLED=true` en CI. Los conteos por suite se consultan en los reportes
`failsafe-reports` / `surefire-reports` publicados por CI, no en este archivo.

Gaps conocidos: sin tests directos de `JwtAuthenticationFilter` (`GlobalExceptionHandlerTest`
ya cubre el handler, incluido el 404 de ruta inexistente); cobertura HTTP parcial de
`GET /tenants` paginado y `selectTenant` E2E.

## Security / auth

Detalle de decisiones y hallazgos cerrados: [`docs/GAPS.md`](../../docs/GAPS.md),
[`security/README.md`](../../security/README.md),
[`security/threat-model.md`](../../security/threat-model.md) (TM-08/09/10) y
[`SECURITY.md`](../../SECURITY.md).

## Status

**Implemented.** Facebook OAuth2: **Partial** — código presente (`FacebookOAuthConfig`,
`CustomOAuth2UserService`) pero deshabilitado hasta obtener credenciales válidas.
MFA / PKCE / Enterprise SSO: **Planned** (ver [Roadmap](../../docs/product/roadmap.md)).

## Docs

- Portal MkDocs (`mkdocs.yml`) · [API contract](../../docs/api/README.md) · [CI/CD](../../docs/architecture/ci-cd.md)
- Estrategias propias: [`backend/auth/docs/`](./docs/README.md)
- Operación: [`docs/guides/operations-guide.md`](../../docs/guides/operations-guide.md)

**License:** Apache 2.0 — see [`LICENSE`](../../LICENSE). Última verificación: 2026-12-14.
