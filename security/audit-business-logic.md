# Lab 2 — Lógica de negocio (abuso de flujo y concurrencia)

**Alcance:** DS-004, DS-008, DS-009, DS-010, DS-011, DS-030
**HEAD auditado:** `3f329df` (2026-12-06), sobre la remediación del Lab 1 (`b0a3704`) y el
cierre del DS-031 (filtro de idempotencia inerte).
**Línea base:** auditoría externa DEXA Panamá, análisis estático del commit `759f6d00`
(2026-10-31). Este laboratorio no descubre los hallazgos: verifica su vigencia en el código
actual, los reproduce con tests de integración y cierra los que siguen abiertos, igual que
el Lab 1.

> **Nota de IDs:** DS-031 está duplicado. El DS-031 de este repositorio (filtro de
> idempotencia inerte, hallado en Fase 2 y ya cerrado) y el DS-031 del informe DEXA
> (numeración de factura más allá de cuatro dígitos, severidad Baja, fuera del alcance de
> este lab) son hallazgos distintos. Se deja la colisión por decisión explícita del
> maintainer.

## Resumen

| # | Hallazgo (DEXA) | Severidad | Área | Estado dinámico |
|---|---|---|---|---|
| [DS-004](findings/DS-004.md) | Una invitación verifica un correo distinto al destinatario | Alta | Registro e identidad | Cerrado (2026-12-06) |
| [DS-008](findings/DS-008.md) | La idempotencia se reserva después de ejecutar la operación | Alta | Concurrencia y duplicados | Cerrado (2026-12-08) |
| [DS-009](findings/DS-009.md) | Un pago de préstamo cancela capital sin desembolso equivalente | Alta | Integridad financiera | Cerrado (2026-12-08) |
| [DS-010](findings/DS-010.md) | Pagos válidos concurrentes pierden parte de la reducción del saldo | Alta | Concurrencia financiera | Cerrado (2026-12-08) |
| [DS-011](findings/DS-011.md) | Las facturas admiten cantidades, importes y descuentos incompatibles | Alta | Validación del dominio | Cerrado (2026-12-08) |
| [DS-030](findings/DS-030.md) | Los límites del plan se eluden por invitaciones pendientes y OAuth | Media | Reglas de negocio y planes | Cerrado (2026-12-08), repro concurrente pendiente |

## Cómo se cierra cada uno

Cada hallazgo es un commit con la misma receta del DS-031: test de integración que
reproduce el fallo (rojo), fix, test verde y ficha en `findings/DS-0XX.md` con qué decía
DEXA, la reproducción y el límite que queda. La reproducción de este lab es la suite de
integración (Testcontainers, Redis y PostgreSQL reales), no scripts curl: los hallazgos de
lógica de negocio se prueban mejor como código que como ataques de una línea.

## El hilo común

El Lab 1 cuidaba la frontera entre empresas: quién puede ver qué. Este lab cuida la
frontera interna: qué puede lograr un request legítimo que el sistema no debería permitir —
dinero que no cuadra (DS-009, DS-010, DS-011), duplicados por carrera (DS-008, DS-010),
identidades no verificadas (DS-004) y cupos comerciales eludidos (DS-030). La raíz es la
misma en casi todos: el backend confía en lo que el cliente le manda, en lugar de imponer
invariantes del dominio en el servidor.

## Atribución

Hallazgos identificados por **DEXA Panamá** en la auditoría estática del commit `759f6d00`
(2026-10-31). Este documento verifica su vigencia, aporta reproducción dinámica y
documenta el estado real de cada control. La remediación, los tests de regresión y este
laboratorio son trabajo propio sobre el informe de DEXA.
