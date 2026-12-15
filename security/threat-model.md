# Lab 3 — Threat model del stack desplegado

Modelo de amenazas construido y **verificado dinámicamente** contra el stack local
(`docker compose up -d`, código de `develop` `f5e818f`, verificación 14–15 dic 2026).
Cada amenaza (TM-01 a TM-10) se probó en vivo: lo que sigue no es una lista de "posibles"
riesgos, es el comportamiento observado con respuestas HTTP y logs reales.

Método: enumerar actores y límites de confianza, derivar amenazas con STRIDE, y reproducir
cada una con el stack corriendo. El objetivo no es solo clasificar: es decidir qué se acepta,
qué se arregla y qué se documenta como límite conocido.

## Actores

| Actor | Qué tiene | Qué quiere |
|---|---|---|
| Usuario sin empresa | JWT válido sin `tenantId` (recién registrado, membresía inactiva) | Entrar a datos de una empresa ajena |
| Miembro degradado/expulsado | Access token emitido cuando era OWNER | Seguir operando con privilegios viejos |
| Empresa suspendida (shutdown) | Tokens emitidos antes de la suspensión | Seguir leyendo/escribiendo su empresa |
| Atacante en la red interna | Ejecución de código en un contenedor (`grafana`, `db-backup`, ...) | Leer/escribir cualquier empresa sin JWT |
| Atacante externo | Solo 22/80/443 abiertos | DoS al login, bloquear cuentas ajenas |
| Operador / auditor | Acceso al host y a la base | Reconstruir quién hizo qué (no-repudio) |

## Límites de confianza

```
navegador → Cloudflare (TLS) → Caddy → gateway:8080 → [red interna] → core:8082 / auth:8081
                                                       ↘ redis (blacklist + rate limit)
                                                       ↘ postgres (auth, core)
```

- **El gateway es el único validador**: firma de JWT, blacklist, reescritura de headers
  (`X-Tenant-Id`, `X-User-Role`, ...). Borra los headers de identidad que manda el cliente
  (verificado: token A + `X-Tenant-Id` de B → 403 mismatch).
- **Dentro de la red interna no hay autenticación**: core (`SecurityConfig`:
  `anyRequest().permitAll()`) y el `RoleHeaderFilter` confían en los headers tal cual.
  El `TenantValidationFilter` solo exige que `X-Tenant-Id` exista, no que esté firmado.
- **Auth valida su propio JWT** pero su blacklist también falla-open si Redis no está.
- **Frontend** vive en `proxy-caddy-network`, no en la interna; 8081/8082 no se publican.
- Observabilidad: grafana (3001) y VictoriaMetrics (8428, sin auth) viven en la red interna.
  **Fix 2026-12-14**: ya bindean a `127.0.0.1` (antes `0.0.0.0`). El scrape y el datasource
  usan hostname interno (`pymes-victoriametrics:8428`), no el puerto publicado.

## Resumen STRIDE

| # | Amenaza | Categoría STRIDE | Veredicto |
|---|---|---|---|
| TM-01 | Token sin empresa contra rutas core | Elevación de privilegio | **Cerrado** — 403 en todas |
| TM-02 | Rutas auth sin tenant (`/tenants`, `/invitations`, `/users/me`) | Spoofing / info | **Cerrado** — vacío o TNT005 |
| TM-03 | `pendingTenant` viejo / entrar sin `select` | Elevación de privilegio | **Cerrado** — cosmético |
| TM-04 | Access token sobrevive al shutdown del tenant | Elevación (persistente) | **Aceptar**, límite 15 min (DS-005) |
| TM-05 | Cambio de rol no afecta al token vivo | Elevación de privilegio | **Aceptar**, mismo límite que TM-04 |
| TM-06 | Llamada directa a `core:8082` con headers forjados | Spoofing interno | **Aceptar + hardening opcional** — reproducido |
| TM-07 | Gateway punto único de fallo | DoS (disponibilidad) | **Aceptar**, documentado |
| TM-08 | Redis caído: ¿fail-open o fail-closed? | DoS / elevación | **Fail-open en segundos** — fix 2026-12-14 |
| TM-09 | DoS al login / fuerza bruta | DoS | Rate limit correcto — **fix 2026-12-14** (exitosos + clave IP real) |
| TM-10 | No-repudio / audit_log | Repudiation | **Parcial** — negocio sin auditar (IP ya no falsificable, fix 2026-12-14) |

