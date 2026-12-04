# Auditoría de aislamiento multi-tenant — Lab 1

**Alcance:** DS-001, DS-002, DS-003, DS-005, DS-007
**HEAD auditado:** `a42b949` (2026-12-04), 88 commits después del commit auditado por DEXA
**Línea base:** auditoría externa DEXA Panamá, análisis estático del commit `759f6d00`
(2026-10-31). Este laboratorio **no descubre** los hallazgos: los reproduce contra el código
actual, mide su estado real y documenta la evidencia dinámica que el informe estático no tenía.

---

## Resumen

| # | Hallazgo | Estado dinámico en HEAD | Severidad |
|---|---|---|---|
| DS-001 | El tenant del body/path sustituye al autenticado | **Confirmado** — lectura y escritura cross-tenant | Crítica |
| DS-002 | El gateway conserva el tenant enviado por el cliente si el JWT no tiene empresa | **Confirmado** — cadena con DS-005 | Crítica |
| DS-003 | La caché se salta la comprobación de pertenencia | **Latente** — la caché está inerte | Alta (si se activa) |
| DS-005 | Suspender/expulsar no corta las sesiones | **Confirmado** — el refresh sigue emitiendo tokens | Alta |
| DS-007 | Cualquier OWNER dispara los reportes de todo el sistema | **Confirmado** — barrido global | Alta |

Cada hallazgo tiene su documento con repro y evidencia en `security/findings/DS-XXX.md`.
Todos los ataques se ejecutan contra el stack real (`docker compose up -d`), con usuarios
sembrados por la API pública de registro (`security/repro/seed.sh`), no por SQL.

---

## El modelo de confianza (y dónde se rompe)

```
cliente
  │  Authorization: Bearer <JWT>
  ▼
gateway :8080        valida firma + blacklist de Redis
  │                  inyecta X-User-Id / X-Tenant-Id / X-User-Role desde los claims
  ▼
core :8082           TenantValidationFilter: compara X-Tenant-Id vs ?tenantId
  │
  ▼
servicio             usa el tenant que le llegue: query param, @PathVariable o body
```

El diseño tiene **tres fuentes de verdad para el tenant** y cada capa confía en una distinta:

1. El **JWT** dice a qué empresa pertenece la sesión.
2. El **gateway** convierte ese claim en un header interno.
3. **Core** acepta además un `tenantId` del request (query, path o body) y solo lo compara
   contra el header — cuando ambos existen.

Los cinco hallazgos son variaciones del mismo error: **el tenant no se deriva de una única
fuente autenticada**. Unos lo sustituyen, otros lo omiten, otros lo ignoran al renovar la sesión.

---

## DS-001 — El tenant del body o del path sustituye al autenticado

`TenantValidationFilter` solo compara header y **query param**. No mira el body ni el
`@PathVariable`, y si falta uno de los dos valores no comprueba nada.

- `GET /core/patrimonio/{tenantId}` toma el tenant del path → A leyó **y creó** el patrimonio
  de B (HTTP 200, `tenantId` de B en la respuesta).
- `POST /core/productos` toma el tenant del body → A creó un producto dentro de B
  (HTTP 200; el listado de B lo muestra).

```bash
./security/repro/lab1-isolation.sh ds001
```

**Por qué el escáner no lo ve:** no hay una línea insegura; hay dos fuentes de verdad y el bug
está en la relación entre filtro, controller y servicio.
**Fix:** derivar el tenant siempre del contexto autenticado y eliminar `tenantId` de DTOs y
parámetros. Detalle en `findings/DS-001.md`.

---

## DS-002 — El gateway conserva el tenant del cliente cuando el JWT no tiene empresa

`addIfNotNull` solo escribe el header si el claim existe. Con un JWT **sin** `tenantId`, el
`X-Tenant-Id` que mandó el cliente sobrevive. Y core, si header y query param coinciden, deja
pasar. El caso se sembró encadenando DS-005: a un usuario C se le revoca la membresía, su refresh
emite un token **sin tenant** (rol `VIEWER`) y ese token lee los datos de B.

```
1) Control: C (tenant C) + header B + ?tenantId=B        HTTP 403   ← el gateway pisa el header
2) Se revoca la membresía de C                            C queda sin empresa
3) refresh de C → claims {"tenantId": null, "role": "VIEWER"}
4) token sin tenant + X-Tenant-Id: B + ?tenantId=B        HTTP 200   ← datos de B
5) token sin tenant + ?tenantId=B (sin header)            HTTP 200   ← el header ni hace falta
```

El paso 5 es el más importante: **el problema de fondo está en core**, que acepta cualquier
`?tenantId` sin comprobar membresía. Arreglar solo el gateway no cierra el hallazgo.

**Mitigación parcial ya presente:** el gateway usa `set()` en vez de `add()`. Eso cierra el caso
"token con tenant A + header B", pero no el caso "token sin tenant".
**Fix:** borrar siempre los headers de identidad entrantes, rechazar requests sin tenant
autenticado y validar membresía en core. Detalle en `findings/DS-002.md`.

---

## DS-003 — La caché se salta la comprobación de pertenencia (latente)

Ocho métodos `findById(id, tenantId)` usan `@Cacheable(key="#id")`: la clave no incluye el tenant
y la comprobación de pertenencia vive dentro del método. Un hit de caché devolvería el DTO de otra
empresa sin ejecutar el check.

