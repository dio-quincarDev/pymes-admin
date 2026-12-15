<div align="center" markdown="1">

# Pymeq — Forensic Accounting for Small Business

> Multi-tenant SaaS that turns invoices, costs, sales and loans into a 0-100
> financial health score you can act on. Built for LATAM SMEs.

![Quasar](https://img.shields.io/badge/Quasar-2.16-16B5CA?style=flat-square&logo=quasar&logoColor=white)
![Vue](https://img.shields.io/badge/Vue-3.5-42B883?style=flat-square&logo=vue.js&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.14-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15-336791?style=flat-square&logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?style=flat-square&logo=redis&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-multi--arch-2496ED?style=flat-square&logo=docker&logoColor=white)
![PWA](https://img.shields.io/badge/PWA-enabled-5A0FC8?style=flat-square)
[![Docs](https://img.shields.io/badge/docs-portal-8CA1AF?style=flat-square)](https://dio-quincardev.github.io/pymes-admin/)
![CI](https://github.com/dio-quincarDev/pymes-admin/actions/workflows/ci.yml/badge.svg)
![License](https://img.shields.io/badge/License-Apache_2.0-blue?style=flat-square)

</div>

**Full documentation:** [dio-quincardev.github.io/pymes-admin](https://dio-quincardev.github.io/pymes-admin/) —
user & admin guides, architecture, CI/CD, security (Labs 1–3) and daily reports.

`Source: docker-compose.yml`, `backend/*/pom.xml`, `frontend/pymes/package.json`

---

## Why it helps

- **Clarity in one number:** 9 analytics engines (ABC Pareto, trends, margins, opex, projection, alerts and supplier checks) plus a monthly investment KPI roll up into a Financial Health score 0-100 with plain-language guidance.
- **Tax confidence:** Per-item ITBMS 0/7/10% (Panama DGI), default 0% exempt, HALF_UP rounding and a Sin/Con ITBMS breakdown that matches backend to frontend.
- **No duplicates:** Every invoice POST can carry an `Idempotency-Key` — same key within 6 hours replays the same result. Invoice numbers are locked per tenant.
- **Only your data:** JWT at the gateway plus tenant and role checks; metrics only count `PAGADA` invoices.

`Source: backend/core/src/main/java/core_pymes/analytics/`, `common/config/IdempotencyFilter.java`, `docs/api/openapi-core.json`

## When to be alert

Signals wired in `AnalyticsService`. If you see one, act.

| Signal | What it means | What to do |
|---|---|---|
| `NEGATIVE_OPERATING_MARGIN` | Spending more than you sell | Cut operating costs now |
| `MARGIN_EROSION` | Margin falling for 2 periods | Renegotiate suppliers / price |
| `SUPPLIER_CONCENTRATION >60%` | One supplier owns most spend | Add alternatives |
| `OVER_LEVERAGED >3x` | Debt more than 3x monthly income | Pause new debt |
| `OPEX_CREEP +15% MoM` | Recurring costs jumped | Audit subscriptions |
| `DEAD_INVENTORY >90d` | Product with no sales | Promote or discontinue |
| `PAYBACK >24 months` | Capital + active debt takes too long to recover | Delay capital expense |
| `DAILY_COST >1.2x sales` | A day burned more than it sold | Immediate review |
| `Score <40 / 100` | Composite health is weak | Follow the in-app guide |

---

## How it works

![Arquitectura de PYMEQ](docs/architecture/architecture.svg)

> [Versión Mermaid y detalle de componentes](docs/architecture/architecture.md) · [Flujo de CI/CD](docs/architecture/ci-cd.md)
> `Source: docker-compose.yml`

| Layer | What it does | Port |
|---|---|---|
| Frontend | Quasar 2 PWA (hash routing, offline cache, auto-update) | 9200 |
| Gateway | Spring Cloud Gateway / WebFlux — validates JWT, injects identity headers, aggregates Swagger | 8080 |
| Auth | Spring Boot MVC — OAuth2 Google + JWT refresh rotation + RBAC + email | 8081 |
| Core | Spring Boot MVC — business modules, 62 API operations, idempotency + tenant/role checks | 8082 |
| Data | One PostgreSQL 15 `pymes_db` with schemas `auth` / `core` + Redis 7 (blacklist, permissions, analytics cache) | 5432 / 6379 |

Gateway forwards `/api/v1/auth/**` to Auth and `/api/v1/core/**` to Core. Auth and Core share the
same database instance, each migrating only its own schema (Flyway). Exception: Core writes
business DELETE audits to `auth.audit_log` (TM-10). See
[`docs/strategies/DB_STRATEGY.md`](docs/strategies/DB_STRATEGY.md), the
[API contract](docs/api/README.md) and `AGENTS.md` (reglas para agentes, fuera del portal).

Per service: [`backend/auth/README.md`](backend/auth/README.md) ·
[`backend/gateway-pymes/README.md`](backend/gateway-pymes/README.md) ·
[`backend/core/README.md`](backend/core/README.md) ·
[`frontend/pymes/README.md`](frontend/pymes/README.md)

---

## Infrastructure

`Source: docker-compose.yml`, `.github/workflows/cd-staging.yml`, `infra/monitoring/`, `docs/strategies/INFRA_STRATEGY.md`

- **Entorno activo: staging (`develop`).** Producción está configurada en `cd-prod.yml` pero sin
  entorno en uso — ver [Roadmap](docs/product/roadmap.md) y [CI/CD](docs/architecture/ci-cd.md).
- **Contenedores:** `postgres:15-alpine` (una instancia `pymes_db`, esquemas `auth` y `core`),
  `redis:7-alpine`, los 4 servicios `pymes-auth/core/gateway/frontend`, `db-backup` hacia OCI
  Object Storage y `victoriametrics` + `grafana` (`infra/monitoring/`).
- **Redes:** `proxy-caddy-network` (externa) y `pymes-internal-network`. Los puertos de los
  servicios no se publican al exterior; el borde HTTP/TLS se configura **fuera de este repo**
  (no hay Caddyfile versionado) — ver [INFRA_STRATEGY](docs/strategies/INFRA_STRATEGY.md).
  Monitoreo: Grafana (`:3001`) y VictoriaMetrics (`:8428`) hacen bind a `127.0.0.1` (TM-06).
- **Memoria:** cada backend corre con
  `JAVA_OPTS=-Xmx384m -Xms256m -XX:MaxMetaspaceSize=128m -XX:MaxDirectMemorySize=128m -XX:+ExitOnOutOfMemoryError -XX:+UseG1GC`
  (Core usa `MaxMetaspaceSize=256m`). Healthchecks de 10–15 s definidos en Compose.
- **Entrega:** los CD construyen imágenes `linux/amd64,linux/arm64`. No hay rotación de logs
  configurada en Compose (decisión registrada en `docs/GAPS.md`).
- **Datos:** Flyway independiente por servicio y esquema — `auth` V1–V4, `core` V1–V9. Un solo
  volumen y un solo dump de backup. Ver [DB_STRATEGY](docs/strategies/DB_STRATEGY.md).

---

## CI/CD

`Source: .github/workflows/*.yml` · Página canónica: [CI/CD](docs/architecture/ci-cd.md)

| Branch | What runs | Deploys |
|---|---|---|
| `feature/**` | CI (push only; no PR) | Nothing |
| `develop` | CI + CD Staging | **Staging — entorno activo** |
| `main` | CI + CD Production | **Planned** — workflow configurado, sin entorno en uso |

PRs target `develop`, never `main`. `ci.yml` also runs Semgrep (informativo), Trivy (gate
bloqueante sobre `backend/`) and `mkdocs build --strict`; `docs.yml` publica el portal en
`gh-pages`. `backup-check.yml` verifica cada día el backup de `pymes/stg` en OCI.
Los detalles, los `needs:` de cada job y la deriva conocida están en
[`docs/architecture/ci-cd.md`](docs/architecture/ci-cd.md).

---

## Tests and Quality

`Source: .github/workflows/ci.yml`, `AGENTS.md`, `e2e/README.md`

Separación estricta: Surefire corre los unitarios (`*Test.java`, Mockito, sin Docker) y Failsafe
los de `**/integration/**` (Testcontainers PostgreSQL 15-alpine + Redis 7-alpine). El gateway
solo tiene unitarios. El frontend usa `vitest run`; la suite E2E de Playwright vive en `e2e/` y
**no corre en CI** (su integración es Planned).

Los conteos por suite cambian en cada release: consulta los reportes `surefire-reports` /
`failsafe-reports` que CI publica como artifacts en vez de una cifra escrita aquí.

```bash
cd backend/auth && ./mvnw test -B                                          # unit
cd backend/auth && ./mvnw verify -B -Dspring.profiles.active=integration   # integration (Docker)
cd backend/core && ./mvnw test -B                                          # unit
cd backend/core && ./mvnw verify -B -Dspring.profiles.active=integration   # integration (Docker)
cd backend/gateway-pymes && ./mvnw test -B                                  # unit (no Docker)
cd frontend/pymes && npm run test                                           # vitest
cd frontend/pymes && npm run lint && npm run build                          # lint + build
```

Ver [`docs/strategies/E2E_TESTING_STRATEGY.md`](docs/strategies/E2E_TESTING_STRATEGY.md) y
[`e2e/README.md`](e2e/README.md).

---

## Quick Start

```bash
# Prereqs: Java 21 · Node 20+ · Docker (con plugin compose)

# Frontend
cd frontend/pymes && npm install && npm run dev  # :9200, VITE_API_URL=http://localhost:8080/api/v1

# Auth Service
cd backend/auth && cp .env.example .env && ./mvnw spring-boot:run -Pdev   # :8081

# Gateway
cd backend/gateway-pymes && ./mvnw spring-boot:run -Pdev                  # :8080

# Core Service
cd backend/core && ./mvnw spring-boot:run -Pdev                           # :8082

# Full stack (requiere .env en la raíz y la red externa proxy-caddy-network)
docker compose up -d

# Verify: el frontend responde su healthcheck y el gateway su actuator
curl -s http://localhost:9200/health
curl -s http://localhost:8080/actuator/health
```

`Source: AGENTS.md`, `.env.example` de cada servicio, `docker-compose.yml`.
Perfiles: `dev` por defecto, `stg`, `prod`, `integration`, `test`. `.env` está git-ignored.

---

## Roadmap

> Estado por capacidad en [Características](docs/product/features.md) ·
> Todo lo planeado vive en [Roadmap](docs/product/roadmap.md).

- **MVP — Implemented:** OAuth2 + JWT + RBAC, invitaciones, password reset, gateway con JWT y
  Swagger, dominio core completo (setup, productos, proveedores, facturas con ITBMS, costos,
  préstamos, ventas, contabilidad, analítica).
- **Beta — Partial:** reporte mensual y trimestral en PDF implementado; XLSX, QR en facturas,
  detección de anomalías y **activación de producción** siguen **Planned**.
- **Parcial / Planned:** Facebook OAuth2 (código presente, deshabilitado), Swagger de Core en el
  gateway, `PUT/PATCH` de onboarding, `CategoryPicker.vue`, i18n, E2E en CI.

---

## Structure

```
pymes-admin/
├── docker-compose.yml
├── backend/
│   ├── auth/            # OAuth2 + JWT + RBAC + Email (schema auth)
│   ├── gateway-pymes/   # Spring Cloud Gateway WebFlux
│   └── core/            # Dominio de negocio (schema core)
├── frontend/pymes/      # Quasar 2 PWA
├── e2e/                 # Playwright (manual, no está en CI)
├── security/            # Auditorías DEXA + hallazgos + repro
├── docs/
│   ├── architecture/    # mapa, CI/CD, SVG de arquitectura
│   ├── api/             # contratos OpenAPI generados
│   ├── product/         # features + roadmap
│   ├── guides/          # usuario / admin / operación
│   └── strategies/      # decisiones y bitácoras
├── .github/workflows/   # ci, docs, cd-staging, cd-prod, backup-check
└── infra/monitoring/    # VictoriaMetrics + Grafana
```

## Docs

- **Portal:** [dio-quincardev.github.io/pymes-admin](https://dio-quincardev.github.io/pymes-admin/) — MkDocs Material
  (`mkdocs.yml`, build estricto), auto-publicado en cada push a `develop` / `main`.
- **API contract:** [`docs/api/README.md`](docs/api/README.md) — `openapi-auth.json` / `openapi-core.json`,
  generados del código con SpringDoc.
- **Seguridad:** [`SECURITY.md`](SECURITY.md) — política y hallazgos de los Labs 1–3.

---

**License:** Apache 2.0 — see [LICENSE](LICENSE)