## Detalle y evidencia

### TM-01 — Token sin empresa contra core

Token recién emitido sin `tenantId` (claims `{"tenantId": null, "role": "VIEWER", "plan": "FREE"}`)
contra 6 rutas core (GET/POST productos, facturas, setup, analytics): **403
`{"error":"Missing authenticated tenant","status":403}`** en todas. El gateway borra el header
si el claim es nulo y el `TenantValidationFilter` de core exige `X-Tenant-Id`. Cerrado.

### TM-02 — Rutas de auth sin empresa

`GET /tenants` → 200 con lista **vacía**; `POST /tenants/select` a empresa ajena → 403 TNT005;
`GET /invitations` → 200 vacío; `GET /users/me` → solo perfil propio. Sin fuga. Cerrado.

### TM-03 — `pendingTenant`

`pendingTenant` es solo `{name, slug}` en localStorage para prellenar el registro; **nunca se
envía al servidor** y `clearSession()` lo limpia (2 tests unitarios). Membresía inactiva →
login emite token **sin empresa** (corta al emitir, no en la UI); `select` a membresía
inactiva → 403 TNT005; registro con slug ajeno → 409 TNT003. Lo peor es cosmético: un nombre
viejo prellenado en el formulario. Cerrado.

### TM-04 — Token tras shutdown del tenant

`./security/repro/lab1-isolation.sh ds005`: tras `DELETE /tenants/{B}` (200), el **mismo
access token sigue operando (200)** hasta sus 15 min; el **refresh muere** (401 AUTH004).
Revocación instantánea costaría una consulta a Redis por request en el gateway; aceptado y
documentado como límite de sesión. Si aparece un requisito real, la versión de sesión cierra
TM-04 y TM-05 juntos.

### TM-05 — Rol cambiado, token vivo

C degradado a VIEWER en la base; el token viejo (emitido como OWNER) **crea y borra
proveedores (200/204)**; tras refresh, el token nuevo dice `role: VIEWER` y recibe 403 ROLE003.
Misma raíz que TM-04: el token congela la identidad hasta expirar. Aceptado con el mismo
límite de 15 min.

### TM-06 — Llamada interna con headers forjados **(reproducido)**

Desde cualquier contenedor de `pymes-internal-network` (ej. `grafana`), sin JWT:

| Prueba | Resultado |
|---|---|
| `GET core:8082/.../productos` + `X-Tenant-Id` de B | **200** — lee datos de B |
| Mismo ataque con tenant de A | **200** — cross-tenant |
| `POST /core/proveedores` + `X-User-Role: OWNER` | **200** — crea en B sin token |
| `DELETE` con headers forjados | **204** |
| Sin `X-Tenant-Id` | 403 (el filtro corta) |
| Por el gateway con token A + header de B | 403 mismatch — el gateway manda |

**Precondición**: ejecución de código en un contenedor de la red interna (no es un ataque
directo desde internet). **Decisión**: aceptar la red interna como zona de confianza y
documentarlo. Hardening barato opcional: header secreto gateway→core (`X-Internal-Token`) y
bind de 3001/8428 a `127.0.0.1` — **este último aplicado 2026-12-14** (compose); el header
secreto sigue sin aplicarse (aceptado).

### TM-07 — Gateway, punto único de fallo

- 1 instancia, sin réplicas, sin HA; `restart: on-failure` (una parada **manual** no se
  auto-reinicia, verificado).
- Caída simulada: API 000, el frontend sigue sirviendo 200 pero la app es inservible;
  arranque en frío hasta healthy ~7 s.
- Sin `response-timeout`, CircuitBreaker, Retry ni rate limit en las rutas; el healthcheck
  existe pero Docker no reinicia un contenedor *unhealthy* (no hay autoheal).
- `/actuator/*` del gateway: solo `health,info,prometheus`; en stg Caddy sirve el SPA para
  esas rutas (text/html), no quedan expuestos.
