# Security audit — Pymeq

Auditoría de seguridad sobre mi propio SaaS multi-tenant. El punto de partida es la auditoría
externa **DEXA Panamá** (análisis estático del commit `759f6d00`, 2026-10-31). Este repositorio
verifica qué hallazgos siguen abiertos en el código actual, los reproduce contra el stack real y
documenta la evidencia que un análisis estático no puede dar.

El objetivo no es solo arreglar: es aprender Product Security auditando un sistema que conozco
por dentro y dejar un rastro reproducible de cada hallazgo.

## Estado

| Lab | Entregable | Estado |
|---|---|---|
| 1 — Aislamiento multi-tenant | [`audit-tenant-isolation.md`](audit-tenant-isolation.md) | Cerrado (5 hallazgos) |
| 2 — Lógica de negocio | [`audit-business-logic.md`](audit-business-logic.md) | Cerrado (DS-031, DS-004, DS-008, DS-009, DS-010, DS-011 y DS-030; 0 abiertos) |
| 3 — Threat model | [`threat-model.md`](threat-model.md) | Cerrado (TM-01..TM-10 reproducidos; observaciones: 5 cerradas —TM-09/TM-10 en prod, con residual interno documentado—, 1 pendiente: auditoría de negocio en core) |
| Fase 2 — Escáneres en CI | [`scanners.md`](scanners.md) | Semgrep informativo · Trivy backend bloqueante (deps directas) |

Hallazgos del Lab 1:

| # | Hallazgo | Estado dinámico |
|---|---|---|
| [DS-001](findings/DS-001.md) | El tenant del body/path sustituye al autenticado | Cerrado (2026-12-05) |
| [DS-002](findings/DS-002.md) | El gateway conserva el tenant del cliente si el JWT no tiene empresa | Cerrado (2026-12-05) |
| [DS-003](findings/DS-003.md) | La caché se salta la comprobación de pertenencia | Cerrado (2026-12-05) |
| [DS-005](findings/DS-005.md) | Suspender/expulsar no corta las sesiones | Cerrado (2026-12-05) |
| [DS-007](findings/DS-007.md) | Cualquier OWNER dispara los reportes de todo el sistema | Cerrado (2026-12-05) |

Hallazgos del Lab 2:

| # | Hallazgo | Estado dinámico |
|---|---|---|
| [DS-031](findings/DS-031.md) | El filtro de idempotencia nunca se registró: los POST duplicados pasan | Cerrado con límite (2026-12-06) |
| [DS-004](findings/DS-004.md) | Una invitación verifica un correo distinto al destinatario | Cerrado (2026-12-06) |
| [DS-009](findings/DS-009.md) | Un pago de préstamo cancela capital sin desembolso equivalente | Cerrado (2026-12-08) |
| [DS-010](findings/DS-010.md) | Pagos válidos concurrentes pierden parte de la reducción del saldo | Cerrado (2026-12-08) |
| [DS-011](findings/DS-011.md) | Las facturas admiten cantidades, importes y descuentos incompatibles | Cerrado (2026-12-08) |
| [DS-008](findings/DS-008.md) | La idempotencia se reserva después de ejecutar la operación | Cerrado (2026-12-08) |
| [DS-030](findings/DS-030.md) | Los límites del plan se eluden por invitaciones pendientes y OAuth | Cerrado (2026-12-08), repro rojo→verde 4/4 + aceptación e2e (2026-12-15: 3×200 + 2×TNT007) |
| [DS-012](findings/DS-012.md) | Analítica y PDF aplican dos veces la conversión de presentación | Cerrado (2026-12-14), repro de aceptación e2e verificado (2026-12-15) |

## Cómo reproducir

Requisitos: Docker, `jq`, `python3` y el stack levantado.

```bash
docker compose up -d

# Siembra Empresa A y Empresa B por la API real de registro.
# La contraseña de laboratorio se genera y queda en .security-env (git-ignored).
# Para reutilizar un stack ya sembrado: AUDIT_PASSWORD='...' ./security/repro/seed.sh
./security/repro/seed.sh

# Un hallazgo concreto o todos en orden.
./security/repro/lab1-isolation.sh ds001
./security/repro/lab1-isolation.sh all
```

Los scripts son idempotentes: si los usuarios ya existen hacen login, y restauran el estado que
mutan (B se reactiva tras DS-005, C recupera su membresía tras DS-002). Los access tokens duran
15 minutos; el script de Lab 1 los renueva solo.

> **Solo entorno local.** Los usuarios son de prueba (`@audit-test.local`) y las contraseñas viven
> en los scripts. No ejecutar contra staging o producción. `dryRun=false` en DS-007 envía correos
> reales: no se ejecutó a propósito.

## Estructura

```
security/
├── README.md                    # este índice
├── audit-tenant-isolation.md    # entregable Lab 1
├── audit-business-logic.md      # entregable Lab 2
├── threat-model.md              # entregable Lab 3 (actores, STRIDE, veredictos)
├── scanners.md                  # Semgrep + Trivy en CI (Fase 2)
├── findings/
│   └── DS-XXX.md                # un documento por hallazgo (repro + evidencia + fix)
└── repro/
    ├── seed.sh                  # siembra A y B vía API
    └── lab1-isolation.sh        # ataques: ds001 | ds002 | ds003 | ds005 | ds007 | all
```

Cada `findings/DS-XXX.md` sigue el mismo formato: qué pasa, reproducción con respuesta HTTP real,
por qué un escáner no lo ve, impacto de negocio, fix y criterio de aceptación.

## Atribución

Los hallazgos originales son de **DEXA Panamá** (auditoría estática, commit `759f6d00`). Este
trabajo verifica su vigencia, los reproduce dinámicamente y documenta el estado real de cada
control en `a42b949`. La autoría de la reproducción, los scripts y el análisis de runtime es mía.