**Pero hoy la caché nunca se escribe.** `CacheConfig` — el único `@EnableCaching` del servicio —
está bajo `@ConditionalOnBean(RedisConnectionFactory.class)`, condición que se evalúa antes de la
auto-configuración de Spring Boot. Es siempre falsa: la configuración se salta y las anotaciones
quedan inertes. Evidencia: Redis DB1 vacío tras lecturas que deberían cachear, y el mismo UUID
consultado con otro tenant devuelve 404 (el check sí se ejecuta).

**Por qué importa:** es una vulnerabilidad dormida. El día que alguien "arregle" el condicional
para optimizar, se activan a la vez la fuga de 8 endpoints y la evasión de autorización durante el
TTL. **Fix:** incluir el tenant en todas las claves y corregir el condicional — los dos cambios
son inseparables. Detalle en `findings/DS-003.md`.

---

## DS-005 — Suspender la empresa no corta las sesiones

`shutdown` solo marca `tenant.is_active = false`. No revoca access tokens, refresh tokens ni
membresías. El gateway nunca consulta el estado de la empresa, y `refreshToken()` carga el tenant
**sin comprobar `isActive`**.

```
1) Baseline: B opera con normalidad                        HTTP 200
2) OWNER de B hace shutdown de su empresa                  HTTP 200
3) El MISMO access token sigue operando                    HTTP 200
4) refresh → token nuevo:
   activeTenant en la respuesta: null                      ← parece corregido
   claims: {"tenantId": "<B>", "role": "OWNER"}            ← pero sigue dentro
   GET productos B con el token NUEVO:                     HTTP 200
```

El detalle engañoso: la respuesta del refresh dice `activeTenant: null`, pero el JWT lleva el
tenant de B. Un revisor que solo mire el JSON concluiría que ya no hay empresa.
**Fix:** versión de sesión/permisos por usuario+tenant, revocada al suspender, expulsar o cambiar
rol; el refresh debe rechazar empresas inactivas. Detalle en `findings/DS-005.md`.

---

## DS-007 — Cualquier OWNER dispara los reportes de todo el sistema

`POST /core/reportes/monthly` exige `OWNER` o `ADMIN` pero no recibe el tenant del solicitante.
El scheduler itera `findOwners()`, que devuelve los OWNER de **todas** las empresas activas.

```
POST /core/reportes/monthly?period=2026-11&dryRun=true   (token de A)
→ "Report 2026-11 dryRun ok"   HTTP 200

findOwners():
  01271411-…  owner.a@audit-test.local
  d6ee234d-…  owner.b@audit-test.local
  704bcffc-…  user.c@audit-test.local
```

Tres tenants (C lo crea el repro de DS-002), un solo request de A. Con `dryRun=false` se envían
los reportes de todos los clientes y se consume el período para todos. No se ejecutó a propósito
para no enviar correos reales.
**Por qué el escáner no lo ve:** el endpoint **sí** tiene `@PreAuthorize`; el control existe pero
autoriza el rol, no el alcance. **Fix:** separar "generar mi reporte" (feature de cliente) de
"generar los de todos" (tarea de operación). Detalle en `findings/DS-007.md`.

---

## La cadena completa

Los hallazgos no son independientes. Un atacante sin privilegios puede combinarlos:

```
DS-005  pierde la membresía / suspenden su empresa
   │    pero conserva refresh token
   ▼
DS-002  refresh emite token sin tenantId
   │    el gateway deja pasar el X-Tenant-Id del cliente
   ▼
DS-001  core acepta el tenant del query/path/body
   │
   ▼
        lee y escribe datos de cualquier empresa conociendo su UUID
```

Ningún paso requiere forjar un token ni explotar un bug de memoria. Todo usa endpoints y tokens
legítimos del propio sistema. Esa es la lección central del lab: **la seguridad multi-tenant no
es un chequeo, es una cadena de supuestos que deben coincidir**.

---

## Conceptos que deja el lab

1. **El tenant nunca viene del cliente.** Se deriva del contexto autenticado; si un DTO o un
   path lo aceptan, ya hay una segunda fuente de verdad.
2. **Autorizar el rol no es autorizar el alcance.** `hasAnyRole('OWNER')` dice *quién eres*, no
   *sobre qué empresa*.
3. **Revocar permisos sin revocar sesiones no es revocar.** Un access token corto no salva nada
   si el refresh lo renueva para siempre.
4. **La caché es una capa de autorización** cuando su clave no incluye el tenant.
5. **Los límites de confianza entre servicios importan.** Core confía al 100% en headers que
   nadie firma; el gateway es el único que los valida. Ese es el punto único de fallo.

---

## Pendientes

- **Regresión:** convertir cada repro en un test negativo que falle hoy (`@Disabled("DS-00X")` o
  perfil `security`) para que el fix se pueda verificar.
- **Lab 2:** DS-004, DS-008, DS-009, DS-010, DS-011, DS-030 (abuso de lógica de negocio).
  Incluye verificar si `IdempotencyFilter` está inerte por el mismo patrón de
  `@ConditionalOnBean` que `CacheConfig`.
- **Lab 3:** threat model del usuario sin empresa (flujo DS-002).

---

## Atribución

Hallazgos identificados por **DEXA Panamá** en la auditoría estática del commit `759f6d00`
(2026-10-31). Este documento verifica su vigencia en `a42b949`, aporta reproducción dinámica y
evidencia de runtime, y documenta el estado real de cada control. Los scripts de reproducción
viven en `security/repro/` y son idempotentes contra un stack local.