- El restart automático por crash real del JVM quedó **sin verificar** (PID 1 ignora SIGKILL
  desde dentro del namespace).

**Decisión**: aceptar para una PYME en un solo host, documentar SPOF y recuperación manual.

### TM-08 — Redis caído: fail-open en segundos (fix 2026-12-14)

- Redis arriba: token revocado → 401. ✓
- **Hallazgo original**: el gateway dejaba pasar el token revocado (fail-open correcto para
  evitar lockout global), pero solo tras el timeout por defecto de Lettuce (**60 s**, nunca
  configurado), y auth repetía la espera con otro timeout síncrono de 60 s → **cada request
  colgaba ~2 min** y el login moría colgado. Una caída de Redis era una caída total.
- **Fix aplicado**: `spring.data.redis.timeout: 3s` + `connect-timeout: 2s` en gateway y
  auth. La decisión de diseño (fail-open) se conserva; se elimina su precio de latencia.
  Redis sano responde < 1 ms — 3 s son ~1000× el tiempo sano y >10× una pausa de GC.
- **Verificado**: e2e contra el compose reconstruido — token revocado con Redis caído pasa
  en **6.1 s** (antes ~120 s); login falla visible en **3.1 s** (antes colgado >90 s; ahora
  500 del rate limiter, fail-closed aceptado); Redis de vuelta → blacklist persistida y 401.
  Regresión automatizada: `TokenBlacklistFailOpenIntegrationTest` (auth, Testcontainers)
  pausa el contenedor de Redis y afirma fail-open < 10 s — verde 1/1.
- Logout con Redis caído: **200 pero no revoca** (el catch traga el error) — la revocación
  sigue siendo best-effort, aceptado.

### TM-09 — DoS al login / fuerza bruta

Existe rate limit (no lo decía ningún doc): **5 intentos / 15 min**, script Lua atómico,
clave `login:{remoteAddr}:{email}`. Verificado: 3 fallos → 429; y dos defectos:

1. **Los logins exitosos consumían el balde** → 5 logins correctos en 15 min y recibías 429
   con tu contraseña válida (reproducido: 6º login exitoso → 429 AUTH009).
   **Cerrado (2026-12-14)**: el login exitoso ahora resetea su balde (`RateLimitService.delete`,
   best-effort — Redis caído no rompe el login); los fallos siguen contando. Unit:
   `AuthServiceImplTest` verifica delete en éxito y never en fallo. E2E con imagen
   reconstruida: 6 logins exitosos → todos 200.
2. La clave usaba `getRemoteAddr()` e **ignoraba X-Forwarded-For**.
   **Cerrado en prod (2026-12-14)**: `ClientIpResolver` — confía en `CF-Connecting-IP`
   (Cloudflare lo sobreescribe en cada request; en staging todo pasa por CF, así que
   este header siempre gana). E2E: login fallido con `CF-Connecting-IP: 9.9.9.9` → clave
   `rate_limit:login:9.9.9.9:{email}` y audit `9.9.9.9` (antes `172.20.0.1`, la IP del
   gateway). El bloqueo por cuenta ya no es global: la víctima sigue pudiendo loginear
   desde su IP aunque un atacante queme el balde con la suya.
   **Residuales (aceptados)**: (a) quien llegue al origen saltándose Cloudflare puede
   forjar `CF-Connecting-IP` — el origen solo expone 80/443 (que CF frontea) y su IP no
   es pública; el impacto máximo es evadir el rate limit; (b) hallazgo del e2e: sin CF,
   `getRemoteAddr()` **no** es el peer TCP — el `RemoteIpValve` de Tomcat
   (`forward-headers-strategy: native`, proxies internos por defecto) lo reescribe desde
   el XFF, así que local/red-interna un XFF forjado sigue pasando a audit y balde
   (verificado: clave `rate_limit:login:7.7.7.7:...`). Cubierto por la zona de confianza
   interna (TM-05/06); restrinjible con `server.tomcat.remoteip.internal-proxies` si duele.

