# Frontend — PyMes Admin (PYMEQ)

PWA de gestión financiera para PyMEs: Quasar 2 + Vue 3 + TypeScript, con Capacitor para Android.

`Source: frontend/pymes/package.json`, `frontend/pymes/quasar.config.ts`, `frontend/pymes/index.html`

## Responsibility

**Hace:** UI del negocio (dashboard, productos, facturas, costos, préstamos, ventas, analítica),
flujo de auth/onboarding, PWA offline y design system.

**NO hace:** lógica de negocio ni persistencia; todo pasa por el gateway en `/api/v1`.

Arquitectura: [`docs/architecture/architecture.md`](../../docs/architecture/architecture.md) · [CI/CD](../../docs/architecture/ci-cd.md).

## Stack

| Tecnología | Versión |
|---|---|
| Quasar | ^2.16.0 |
| Vue | ^3.5.22 |
| TypeScript | ^5.9.2 |
| Vite / `@quasar/app-vite` | ^2.1.0 |
| Pinia | ^3.0.1 |
| vue-router | ^5.0.0 (modo `hash`) |
| Vitest | ^4.1.9 |
| Workbox | ^7.4.0 (InjectManifest) |
| Chart.js / driver.js | ^4.5.1 / ^1.8.0 |

Requisitos: Node 20+, npm. Android Studio solo para Capacitor.

## Quick start

```bash
cd frontend/pymes
cp .env.example .env
npm install
npm run dev          # http://localhost:9200
```

Verificar: abrir `http://localhost:9200/#/login`.
Con Docker: `docker compose up -d frontend` (build arg `VITE_API_URL`).

## Configuration

| Variable | Requerida | Propósito | Default |
|---|---|---|---|
| `VITE_API_URL` | Sí | URL del gateway | `http://localhost:8080/api/v1` |

`src/boot/axios.ts` usa `import.meta.env.VITE_API_URL`; `docker-compose.yml` lo inyecta como
build arg. No hay otras variables Vite en uso (el scaffold de `VITE_APP_TITLE` ya no existe).

## Commands

| Comando | Hace |
|---|---|
| `npm run dev` | `quasar dev -m pwa` (`:9200`) |
| `npm run lint` | ESLint sobre `src*/**/*.{ts,js,mjs,cjs,vue}` |
| `npm run format` | Prettier |
| `npm run test` | `vitest run` |
| `npm run test:watch` | Vitest en watch |
| `npm run build` | `quasar build -m pwa` (vue-tsc vía `vite-plugin-checker`; **lint es un comando aparte**) |

CI ejecuta `npm run lint` y `npx quasar build` por separado. Ver [CI/CD](../../docs/architecture/ci-cd.md).

## Structure

```
frontend/pymes/
├── src/
│   ├── boot/            # axios (interceptor 401/403 + refresh + Idempotency-Key), error-handler, i18n
│   ├── components/      # base/ (BaseCard, BaseBadge, BaseSkeleton), landing/, ui/
│   ├── composables/     # useAuthForm, useLogout, useTutorial, useKeyboardShortcuts…
│   ├── design/          # tokens.ts
│   ├── layouts/         # LandingLayout, AuthLayout, MainLayout
│   ├── modules/
│   │   ├── auth/        # login, register, OAuth2, invitaciones, teams
│   │   └── core/        # dashboard, productos, facturas, costos, ventas, prestamos, analítica…
│   ├── router/          # guards + modo hash
│   ├── stores/          # Pinia (token, user, tenant)
│   ├── css/             # quasar.variables.scss, app.scss
│   ├── types/           # BackendError, ApiError, ERROR_CODES
│   └── utils/           # format, errors, invoiceMath, financialGuide
├── src-capacitor/       # Android
├── src-pwa/             # manifest + custom service worker
├── public/icons/        # SVGs + PNGs de marca
├── index.html           # SEO / OG / PWA meta
├── Dockerfile           # node:20 → nginx:alpine-slim
└── quasar.config.ts     # Sass legacy API, extendManifestJson, vite-plugin-checker
```

> `BaseButton.vue` fue eliminado en `f31a561` (0 usos); los botones usan `q-btn`.

## Routing

Modo `hash` (`/#/login`, `/#/dashboard`). Rutas definidas en `src/router/index.ts` con meta
`requiresAuth`. Públicas: `/`, `/login`, `/register`, `/verify`, `/forgot-password`,
`/reset-password`, `/accept-invitation`, `/auth/callback`. Protegida: `/dashboard`.
Si `onboardingCompleted=false`, el guard redirige a `/onboarding` antes del dashboard.

| Ruta | Vista |
|---|---|
| `/dashboard` | Panel principal + KPIs |
| `/dashboard/productos`, `/proveedores`, `/facturas` | CRUD + ITBMS 0/7/10 por ítem |
| `/dashboard/costos` | Gastos fijos, colaboradores, costo/día |
| `/dashboard/prestamos`, `/ventas`, `/patrimonio`, `/accounting` | Gestión y métricas |
| `/dashboard/analisis-gastos` | Analítica (bajo demanda) |
| `/teams` | Miembros y roles (solo OWNER invita/edita) |

## Auth flow

```mermaid
flowchart LR
    R["Router hash<br/>/#/dashboard"] --> PG["Pages / Layouts"]
    PG --> ST["Pinia store<br/>tokens en localStorage"]
    ST --> AX["Axios interceptor<br/>Authorization: Bearer"]
    AX --> GW["Gateway /api/v1"]
    GW --> SW["Service Worker<br/>caché offline"]
    SW --> UI["PWA en el navegador"]
```

