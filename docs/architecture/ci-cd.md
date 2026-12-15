# CI/CD

> **Estado:** Implementado (staging) / Planned (producción) · **Última verificación:** 2026-12-08
> **Entorno activo: staging (`develop`).** `cd-prod.yml` está configurado pero sin entorno en uso;
> ver [Roadmap](../product/roadmap.md).
> Esta es la página canónica del flujo: los READMEs y las guías enlazan aquí en vez de repetirlo.

`Source: .github/workflows/ci.yml`, `.github/workflows/docs.yml`,
`.github/workflows/cd-staging.yml`, `.github/workflows/cd-prod.yml`,
`.github/workflows/backup-check.yml`, `docker-compose.yml`

## Jobs de CI

`ci.yml` corre en `push` a `feature/**`, `develop` y `main`, y en **PR solo a `main`/`develop`**.
El filtro `paths` incluye `backend/**`, `frontend/**`, `docker-compose*.yml` y los propios
workflows: un cambio de documentación fuera de esas rutas no dispara CI. Todos los jobs
dependen de `security-check`; los de integración dependen además de su job unitario.

```mermaid
flowchart TD
    T["Triggers<br/>push: feature/**, develop, main<br/>PR: main, develop<br/>paths: backend/**, frontend/**, docker-compose*, workflows"] --> SC["security-check<br/>.env + escáner de secretos"]

    subgraph Seguridad
        SC --> SG["semgrep<br/>informativo (continue-on-error)"]
        SC --> TR["trivy<br/>gate backend bloqueante"]
    end

    subgraph Backend
        SC --> AU["auth unit<br/>./mvnw test -B"] --> AIT["auth integration<br/>verify + Testcontainers"]
        SC --> CU["core unit<br/>./mvnw test -B"] --> CIT["core integration<br/>verify + Testcontainers"]
        SC --> GWB["gateway build<br/>./mvnw test -B"]
    end

    SC --> FEB["frontend build<br/>lint + npx quasar build"]
    SC --> DOC["docs build<br/>mkdocs build --strict"]

    classDef gate fill:#2D3136,stroke:#D4AF37,stroke-width:2px,color:#F8F9FA
    classDef job fill:#1A1D20,stroke:#2D3136,stroke-width:1px,color:#F8F9FA
    class SC,T gate
    class SG,TR,AU,AIT,CU,CIT,GWB,FEB,DOC job
```

`Source: .github/workflows/ci.yml` (jobs y `needs:`)

**No hay job de E2E en CI.** La suite de Playwright vive en `e2e/` y se corre a mano;
su integración es una tarea planificada. Ver [E2E — Playwright](../../e2e/README.md).

## Salida por rama

```mermaid
flowchart LR
    DEV["push develop"] --> CIS["CI success<br/>ci.yml"]
    CIS --> CDS["cd-staging.yml<br/>workflow_run · event push"]
    CDS --> STG[("Staging · ACTIVO<br/>4 imágenes multi-arch + SSH")]

    MAIN["push main"] --> CIP["CI success<br/>ci.yml"]
    CIP --> CDP["cd-prod.yml<br/>configurado, sin entorno activo"]
    CDP -.-> PRD[("Producción · Planned")]

    DOCS["docs.yml<br/>PR: build estricto<br/>push develop/main: gh-pages"] --> PAGES[("GitHub Pages")]
    CRON["backup-check.yml<br/>cron 09:00 UTC"] --> S3[("OCI Object Storage<br/>pymes/stg · backup < 26 h")]

    classDef active fill:#1A1D20,stroke:#D4AF37,stroke-width:2px,color:#F8F9FA
    classDef planned fill:#2D3136,stroke:#6B7280,stroke-width:1px,color:#9CA3AF
    class STG,CDS,PAGES active
    class CDP,PRD planned
```

`Source: .github/workflows/cd-staging.yml`, `.github/workflows/cd-prod.yml`,
`.github/workflows/docs.yml`, `.github/workflows/backup-check.yml`

| Workflow | Disparo | Estado | Qué hace |
|---|---|---|---|
| `ci.yml` | push `feature/**`/`develop`/`main`; PR `main`/`develop` | Implemented | Seguridad + unit/integration + builds + docs estricto. No construye imágenes |
| `cd-staging.yml` | `workflow_run` de CI `success` en `develop` (solo `push`) | **Implementado — entorno activo** | 4 imágenes `linux/amd64,linux/arm64`, push `pymes-*:staging` + `:TAG`, deploy por SSH, `image prune` |
| `cd-prod.yml` | `workflow_run` de CI `success` en `main`, o `workflow_dispatch` | **Planned** — configurado, sin entorno en uso | Equivalente a staging con secretos `PROD_*` y prefijo `pymes/prod` |
| `docs.yml` | PR `main`/`develop`: build estricto; push: publica `gh-pages` | Implemented | `mkdocs build --strict` + `peaceiris/actions-gh-pages`. `paths` incluye `security/**` |
| `backup-check.yml` | cron `0 9 * * *` (04:00 Panamá) + `workflow_dispatch` | Implemented | Verifica en OCI el backup más reciente de `pymes/stg` con menos de 26 h |

> `backup-check.yml` usa `S3_PREFIX=pymes/stg` con el comentario *"cambiar a pymes/prod cuando
> entre producción"*. Los secretos de producción están documentados como placeholders en
> `.github/SECRETS.md` y la réplica de staging sigue sin marcar en `.github/REFACTOR.md`.

## Seguridad en CI

- `security-check`: falla si hay `.env` trackeado; escanea patrones de secretos (warning, no bloquea).
- `semgrep` (`p/java`, `p/security-audit`): informativo, sube SARIF.
- `trivy`: filesystem informativo + **gate bloqueante** sobre `backend/` (HIGH/CRITICAL, deps directas).
- Detalle y criterio de paso a bloqueante: [Escáneres en CI](../../security/scanners.md).

## Deriva conocida (propuesta, sin aplicar)

Cualquier cambio aquí requiere revisión humana antes de push. Dos desajustes detectados:
los READMEs de servicio viven bajo `backend/**` y `frontend/**`, así que un cambio solo de
`.md` **sí** dispara el CI completo; y `SECURITY.md` no está en los `paths` de `docs.yml`,
por lo que editarlo no reconstruye el portal. No se han modificado workflows.

## Ver también

- [Arquitectura](architecture.md) — componentes y flujo de una request.
- [Guía de operación](../guides/operations-guide.md) — comandos en el servidor y runbooks.
- [Características](../product/features.md) y [Roadmap](../product/roadmap.md).