El DoS de CPU original queda bien cubierto: bcrypt(12) solo se paga con emails válidos y el
rate limit corta a 5 por cuenta. Fix chico: no contar logins exitosos y/o confiar en el XFF
del proxy. **Ambos aplicados 2026-12-14**: exitosos no consumen el balde + `ClientIpResolver`
con `CF-Connecting-IP` (el XFF en sí NO se lee: su primera entrada la controla el cliente).

### TM-10 — No-repudio / audit_log

- Eventos auth auditados con `REQUIRES_NEW` (sobreviven al rollback): LOGIN, LOGIN_FAILED
  (con email y motivo), LOGOUT, REGISTER, ROLE_CHANGE, MEMBER_REMOVED, PASSWORD_RESET,
  TENANT_CREATED. Los fallos pre-login se registran desde V4 (`tenant_id` nullable).
- **La IP era falsificable**: `extractIpAddress` tomaba la **primera** entrada del
  `X-Forwarded-For`, y Cloudflare **añade** la real al final. Verificado: login con
  `X-Forwarded-For: 8.8.8.8` → `audit_log.ip_address = 8.8.8.8`.
  **Cerrado en prod (2026-12-14)**: `extractIpAddress` delega en `ClientIpResolver` —
  `CF-Connecting-IP` (CF lo sobreescribe; en prod siempre está) o fallback. E2E con el
  fix y CF presente: la IP del audit es la que el header reporta; el XFF pierde porque
  el CF header tiene prioridad, no porque se valide la cadena del XFF.
  **Residual (hallazgo del e2e)**: sin CF (local/red interna), el fallback
  `getRemoteAddr()` llega reescrito por el `RemoteIpValve` de Tomcat
  (`forward-headers-strategy: native`) desde el XFF → un XFF forjado desde la red interna
  sigue pasando al audit (verificado: `ip_address = 6.6.6.6`). Aceptado por la zona de
  confianza interna (TM-05/06).
- **El negocio no dejaba rastro**: 0 filas de recursos de negocio; crear/borrar facturas,
  productos, gastos, proveedores no se audita (el audit vive en auth; core no llama). Las
  llamadas forjadas de TM-06 tampoco, por definición.
  **Cerrado en código (2026-12-15)**: `BusinessAuditInterceptor` — todo DELETE 2xx en core
  escribe en `auth.audit_log` (ver observación 5 para el detalle y residuales).
- Latente: `audit_log.tenant_id ... ON DELETE CASCADE` — un borrado físico de empresa se
  llevaría su historial (hoy el shutdown es soft).

**Decisión**: no-repudio parcial cerrado para DELETE (auditoría de negocio, 2026-12-15);
CREATE/UPDATE quedan fuera — el crear deja la fila viva como rastro.

## Observaciones nuevas (sin ficha aún)

1. **Ruta inexistente → 500 ERR999** en auth (`NoResourceFoundException` cae al handler
   genérico) en vez de 404. Sin fuga, ensucia logs y asusta a quien depura.
   **Cerrada (2026-12-14)**: handler `NoResourceFoundException` en auth → 404 RSC001
   (+ test unitario). Core ya lo hacía bien (404 RES404); auth quedó alineado.
2. **Timeout de Redis por defecto (60 s)** — **cerrada (2026-12-14)**: `timeout: 3s` +
   `connect-timeout: 2s` en gateway y auth + regresión Testcontainers. Ver TM-08.
3. **Rate limit del login** (TM-09) — **cerrada (2026-12-14)**: (a) los logins exitosos ya no
   consumen el balde (`RateLimitService.delete` al éxito, best-effort); (b) `ClientIpResolver`
   con `CF-Connecting-IP` — la clave del balde usa la IP real del cliente en prod, no la IP
   compartida del gateway. Unit 175/175 + e2e (ver TM-09).
4. **XFF primera entrada** en audit (TM-10). **Cerrada en prod (2026-12-14)**:
   `ClientIpResolver` (`CF-Connecting-IP`; XFF y X-Real-IP ya no se leen). Residual local:
   el `RemoteIpValve` de Tomcat reescribe `getRemoteAddr()` desde el XFF, así que desde
   la red interna un XFF forjado sigue pasando (zona de confianza, TM-05/06). Ver TM-10.