`Source: frontend/pymes/src/router/index.ts`, `src/boot/axios.ts`, `src/stores/`

1. Registro → pending token; verificación de correo → auto-login → JWT + refresh.
2. Pinia guarda tokens en `localStorage`; el interceptor añade `Authorization` y renueva con
   refresh rotation en 401 (cola de requests); si falla, limpia sesión y va a `/#/login`.
3. OAuth2 Google: `POST /auth/oauth2/intent` → redirect → callback con `?code=` →
   `POST /auth/exchange` → JWT → `/#/dashboard`.

## Design system

Paleta near-black `#08090D` + bronce `#C8963E`; tipografía Geist / Satoshi / Geist Mono;
tokens CSS con prefijo `pq-` para no chocar con Quasar. Accesibilidad WCAG 2.2: skip links,
`prefers-reduced-motion`, `.focus-ring`, `.visually-hidden`, `aria-label` en controles,
`role="alert"` en el banner offline y `aria-expanded` en el árbol del dashboard.

Detalle: [`docs/strategies/DESIGN_SYSTEM.md`](./docs/strategies/DESIGN_SYSTEM.md).

## SEO y PWA

`index.html` define `lang="es-MX"`, `robots: index, follow`, Open Graph completo con
`og:image` 1200×630 absoluta (`public/og-image.png`), Twitter Card `summary_large_image`,
`viewport-fit=cover` y `theme-color`. **`og:image` está implementado** (2026-10-26).

- Service Worker: InjectManifest, `StaleWhileRevalidate` para `GET /api/v1/core/*`, denylist
  `/^\/oauth2/` y `/^\/login/` para no interceptar OAuth, `workbox:skipWaiting`.
- Logout: `postMessage({type:'CLEAR_API_CACHE'})` al SW (no `caches.delete()` desde el hilo
  principal). Iconos del manifest con `?v=<timestamp>` vía `extendManifestJson`.
- Los SVG/PNG no llevan hash en el nombre: purgar caché de Cloudflare tras cambiarlos
  (ver [`docs/guides/operations-guide.md`](../../docs/guides/operations-guide.md)).
- Guía completa: [`docs/PWA_OFFLINE.md`](./docs/PWA_OFFLINE.md).

## Tutorial guiado

`useTutorial.ts` + `driver.js`: 7 pasos (`inversión → costos → proveedores → productos →
facturas → dashboard → análisis`), anclajes `data-tour`, mini popover on-demand desde `?`
en `MainLayout.vue`, keys `pymeq_tour_seen/active/step` y `pymeq_hint_seen`.

## Analytics

`GET /api/v1/core/analytics` expone **9 motores CTE** (ABC de gastos, precios/tendencias,
márgenes, costo operativo, proyección, alertas, gasto vs ingreso, 3 de proveedores y salud
financiera 0-100). Seis quedan bajo demanda en `q-expansion-item`; el score y las alertas son
vitales en el dashboard. Utils `invoiceMath.ts` replican el desglose del backend; el pie del diálogo y el detalle muestran el recibo `Subtotal + ITBMS − Descuento = Total`.

## Testing

```bash
npm run test        # vitest run (errors, store, composables)
npm run lint        # ESLint
npm run build       # typecheck + build PWA
```

Los conteos se consultan en los reportes de CI. **E2E (Playwright) vive en la raíz del repo**,
no aquí: ver [`e2e/README.md`](../../e2e/README.md). Comando real:
`npx playwright test -c e2e/playwright.config.ts`. El spec `oauth2.spec.ts` es `@manual`
(Google bloquea headless y exige 2FA). **La suite E2E no corre en CI** (Planned).

## Build

```bash
npm run build                                   # salida: dist/pwa/
docker compose build frontend --build-arg VITE_API_URL=https://api.tudominio.com
npx quasar dev -m capacitor -T android --ide    # requiere Android Studio + SDK 33+
```

Ver [`docs/strategies/CAPACITOR_SETUP.md`](./docs/strategies/CAPACITOR_SETUP.md).

## Known issues / status

| Ítem | Estado | Nota |
|---|---|---|
| Edición de configuración del tenant | **Planned** | Backend solo expone `GET` + `POST /onboarding`; la ruta `ConfiguracionPage` se eliminó en la Fase 4c |
| i18n (`es`/`en`, default `es`) | **Planned** | Solo el scaffold `boot/i18n.ts` con `en-US`; 0 usos de `$t`, textos hardcodeados en español |
| Búsqueda global `Ctrl+K` | **Planned** | Placeholder en el helper de shortcuts |
| Campo `MetricasFinancieras` | **Partial** | Nombres alineados en 2026-07-30; revisar `docs/GAPS.md` |
| Color residual (`red`→`negative`, `amber`→`warning`) | **Planned** | 2 líneas, polish bajo |
| `CategoryPicker.vue` (~40 categorías) | **Planned** | Ver `docs/TO_DO.md` |

## Contributing

1. Branch desde `develop`. 2. Cambios. 3. `npm run lint` y `npm run build`. 4. PR a `develop`.

## Docs

- Portal MkDocs (`mkdocs.yml`) · [API contract](../../docs/api/README.md) · [CI/CD](../../docs/architecture/ci-cd.md)
- Propias: [`frontend/pymes/docs/`](./docs/README.md)

**License:** Apache 2.0 — see [`LICENSE`](../../LICENSE). Última verificación: 2026-12-08.
