# Roadmap

> **Última verificación:** 2026-12-08 · Fuente: `docs/product/features.md`,
> `frontend/pymes/docs/FUTURE.md`, `backend/core/docs/CORE.md`, `docs/GAPS.md`,
> `docs/architecture/ci-cd.md`.
> Aquí vive **todo lo planeado**. Lo implementado está en [Características](features.md).
> Entorno activo: staging (`develop`).

## Q2 2026 — MVP ✅ Implemented

OAuth2 + JWT + RBAC, invitaciones, reset de contraseña, gateway con JWT y Swagger,
dominio core completo (setup, productos, proveedores, facturas con ITBMS, costos,
préstamos, ventas, contabilidad, analítica).

## Q3 2026 — Beta (en curso)

| Ítem | Estado | Fuente |
|------|--------|--------|
| 10-20 negocios piloto, feedback, modelos con datos reales | En curso | `README.md` |
| Reporte mensual al dueño en PDF con envío automático | Implemented | `backend/core/docs/CORE.md` |
| Exportación XLSX del reporte | Planned | `MONTHLY_REPORT_STRATEGY.md` |
| Escaneo de QR en facturas (PWA) | Planned | `README.md` |
| Detección básica de anomalías | Planned | `README.md` |

## Q4 2026 — Lanzamiento

| Ítem | Estado |
|------|--------|
| Rollout Panamá / LATAM | Planned |
| **Activar producción** (`PROD_*`, prefijo `pymes/prod`, verificación de backups) | **Planned** — `cd-prod.yml` configurado, sin entorno en uso. Ver [CI/CD](../architecture/ci-cd.md) y `.github/REFACTOR.md` |
| Integración con Claude API | Planned |
| Certificaciones de seguridad | Planned |

## Pendientes pequeños

- `PUT/PATCH` de onboarding (hoy solo `GET/POST /onboarding`).
- `CategoryPicker.vue` (~40 categorías).
- Edición de configuración del tenant (ida/vuelta completa de `PUT`); la ruta `ConfiguracionPage` ya se eliminó.
- i18n (`es`/`en`); hoy solo el scaffold `en-US` sin usos de `$t`.
- E2E en CI (la suite de Playwright existe en `e2e/` pero no tiene job en `ci.yml`).
- Descuento en factura como porcentaje (hoy monto fijo).
- Precio unitario con factor de conversión desde el frontend.
- Ajuste residual de color (`red→negative`, `amber→warning`).

> `og:image` ya está **implementado** (2026-10-26, `frontend/pymes/index.html`).

`Source: README.md`, `docs/GAPS.md`, `docs/architecture/ci-cd.md`, `e2e/README.md`

## Hardening diferido (aceptado, no bug)

Registrado en `docs/GAPS.md` con estado "Diferido (ponytail)": cache de usuarios
activos, hash de JWT como key Redis, rate limit en `/exchange`, Caffeine para la
blacklist, SSL en DB, password en Redis, logs con límite. Se activan solo si el
load o un incidente lo demanda.

## Ver también

- [Características](features.md) — lo que ya funciona.
- [Arquitectura](../architecture/architecture.md) — decisiones y contexto.
- [CI/CD](../architecture/ci-cd.md) — pipelines, entorno activo y deriva conocida.
- [GAPS](../GAPS.md) — discrepancias documento/código con su estado.