5. **Core sin auditoría de negocio** (TM-10). **Cerrada (2026-12-15), rojo→verde e2e**:
   `BusinessAuditInterceptor` en core — todo DELETE 2xx deja fila en
   `auth.audit_log` (INSERT cross-schema con `JdbcTemplate`, sin migración: el único
   `${DB_USERNAME}` del compose es dueño de ambos schemas). Quién:
   `X-Tenant-Id`/`X-User-Id` que inyecta el gateway; qué: `BEST_MATCHING_PATTERN` +
   último segmento del path; IP: `CF-Connecting-IP ?: remoteAddr` (misma lección del
   TM-09/10, sin XFF). Best-effort: el catch traga para no romper el response ya
   entregado. Residuales: (a) `user_id` es "el que declaran los headers" — una
   llamada TM-06 forjada con ids **válidos** deja rastro (con el id forjado:
   reconstruible, no autenticable); con ids basura el INSERT muere antes (parse de
   UUID o FK) y no deja fila; (b) CREATE/UPDATE no se auditan — el crear deja la
   fila viva como rastro, este lab pidió "al menos los DELETE". `shortcut:`
   documentado en el código: write cross-schema; revisar si `audit_log` evoluciona
   o si la DB se parte por servicio. **E2E (imagen core reconstruida)**: el mismo repro
   del rojo (factura PAGADA + producto borrados, 204) pasa de **0 a 2 filas DELETE**
   con `resource = /api/v1/core/facturas/{id}` y `/api/v1/core/productos/{id}`
   (el pattern NO llega null a `afterCompletion`), `resource_id` = uuid borrado,
   `user_id`/`tenant_id` del JWT; con `CF-Connecting-IP: 203.0.113.77` la IP anotada
   es esa (sin CF, la del gateway, `172.21.0.9`). Artefactos limpiados.
6. **3001/8428 publicados en `0.0.0.0`** y dentro de la red interna (TM-06).
   **Cerrada (2026-12-14)**: bind a `127.0.0.1` en el compose — verificado con curl desde
   la IP de LAN (000, antes llegaba) y loopback intacto (200). VM sin auth ya no es
   alcanzable desde fuera del host. Cierre parcial de DS-028 (la otra mitad,
   `GRAFANA_PASSWORD`, ya estaba).

## Limitaciones conocidas de este lab

- Verificación **solo local** (`docker compose`, semilla `security/repro/seed.sh`); no se
  ejecutó nada contra staging. El comportamiento de Cloudflare/Caddy se razonó desde
  `docs/strategies/INFRA_STRATEGY.md`, no se probó.
- El restart automático ante un crash real del JVM no se pudo simular (PID 1 ignora SIGKILL
  desde dentro del namespace).
- No se probó el camino Grafana-admin → datasource → core (Grafana no es un proxy HTTP
  arbitrario); el vector TM-06 es "código en un contenedor", no "login de Grafana".
- No se auditaron las 9 CTE analíticas ni el frontend (JS) en este lab.

## Cómo reproducir

Requisitos: Docker, `jq`, `python3`, stack levantado y `.security-env` generado.

```bash
docker compose up -d
./security/repro/seed.sh          # siembra A/B/C; contraseña del lab en .security-env
./security/repro/lab1-isolation.sh ds005   # TM-04 tal cual
```

El resto de las amenazas fueron pruebas puntuales con `curl` contra el stack local (headers
forjados desde un contenedor de la red interna, paradas de redis/gateway, martillo de login).
Los comandos exactos están en este documento; al ser mutaciones de estado, cada una restauró
el lab al terminar (membresía de C, shutdown de B, contadores de rate limit, proveedor de
prueba borrado).

> **Solo entorno local.** Los usuarios son de prueba (`@audit-test.local`). No ejecutar contra
> staging o producción.

## Atribución

Los hallazgos originales del perímetro (DS-001 a DS-011) son de **DEXA Panamá** (auditoría
estática del commit `759f6d00`, 2026-10-31). Este threat model —actores, límites de confianza,
escenarios TM-01 a TM-10— y toda la reproducción dinámica contra el stack real son trabajo
propio sobre la verificación previa (`a42b949`, remediación `b0a3704`, Labs 1–2 en
`f5e818f`).
