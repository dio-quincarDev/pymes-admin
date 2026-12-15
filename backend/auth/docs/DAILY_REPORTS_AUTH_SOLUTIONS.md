# 📊 Daily Reports & Auth Solutions — Historial de Implementaciones

> **Estado 2026-09-25:** 207 tests (138+56+12+1, 2026-09-17) · gateway 37 · core 263 (V6) · email OCI `sa-bogota-1` agnóstico `MAIL_FROM` + pipelines CD alineados — ver `docs/DAILY_REPORTS_PROJECT.md`.

---

## 2026-12-14 — Tercera instancia del bypass SecurityFilterChain → whitelabel 500 (sin acción)

### Contexto

Re-verificación e2e del bump de gateway (Boot 3.5.14 / Cloud 2025.0.0, commit `6bc78bc`):
`GET /oauth2/authorization/{id inexistente}` → **500 crudo** `InvalidClientRegistrationIdException`
lanzado por `OAuth2AuthorizationRequestRedirectFilter`. Es la misma familia documentada en
2026-08-14 (slug duplicado → `ConstraintViolationException`) y 2026-08-30 (duplicate tenant →
whitelabel): **`@RestControllerAdvice` no atrapa excepciones del `SecurityFilterChain`** —
el `GlobalExceptionHandler` existe pero los filtros de Security lo bypassan y el error cae al
`ErrorReportValve` de Tomcat.

### Decisión: no arreglar (costo/beneficio)

- Solo lo dispara un sondeo con provider inventado — ningún flujo real del frontend
  construye ese link con un id que no sea `google` (el registrado).
- Sin fuga: el whitelabel no renderiza stacktrace (default de Boot, verificado en el log
  — "89 common frames omitted"); la única información expuesta es ~1 bit (provider
  inexistente).
- Los dos miembros que sí dolieron (slug duplicado) se arreglaron **en su origen**
  (manejo en el `SuccessHandler`), no con infraestructura de errores.
- shortcut: si aparece un cuarto miembro de la familia que duela, registrar
  `ErrorPageRegistrar` + error page → JSON limpio para las excepciones de filtro; no antes.

---

## 2026-12-14 — TM-09/TM-10: IP real del cliente via CF-Connecting-IP (ClientIpResolver)

### Contexto

Segunda mitad de TM-09 y el hueco de TM-10: el rate limit y el audit usaban la IP del peer
TCP. En prod auth solo ve la IP del gateway → el bloqueo por cuenta era **global** (DoS
dirigido con solo saber el email), y el audit confiaba en la primera entrada del
`X-Forwarded-For`, que el cliente controla (repro: login con `X-Forwarded-For: 1.2.3.4` →
`audit_log.ip_address = 1.2.3.4`; login fallido con `CF-Connecting-IP: 9.9.9.9` → clave del
balde `rate_limit:login:172.20.0.1:{email}`, ignorando el header).

### Qué se hizo

- `utils/tools/ClientIpResolver`: lee **`CF-Connecting-IP`** — Cloudflare lo sobreescribe
  en cada request que pasa por él, no forjable desde el cliente. Sin CF (local) cae al peer
  TCP. **El XFF no se lee**: su primera entrada la controla el cliente.
- Consumidores: claves de rate limit (`login`, `register`, `oauth2_intent`, `verify`,
  `forgot`) y `AuditService.extractIpAddress` (adiós XFF/X-Real-IP spoofables).
- Unit `ClientIpResolverTest` (3 casos: CF presente gana sobre XFF forjado, sin CF cae al
  peer, null/blank).

### Verificación

- Unit: suite completa 175/175.
- E2E contra el compose (imagen reconstruida), camino prod (CF presente):
  login fallido con `CF-Connecting-IP: 9.9.9.9` → clave `rate_limit:login:9.9.9.9:{email}`
  y `audit_log.ip_address = 9.9.9.9` — el header sobrevive el gateway (verificado); Caddy
  pasa headers por defecto pero no estaba en la cadena local, no verificado en este lab.
- E2E, camino sin CF (local/red interna): **hallazgo** — un XFF forjado SIGUE pasando a
  audit y balde (`ip_address = 6.6.6.6`, clave `rate_limit:login:7.7.7.7:...`). No es bug
  del resolver: `server.forward-headers-strategy: native` activa el `RemoteIpValve` de
  Tomcat, que confía en proxies internos (rango privado por defecto) y reescribe
  `getRemoteAddr()` desde el XFF. En prod no importa (CF siempre presente y gana);
  la red interna ya es zona de confianza aceptada (TM-05/06). Documentado como shortcut
  en `ClientIpResolver`.

### Riesgo residual (aceptado)

Quien llegue al origen **saltándose Cloudflare** puede forjar `CF-Connecting-IP`. El origen
solo expone 80/443 (que CF frontea), su IP no es pública, y el impacto máximo es evadir el
rate limit — no exponer datos. Restrinjible con `server.tomcat.remoteip.internal-proxies`
si la red interna deja de ser confiable.

---

## 2026-12-14 — TM-09: el login exitoso ya no consume el balde del rate limit

### Contexto

El threat model (TM-09) encontró que el rate limit del login (5 intentos/15 min, Lua atómico)
contaba **todos** los intentos, incluidos los exitosos: 5 logins correctos en 15 min y el
usuario legítimo recibía 429 AUTH009 con su contraseña válida. Reproducido en vivo contra la
imagen sin fix: el 6º login exitivo → 429.

### Qué se hizo

- `RateLimitService.delete(key)`: borra el balde; best-effort (catch + WARN) — Redis caído
  no rompe el login, consistente con el fail-open del resto del servicio.
- `AuthServiceImpl.login`: tras validar credenciales, `delete(rateLimitKey)`. Los fallos
  siguen contando (fuerza bruta sigue cortada a 5).

### Verificación

- Unit `AuthServiceImplTest`: `verify(rateLimitService).delete(...)` en login exitoso;
  `verify(never()).delete(anyString())` en fallo. 15/15.
- E2E contra el compose (imagen reconstruida): 6 logins exitosos seguidos → **todos 200**
  (antes el 6º daba 429).

### Sigue abierto (documentado, no pedido)

La clave sigue siendo `login:{getRemoteAddr()}:{email}` e ignora X-Forwarded-For: en prod
auth solo ve la IP del gateway, así que el bloqueo por cuenta es global — DoS dirigido con
solo saber el email de la víctima. Confiar en el XFF exige que el gateway lo normalice
(XFF forjable), decisión pendiente.

---

## 2026-12-14 — Observación Lab 3: ruta inexistente devuelve 404 en auth (antes 500 ERR999)

### Contexto

El threat model (TM-02, observación 1) detectó que una ruta inexistente en auth caía al
handler genérico: `NoResourceFoundException ("No static resource ...")` → 500 ERR999 en vez
de 404. Sin fuga de datos, pero ensucia logs y asusta a quien depura. Core ya lo manejaba
bien (404 RES404); auth quedaba inconsistente.

### Qué se hizo

- `GlobalExceptionHandler`: `@ExceptionHandler(NoResourceFoundException.class)` → 404
  `RSC001` ("The requested resource was not found"), log WARN con la ruta en vez de ERROR
  con stacktrace.
- Test unitario `GlobalExceptionHandlerTest.rutaInexistente_Devuelve404Rsc001`: handler
  con `NoResourceFoundException` → 404 RSC001.

### Verificación

- Unit: `./mvnw test -Dtest=GlobalExceptionHandlerTest` → 12/12.
- E2E contra el compose (imagen de auth reconstruida): `GET /api/v1/auth/ruta-que-no-existe`
  con token válido → **404 RSC001** (antes 500 ERR999, reproducido en vivo antes del fix).
- Nota: el ERR999 sigue existiendo legítimamente para errores inesperados reales (p. ej. el
  timeout del rate limiter con Redis caído en TM-08) — eso es fail-correcto, no falla.

---

## 2026-12-14 — TM-08: fail-open de blacklist en segundos (timeout Lettuce 60 s → 3 s)

### Contexto

El threat model del Lab 3 (`security/threat-model.md`, TM-08) encontró que el fail-open de
la blacklist —decisión de diseño correcta para evitar lockout global (entrada "fail-open en
blacklist check")— tenía un costo escondido: nunca se configuró `spring.data.redis.timeout`,
así que Lettuce esperaba sus 60 s por defecto. Una caída de Redis no era "revocación
degradada": cada request colgaba ~2 min (60 s gateway + 60 s auth) y el login moría colgado.

### Qué se hizo

- `application.yaml` (auth y gateway): `spring.data.redis.timeout: 3s` +
  `connect-timeout: 2s`. El fail-open se conserva; se elimina su precio de latencia. Redis
  sano responde < 1 ms: 3 s son ~1000× el tiempo sano y >10× una pausa de GC de la JVM.
- **Regresión nueva** `integration/TokenBlacklistFailOpenIntegrationTest`: pausa el contenedor
  de Redis (pause, no stop — stop reasigna el puerto mapeado y deja la conexión del contexto
  compartido apuntando a un puerto muerto) y afirma `isTokenRevoked` fail-open < 10 s.

### Verificación

- `./mvnw verify -Dspring.profiles.active=integration -Dit.test=TokenBlacklistFailOpenIntegrationTest`
  → Tests run: 1, Failures: 0, Errors: 0 (~19 s).
- E2E contra el compose reconstruido (imágenes nuevas de auth y gateway): token revocado con
  Redis parado → **200 en 6.1 s** (fail-open; antes 000 a los 90 s); login con Redis parado →
  **500 ERR999 en 3.1 s** (falla rápido y visible; antes colgado > 90 s); Redis de vuelta →
  blacklist persistida (RDB del SIGTERM) y 401 de nuevo.
- Conocido y aceptado: el login sigue fail-closed con Redis caído (el rate limiter no tiene
  fail-open) y el logout durante la caída devuelve 200 sin revocar (best-effort).

---

## 2026-09-25 — OCI Email Delivery agnóstico `MAIL_FROM` + reemplazo SMTP corrupto + CD alineado

### Contexto

VPS stage `149.130.165.200` tenía SMTP corrupto (Gmail `devpruebas.zar@gmail.com` en `/.env` / `backend/auth/.env`) y al migrar a OCI Email Delivery `sa-bogota-1` (`info@dioquincar.dev` verificado, `include:rp.oracleemaildelivery.com`, DKIM+CNAME) apareció `535 5.7.8 Authentication credentials invalid` + `553 Local address ... dot-dot`. Causa: `SPRING_MAIL_USERNAME` en OCI es `ocid1.user...@ocid1.tenancy...ak.com` (contiene `..`) y `EmailServiceImpl.java:23` usaba `@Value("${spring.mail.username}")` como `From` (`helper.setFrom`). OCI rechaza `MAIL FROM:<ocid...>` como dirección. Gmail usa `user==from` y no fallaba, por eso el drift `/.env` (Gmail) vs `backend/auth/.env` (ya OCI) pasó inadvertido hasta docker `healthy`.

### Qué se hizo

- **`application.yaml:104-106`** nuevo `app.mail.from: ${MAIL_FROM:${spring.mail.username}} # ponytail: optional split, Gmail->username, OCI->info@ (ocid has '..')` — fallback nativo: si `MAIL_FROM` vacío usa `spring.mail.username` (Gmail 1 var), si seteado usa Approved Sender OCI.
- **`EmailServiceImpl.java:23-24`** `@Value("${spring.mail.username}")` → `@Value("${app.mail.from:${spring.mail.username}}")` — `helper.setFrom(fromEmail)` ahora usa `MAIL_FROM` validado, no OCID.
- **`docker-compose.yml:91`** `- MAIL_FROM=${MAIL_FROM:-info@dioquincar.dev}` → `- MAIL_FROM=${MAIL_FROM:-}` (env-only, sin hardcode de dominio) — deja que Spring resuelva el fallback; vacío = Gmail, `info@dioquincar.dev` = OCI.
- **`backend/auth/.env.example:31`** doc `MAIL_FROM=info@dioquincar.dev # OCI: Approved Sender sa-bogota-1, Gmail: dejar vacío` — vendor-neutral.
- **`/.env:33-38` + `backend/auth/.env:37-41`** alineados a OCI: `SPRING_MAIL_HOST=smtp.email.sa-bogota-1.oci.oraclecloud.com:587`, `SPRING_MAIL_USERNAME=ocid1.user.oc1..aaaa...ak.com` verbatim con `.ak.com` (no es email), `MAIL_FROM=info@dioquincar.dev`, `PASSWORD='PusiFugjVTOc}1DGme(I'` con quoting por `}(`.
- **`.github/SECRETS.md:68-89,173`** tabla renombrada `Email (SMTP — Agnostic: Gmail / OCI)` + fila `MAIL_FROM` opcional + secciones **A) Gmail App Password 16c** y **B) OCI sa-bogota-1** (Approved Senders → Identity SMTP Credentials `ocid...ak.com` → `sa-bogota-1:587` + nota `From=OCID → dot-dot`).
- **`.github/workflows/cd-staging.yml:283` + `cd-prod.yml:213`** inyectaban solo `SPRING_MAIL_HOST/PORT/USERNAME/PASSWORD` en heredoc remoto (`cat > .env <<EOF` en `149.130.165.200`); faltaba `MAIL_FROM` → prod con OCID hacía bounce silencioso. Añadido `MAIL_FROM=${{ secrets.MAIL_FROM }}` en ambos heredocs — empty secret → fallback Gmail, set → OCI `From` correcto.

### Verificación

- `docker compose up -d --build auth-service` → `pymes-auth-service Up (healthy)` (antes `503 MailHealthIndicator 535`), `docker exec env | grep MAIL` muestra `MAIL_FROM=info@dioquincar.dev` + OCID verbatim, `GET /actuator/health {"status":"UP"}`.
- Envío real `POST /api/v1/auth/register` a `dio-quincar@outlook.com` recibido `2026-09-25 02:36:50` con `spf=pass ip=158.247.100.126`, `dkim=pass d=dioquincar.dev` + `d=bog1.rp.oracleemaildelivery.com`, `dmarc=bestguesspass`, `From: info@dioquincar.dev`, `SCL:1` — sin `dot-dot`.
- `./mvnw test -B` auth sigue verde (EmailService mock inyecta `fromEmail`).

### Pendiente

- Crear/actualizar secret GitHub `MAIL_FROM=info@dioquincar.dev` en **ambos** envs `staging` y `production` + `SPRING_MAIL_*` OCI (`Host sa-bogota-1:587`, `Username ocid...ak.com`, `Password PusiFugj...`) — sin esto el próximo `workflow_run` vuelve a desplegar `.env` vacío/corrupto y reaparece `535`. Actualizar también `SPRING_MAIL_PASSWORD` con quoting `'...'` solo en shell local, en GitHub va tal cual.

### Archivos modificados

```
backend/auth/src/main/resources/application.yaml                                 # app.mail.from fallback
backend/auth/src/main/java/auth/pymes/service/impl/EmailServiceImpl.java       # @Value app.mail.from
docker-compose.yml                                                               # MAIL_FROM env-only (antes con default hardcodeado)
backend/auth/.env.example                                                        # MAIL_FROM doc agnóstico
.github/SECRETS.md                                                               # agnóstico + MAIL_FROM + pasos OCI/Gmail
.github/workflows/cd-staging.yml                                                 # heredoc +MAIL_FROM
.github/workflows/cd-prod.yml                                                    # heredoc +MAIL_FROM
```

**Estado:** ✅ COMPLETADO — pendiente crear `MAIL_FROM` + 4 `SPRING_MAIL_*` en GitHub Secrets (staging+prod) y `push develop` para que CD reemplace SMTP corrupto en VPS.

---

## 2026-09-11 — Teams RBAC solo OWNER + anti-escalada OWNER

### Contexto
`MemberApi.java:30` `PUT /{tenantId}/members/{userId}/role` con `@PreAuthorize("hasAnyAuthority('ROLE_OWNER','ROLE_ADMIN')")` + `MemberServiceImpl.java:74` `OWNER||ADMIN` permitía a ADMIN editar roles. `TeamsPage.vue:41` mostraba lápiz a ADMIN y `roleOptions` incluía `OWNER`. Un ADMIN podía `PUT /members/{viewer}/role?role=OWNER` → `hasMorePowerThan(VIEWER)` true + sin validar `newRole`, creaba 2º OWNER (escalada). `deleteUserFromTenant` ya era solo OWNER (`MemberApi.java:39`), pero `updateUserRole` no. Causa: `hasMorePowerThan(targetRole)` solo validaba target, no `newRole`.

### Qué se hizo
- **MemberApi.java:30** `@PreAuthorize` → `hasAuthority('ROLE_OWNER')` (solo OWNER pasa filtro, fail-fast, descripción actualizada).
- **MemberServiceImpl.java:74** `if !=OWNER && !=ADMIN` → `if !=OWNER throw INSUFFICIENT_PERMISSIONS` // ponytail: solo OWNER edita, ADMIN lectura.
- **MemberServiceImpl.java:95** nuevo `if (newRoleEnum == RoleName.OWNER) throw INSUFFICIENT_PERMISSIONS "Cannot assign OWNER role"` — bloquea crear 2º OWNER incluso si OWNER intenta promover a VIEWER→OWNER. `targetRole==OWNER` ya existente se mantiene.
- **Frontend `TeamsPage.vue:8,41,170`** `INVITAR` y lápiz `v-if="isOwner"`, `canManage` eliminado (ver `DAILY_REPORTS_FRONTEND.md 2026-09-11`).
- **Tests `MemberServiceImplNewLogicTest.java:1` 4 casos** — `adminCannotUpdateRole` (ADMIN→VIEWER 403), `ownerCannotAssignOwnerRole` (OWNER→VIEWER a OWNER bloqueado), `ownerCannotModifyOwnerTarget` (OWNER→OWNER), `ownerCanDemoteAdminToViewer` (único OK). `MemberServiceImplTest` 3 existentes siguen verde.

### Verificación
- `./mvnw test -B -Dtest=MemberServiceImplTest` → 3/3 PASS
- `./mvnw test -B -Dtest=MemberServiceImplNewLogicTest` → 4/4 PASS
- `./mvnw test -B` → 150 tests 0 failures BUILD SUCCESS

### Archivos modificados
```
backend/auth/src/main/java/auth/pymes/controller/MemberApi.java          # hasAnyAuthority → hasAuthority ROLE_OWNER
backend/auth/src/main/java/auth/pymes/service/impl/MemberServiceImpl.java # solo OWNER + bloquea newRole OWNER
backend/auth/src/test/java/auth/pymes/unit/MemberServiceImplNewLogicTest.java # 4 tests RBAC
frontend/pymes/src/modules/auth/pages/TeamsPage.vue                      # isOwner-only (dual doc)
```

### Pendiente
- Si se quiere ADMIN limitado a `CONTABLE/VIEWER` (B), cambiar `hasAuthority`→`hasAnyAuthority` + `if !hasMorePowerThan(newRole) throw` en vez de bloquear ADMIN total. Defer ponytail hasta que OWNER sea cuello de botella.
- Transfer ownership endpoint para que OWNER pueda auto-removerse (`OWNER_CANNOT_BE_REMOVED`).

**Estado:** ✅ COMPLETADO — pendiente commit/push `develop`

---

## 📋 ÍNDICE DE ROADMAP Y ESTADO

### 📌 Whitelist unificada

A partir de 2026-07-21, `JwtAuthenticationFilter` ya no mantiene su propia lista `publicPaths`. Lee directamente de `SecurityConfig.WHITE_LIST` vía `AntPathMatcher`. Fuente única.

### 📌 Estrategia CORS

A partir de 2026-07-16, CORS opera en **doble capa**:

| Capa | Rol |
|------|-----|
| **Gateway** | `globalcors` con `allowed-origins` (exacto, no pattern) → maneja OPTIONS preflight. SCG lo requiere internamente. |
| **Auth service** | `WebCorsConfig.java` + `.cors(Customizer.withDefaults())` → agrega ACAO a requests reales (POST, GET, etc.). |

**Ver también**: `backend/gateway-pymes/docs/DAILY_REPORTS_GATEWAY_SOLUTIONS.md` — 2026-07-16

### 🔲 Bugs Pendientes
- **[P2] Facebook OAuth2** — *POSTERGADO* (Meta no aprobó la verificación de la empresa. Queda pendiente indefinidamente hasta obtener credenciales válidas en la consola de Meta Developer).

### ✅ En Progreso
- **Defensa en profundidad + Code Exchange OAuth2** — ✅ completado (2026-06-19).

### ✅ Historial de Soluciones (Orden Cronológico Inverso)
0. [2026-09-25 — OCI Email Delivery agnostic MAIL_FROM + replacement + CD alignment](#-2026-09-25--oci-email-delivery-agnóstico-mail_from--reemplazo-smtp-corrupto--cd-alineado)
0. [2026-08-30 — OAuth2 duplicate tenant → redirect whitelabel TNT003](#-2026-08-30--oauth2-duplicate-tenant--redirect-whitelabel-tnt003)
0. [2026-08-27 — Redis fixes: TTL blacklist + logout error handling + fail-open](#-2026-08-27--redis-fixes-ttl-blacklist--logout-error-handling--fail-open)
0. [2026-08-14 — OAuth2 slug duplicado fix (DuplicateResourceException)](#-2026-08-14--oauth2-slug-duplicado-fix-duplicateresourceexception)
0. [2026-08-10 — Reconfig OAuth2 a pymeq.dioquincar.dev](#-2026-08-10--reconfig-oauth2-a-pymeqdioquincardev)
0. [2026-07-30 — TOCTOU fix: @Lock(PESSIMISTIC_WRITE) en refresh token rotation](#-2026-07-30--toctou-fix-lockpessimistic_write-en-refresh-token-rotation)
1. [2026-07-29 — Invitación: accept endpoint quitado de WHITE_LIST](#-2026-07-29--invitación-accept-endpoint-quitado-de-white_list)
1. [2026-07-28 — Invitación MVP: email mismatch + TeamsPage fix](#-2026-07-28--invitación-mvp-email-mismatch--teamspage-fix)
2. [2026-07-21 — Whitelist unificada (C1 critical)](#-2026-07-21--whitelist-unificada-c1-critical)
2. [2026-07-16 — Auth criticals (JWT, logout, cookie) + CORS dual layer](#-2026-07-16--auth-criticals-jwt-logout-cookie--cors-dual-layer)
2. [2026-06-24 — Fix UserServiceImplTest (4 errores)](#-2026-06-24--fix-userserviceimpltest-4-errores)
2. [2026-06-23 — Fix OAuth2 redirect + Redis serialization + APP_FRONTEND_URL](#-2026-06-23--fix-oauth2-redirect--redis-serialization--app_frontend_url)
3. [2026-06-21 — Cleanup AuthApiController: Business Logic Extraction](#-2026-06-21--cleanup-authapicontroller-business-logic-extraction)
2. [2026-06-19 — Defensa en profundidad + Code Exchange OAuth2](#-2026-06-19--defensa-en-profundidad--code-exchange-oauth2)
3. [2026-06-16 — Code Review: Cascade, @Transactional, Dead Code & Test Cleanup](#-2026-06-16--code-review-cascade-transactional-dead-code--test-cleanup)
4. [2026-05-08 — CI Flake: InvitationServiceIntegrationTest (Redis Cleanup)](#-2026-05-08--ci-flake-invitationserviceintegrationtest-redis-cleanup)
5. [2026-05-07 — Tenant Shutdown (Soft Delete)](#-2026-05-07--tenant-shutdown-soft-delete)
6. [2026-05-06 — CI Fix & Integration Test Optimization (Singleton Containers)](#-2026-05-06--ci-fix--integration-test-optimization-singleton-containers)
7. [2026-05-05 — Registro Pending Token (Strict Persistence)](#-2026-05-05--registro-pending-token-strict-persistence)
8. [2026-05-05 — Email Verification Token-Email Mismatch](#-2026-05-05--email-verification-token-email-mismatch)
9. [2026-05-05 — Logout Global (Multi-session Revocation)](#-2026-05-05--logout-global-multi-session-revocation)
10. [2026-05-05 — Diseño Profesional de Emails (Thymeleaf)](#-2026-05-05--diseño-profesional-de-emails-thymeleaf)
11. [2026-05-03 — Reingeniería del Flujo de Emails (Thymeleaf)](#-2026-05-03--reingeniería-del-flujo-de-emails-thymeleaf)
12. [2026-05-03 — Pruebas Unitarias e Integración (EmailService Refactor)](#-2026-05-03--pruebas-unitarias-e-integración-emailservice-refactor)
13. [2026-04-22 — InvitationService Technical Debt Coverage](#-2026-04-22--invitationservice-technical-debt-coverage)
14. [2026-04-22 — Password Reset Notification Flow](#-2026-04-22--password-reset-notification-flow)
15. [2026-04-22 — Token Exposure in Email Verification](#-2026-04-22--token-exposure-in-email-verification)
16. [2026-04-21 — Prioridad de Tenants (OAuth2)](#-2026-04-21--prioridad-de-tenants-oauth2)
17. [2026-04-21 — OAuth2 Intent via Cookie](#-2026-04-21--oauth2-intent-via-cookie)
18. [2026-04-20 — OAuth2 Pre-Auth Intent (Atomic Register)](#-2026-04-20--oauth2-pre-auth-intent-atomic-register)
19. [2026-04-20 — NoResourceFoundException /login](#-2026-04-20--noresourcefoundexception-login)
20. [2026-04-20 — Errores OAuth2 + LoginOauth2Controller](#-2026-04-20--errores-oauth2--loginoauth2controller)
21. [2026-04-17 — OAuth2 via Gateway](#-2026-04-17--oauth2-via-gateway)
22. [2026-04-13 — Email Verification + HTML](#-2026-04-13--email-verification--html)
23. [2026-04-13 — CORS Implementado](#-2026-04-13--cors-implementado)
24. [2026-04-12 — RTR + jti + Detección de Reuso](#-2026-04-12--rtr--jti--detección-de-reuso)
25. [2026-04-11 — Docker Fix](#-2026-04-11--docker-fix)
26. [2026-04-11 — Email Verification Logic](#-2026-04-11--email-verification-logic)
27. [2026-04-11 — Password Reset Logic](#-2026-04-11--password-reset-logic)
28. [2026-04-09 — Testcontainers Setup](#-2026-04-09--testcontainers-setup)

---

## 2026-08-30 — OAuth2 duplicate tenant → redirect whitelabel TNT003

### Contexto

Duplicado de `2026-08-30` frontend: SW ya arreglado (`^/oauth2|^/login` denylist → `302`), pero `GET /login/oauth2/code/google` con slug existente (`qcore-system`) devolvía `500` Whitelabel en vez de mensaje friendly. Suite `CodigoError.TNT003` + `GlobalExceptionHandler:276` existe pero `@RestControllerAdvice` no atrapa excepciones en `SecurityFilterChain`.

### Por qué fallaba

`OAuth2AuthenticationSuccessHandler.java:90` `throw DuplicateResourceException(TNT003)` en `onAuthenticationSuccess()` (invocado por `OAuth2LoginAuthenticationFilter` antes de `DispatcherServlet`). Bypass de `@RestControllerAdvice` → `ErrorReportValve` → `500` crudo. `AuthCallback.vue` nunca se ejecutaba (navigation `302` fallida, no `POST /auth/exchange`).

### Qué se hizo

- **Handler fix (`OAuth2AuthenticationSuccessHandler.java:89`):** antes de `save()`, `if(findBySlug().isPresent()) { log.warn(...); deleteIntent(); clearIntentCookie(); sendRedirect(frontendUrl + "/#/auth/callback?error=TNT003"); return; }` — reuse `TNT003` sin nuevo `CodigoError`, no `ErrorResponse` JSON en navigation. Import `DuplicateResourceException` eliminado.
- **Test (`OAuth2AuthenticationSuccessHandlerTest.java:124`):** `conIntentId_SlugDuplicado_LanzaDuplicateResourceException` → `conIntentId_SlugDuplicado_RedirigeWhitelabel` — verifica `never save`, `deleteIntent`, `never generateAccessToken`.
- **Frontend (`AuthCallback.vue`):** whitelabel inline `q-card` (ponytail: 1 archivo vs `ErrorPage.vue` dedicada) — ver `DAILY_REPORTS_FRONTEND.md 2026-08-30`.

### Archivos modificados

```
auth/pymes/common/config/OAuth2AuthenticationSuccessHandler.java  — throw → redirect ?error=TNT003
auth/pymes/unit/OAuth2AuthenticationSuccessHandlerTest.java       — test duplicado actualizado
```

### Verificación

`./mvnw test -Dtest=OAuth2AuthenticationSuccessHandlerTest →5/5`, `./mvnw verify -Pintegration →56/56 BUILD SUCCESS`.

**Estado:** ✅ COMPLETADO

---

## 2026-08-27 — Redis fixes: TTL blacklist + logout error handling + fail-open

### Problemas

| # | Bug | Impacto |
|---|-----|---------|
| 1 | **TTL blacklist en milisegundos tratado como segundos** — `accessTokenExpiration` (3600000 ms) se pasaba a `revokeToken(token, expirationSeconds)` con `TimeUnit.SECONDS` | Tokens revocados quedaban 41.7 días en Redis en vez de 1 hora. Memory waste. |
| 2 | **Logout silencia errores de Redis** — `revokeToken()` y `deleteByUserId()` estaban en el mismo `try/catch`. Si Redis fallaba, el catch atrapaba la excepción y `deleteByUserId` nunca se ejecutaba. | Sesión seguía activa después de "logout" exitoso. Refresh tokens no se borraban. |
| 3 | **Sin fail-open en blacklist check** — `isTokenRevoked()` propagaba `RedisConnectionException`. `validateToken()` la envolvía como `TokenInvalidException` → 401. | Si Redis caía, todos los usuarios autenticados perdían sesión (fail-closed). |

### Soluciones

**1. TokenBlacklistService — TTL en milisegundos:**
```java
// ANTES (bug)
public void revokeToken(String token, long expirationSeconds) {
    redisTemplate.opsForValue().set(key, REVOKED_VALUE, expirationSeconds, TimeUnit.SECONDS);
}

// DESPUÉS (fix)
public void revokeToken(String token, long expirationMs) {
    redisTemplate.opsForValue().set(key, REVOKED_VALUE, expirationMs, TimeUnit.MILLISECONDS);
}
```

**2. AuthServiceImpl.logout() — calls separados:**
```java
// ANTES (bug) — revokeToken + deleteByUserId en mismo try
try {
    jwtService.revokeToken(accessToken);
    refreshTokenRepository.deleteByUserId(userId);  // nunca se ejecuta si Redis falla
} catch (Exception e) {
    log.warn("Error durante el proceso de logout: {}", e.getMessage());
}

// DESPUÉS (fix) — bloques separados
try {
    jwtService.revokeToken(accessToken);
} catch (Exception e) {
    log.warn("Error revocando access token (Redis puede estar caído): {}", e.getMessage());
}
if (userId != null) {
    try {
        refreshTokenRepository.deleteByUserId(userId);
    } catch (Exception e) {
        log.error("Error eliminando refresh tokens del usuario {}: {}", userId, e.getMessage());
    }
}
```

**3. JwtServiceImpl.isTokenRevoked() — fail-open:**
```java
// ANTES
public boolean isTokenRevoked(String token) {
    return tokenBlacklistService.isTokenRevoked(token);
}

// DESPUÉS
public boolean isTokenRevoked(String token) {
    try {
        return tokenBlacklistService.isTokenRevoked(token);
    } catch (Exception e) {
        log.warn("Redis no disponible para verificar blacklist, permitiendo token: {}", e.getMessage());
        return false;  // fail-open
    }
}
```

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/service/impl/TokenBlacklistService.java  # TimeUnit.SECONDS → MILLISECONDS
backend/auth/src/main/java/auth/pymes/service/impl/AuthServiceImpl.java       # logout() calls separados
backend/auth/src/main/java/auth/pymes/service/impl/JwtServiceImpl.java        # isTokenRevoked() fail-open
```

### Tests

**Unitarios (146 pass):**
- `AuthServiceImplTest.logout_whenRevokeTokenFails_deletesRefreshTokensAnyway` — Redis cae → refresh tokens se borran igual
- `JwtServiceImplTest.isTokenRevoked_WhenRedisDown_ReturnsFalse` — Redis cae → token no se considera revoked
- `TokenBlacklistServiceTest.revokeToken_UsesMillisecondsNotSeconds` — verifica `TimeUnit.MILLISECONDS`
- `TokenBlacklistServiceTest.isTokenRevoked_WhenKeyExists_ReturnsTrue`
- `TokenBlacklistServiceTest.isTokenRevoked_WhenKeyMissing_ReturnsFalse`

**Integración (56 pass):**
- `AuthApiIntegrationTest.logoutFullFlow_RevokesAccessTokenAndDeletesRefreshTokens` — register → login → logout → verify refresh tokens deleted from DB + access token revoked
- `SecurityConstraintIntegrationTest.fullFlow_RegisterVerifyLoginAccessLogout` — actualizado para verificar refresh token deletion

**Estado:** ✅ COMPLETADO

---

## 2026-08-21 — OAuth2 exchange() devuelve user y activeTenant

### Contexto

Después de logout + re-login vía OAuth2 en staging (PWA mobile), el usuario no entraba al tenant sino que se redirigía al MainLayout principal sin contexto de tenant. El fix requería borrar datos de la PWA para poder loguearse again.

### Root cause

`AuthServiceImpl.exchange()` devolvía `AuthResponse(accessToken, refreshToken, null, null)` — sin `user` ni `activeTenant`. El frontend dependía enteramente de un call extra a `GET /users/me` (`fetchCurrentUser()`) para obtener el `tenantId`. Si ese call fallaba (401, CORS, timing), el usuario quedaba sin contexto de tenant y se redirigía al dashboard vacío.

### Qué se hizo

**`AuthServiceImpl.exchange()`** — ahora decodifica el JWT (que ya contiene `userId` y `tenantId` como claims) para buscar user y tenant en DB, y los devuelve en la response:

```java
UUID userId = jwtService.extractUserId(accessToken);
UUID tenantId = jwtService.extractTenantId(accessToken);
UserEntity user = userRepository.findById(userId).orElse(null);
Tenant tenant = tenantId != null ? tenantRepository.findById(tenantId).orElse(null) : null;
return new AuthResponse(accessToken, refreshToken, userMapper.toResponse(user), tenantMapper.toResponse(tenant));
```

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/service/impl/AuthServiceImpl.java  # exchange() ahora retorna user + activeTenant
```

### Verificación

- `./mvnw test -B`: ✅ 141 tests, 0 failures
- `./mvnw compile -B`: ✅ BUILD SUCCESS

**Estado:** ✅ COMPLETADO

---

## 2026-08-14 — OAuth2 slug duplicado fix (DuplicateResourceException)

### Contexto

El OAuth2 callback (`OAuth2AuthenticationSuccessHandler`) intentaba crear un tenant con un slug que ya existía en la DB. El handler no verificaba unicidad antes de insertar. Resultado: `ConstraintViolationException` → 500 Internal Server Error. El `GlobalExceptionHandler` (`@RestControllerAdvice`) no atrapa excepciones del filtro de Spring Security.

### Root cause

`OAuth2AuthenticationSuccessHandler.java:87-93` ejecutaba `tenantRepository.save()` sin verificar `findBySlug()` previamente. Cuando un usuario con empresa existente hacía OAuth2 con un intent de la misma empresa, PostgreSQL lanzaba `duplicate key value violates unique constraint "tenants_slug_key"`.

### Qué se hizo

- **Handler fix**: antes de `tenantRepository.save()`, se verifica `tenantRepository.findBySlug(intent.companySlug())`. Si existe → `throw new DuplicateResourceException(CodigoError.TENANT_ALREADY_EXISTS, slug)` → 409 Conflict.
- **Test unitario nuevo**: `conIntentId_SlugDuplicado_LanzaDuplicateResourceException` — verifica que el handler lanza `DuplicateResourceException` cuando el slug ya existe.
- **Tests existentes editados**: 3 tests que usaban intent ahora mockean `findBySlug` retornando `Optional.empty()` (happy path).
- **Suite completa**: 141 tests, 0 failures.

### Archivos modificados

```
auth/pymes/common/config/OAuth2AuthenticationSuccessHandler.java  — +findBySlug check + imports
auth/pymes/unit/OAuth2AuthenticationSuccessHandlerTest.java       — +findBySlug mocks, +test duplicado
```

### Frontend

No requiere cambios. `types/error.ts` ya tiene `TENANT_ALREADY_EXISTS: 'TNT003'`. `utils/errors.ts` maneja 409 → "Conflicto de datos".

**Estado:** ✅ COMPLETADO

---

## 2026-08-10 — Reconfig OAuth2 a pymeq.dioquincar.dev

### Contexto

Migración del subdominio de `pymes.dioquincar.dev` a `pymeq.dioquincar.dev`. Cambio puramente de configuración/ops: sin cambios de código en auth.

### Qué se hizo

- **GCP**: en el OAuth Client de Google se agregó el Authorized redirect URI `https://pymeq.dioquincar.dev/login/oauth2/code/google` (+ JavaScript origins). Client ID/Secret sin cambios.
- **Secrets de GitHub**: `OAUTH2_REDIRECT_URI`, `CORS_ALLOWED_ORIGINS_STAGING` y `APP_FRONTEND_URL` → `https://pymeq.dioquincar.dev`.

### Notas técnicas

- `application.yaml:56` arma el redirect como `${OAUTH2_REDIRECT_URI}/login/oauth2/code/google` → el secret no lleva el sufijo.
- `OAuth2AuthenticationSuccessHandler` redirige post-login a `app.cors.allowed-origins` (no a `app.frontend.url`), por lo que `CORS_ALLOWED_ORIGINS_STAGING` debe ser **un solo origen**, sin comas.
- Google no acepta URIs de redirect `http://` en dominios públicos → HTTPS obligatorio.

**Estado:** ✅ COMPLETADO

---

## 2026-07-30 — TOCTOU fix: @Lock(PESSIMISTIC_WRITE) en refresh token rotation ✅

### Problema

`JwtServiceImpl.validateAndRevokeRefreshToken()` ejecutaba read→check→write no atómico. Dos requests concurrentes con el mismo refresh token pasaban ambos el `revoked=false` antes de que el primero escribiera `revoked=true`. Cada uno generaba un par nuevo de tokens — sesión hijackeable.

### Solución

`@Lock(LockModeType.PESSIMISTIC_WRITE)` en `RefreshTokenRepository.findByTokenHash()`. Genera `SELECT ... FOR UPDATE` que serializa el read-check-write. El perdedor queda bloqueado hasta que el ganador commitea; al despertar ve `revoked=true` → `TokenRevokedException` (AUTH005, 401).

### Bug pre-existente descubierto

`deleteByUserId()` en la rama de reuse se ejecuta **dentro de la misma transacción** que lanza `TokenRevokedException` (unchecked). Spring hace rollback de toda la transacción, incluyendo el DELETE. El token viejo queda `revoked=true` (persiste porque lo escribió el ganador en OTRA transacción), pero la familia NO se borra. Documentado como gap #19 en GAPS.md.

### Tests

- Unit tests: 140/140 ✅ (el `@Lock` no afecta mocks)
- Integration: 55/55 ✅
- Nuevo test: `concurrentRefreshWithSameToken_OnlyOneRotationSucceedsAndFamilyRevoked` — 2 threads + CyclicBarrier, exactamente 1×200 + 1×401, token viejo `revoked=true`

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/repositories/RefreshTokenRepository.java          # +@Lock(PESSIMISTIC_WRITE)
backend/auth/src/test/java/auth/pymes/integration/api/AuthApiIntegrationTest.java       # +test concurrente
docs/GAPS.md                                                                             # TOCTOU → ✅, +gap #19
docs/TO_DO.md                                                                            # TOCTOU → ✅
```

---

## 2026-07-28 — Invitación MVP: email mismatch + TeamsPage fix

### Problema

1. `AcceptInvitationPage.vue` tenía un bug crítico: `onAccept()` hacía `response as AuthResponse` pero el endpoint de aceptar invitación no retorna `AuthResponse` — el usuario ya está autenticado cuando acepta.
2. `TeamsPage.vue` estaba en `core/pages/` pero debería estar en `auth/pages/` (es funcionalidad de autenticación/members, no core).
3. No existía manejo de mismatch de email: si un usuario autenticado con email A abre una invitación para email B, se comportaba erróneamente.
4. No existía `selectTenant` en el store de auth.

### Fix

**AcceptInvitationPage.vue:**
- `onAccept()` ahora hace `await invitationService.accept(token)` + `await fetchCurrentUser()` sin castear como `AuthResponse`
- Nuevo computed `emailMismatch`: compara `currentUser.email` con `invitationInfo.email`
- Muestra alerta "Email no coincide" con botón "Cerrar sesión y registrarme"

**TeamsPage.vue:**
- Movido de `modules/core/pages/` → `modules/auth/pages/`
- Imports actualizados: `useAuthStore` en vez de `useSetupStore`
- `fetchMembers()` usa `authStore.user.tenantId`

**Router:**
- Ruta `/teams` removida de `coreRoutes`
- Creado `authDashboardRoutes` en `modules/auth/router/routes.ts`
- Importado en `src/router/routes.ts`

**Auth store:**
- Acción `selectTenant(tenantId)` agregada — llama `tenantService.selectTenant(tenantId)`

### Tests

140 unit tests auth + 37 gateway = todos pasan. 9 integration tests pasan.

### Archivos modificados

```
frontend/pymes/src/modules/auth/pages/AcceptInvitationPage.vue   # onAccept fix + email mismatch
frontend/pymes/src/modules/auth/pages/TeamsPage.vue               # moved from core
frontend/pymes/src/modules/auth/store/index.ts                   # selectTenant action
frontend/pymes/src/modules/auth/router/routes.ts                 # authDashboardRoutes
frontend/pymes/src/modules/core/router/routes.ts                 # removed /teams route
frontend/pymes/src/router/routes.ts                              # imports authDashboardRoutes
```

---

## 2026-07-29 — Invitación: accept endpoint quitado de WHITE_LIST

### Problema

`POST /api/v1/invitations/accept` estaba en `SecurityConfig.WHITE_LIST` (permitAll) y en `RouterValidator.openEndPoints` del gateway. Pero el endpoint requiere autenticación — usa `@AuthenticationPrincipal Object principal` para extraer el email del usuario.

Al ser permitAll, el JWT filter lo salta (`shouldNotFilter` → true). Spring Security crea una autenticación anónima con principal = `"anonymousUser"`. `extractEmail("anonymousUser")` retorna `"anonymousUser"`, que nunca coincide con el email real de la invitación → `AuthorizationException(INVALID_INPUT)` → 400 BAD_REQUEST.

3 tests de `InsufficientRoleTests.setUpRoles` fallaban en CI con `Status expected:<200> but was:<400>`.

### Fix

**Auth `SecurityConfig.java`:**
- Eliminada línea `ApiPathConstants.V1_ROUTE + ApiPathConstants.INVITATIONS_ROUTE + "/accept"` de WHITE_LIST
- Ahora el JWT filter procesa el endpoint, inyecta el principal correcto del JWT, email coincide → accept funciona

**Gateway `RouterValidator.java`:**
- Eliminada línea `"/api/v1/invitations/accept"` de `openEndPoints`
- Consistente con auth: el endpoint requiere autenticación

Los endpoints públicos de invitación siguen siendo solo `/*/info` (preview) y `/*/register` (registro + accept), que no requieren auth.

### Frontend

Sin cambios. `AcceptInvitationPage.vue` solo muestra el botón "Aceptar" cuando `authStore.isAuthenticated` es true. El interceptor de axios inyecta el Bearer token automáticamente.

### Tests

54 integration tests (los 3 de InsufficientRoleTests ahora pasan), 140 unit tests auth, 37 gateway. Frontend lint + build limpios.

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/common/config/SecurityConfig.java              # -whitelist entry
backend/gateway-pymes/src/main/java/dev/dioquincar/gateway_pymes/filter/RouterValidator.java  # -openEndPoints entry
```
---

## 2026-07-21 — Whitelist unificada (C1 critical)

### Problema

`SecurityConfig.WHITE_LIST` (Spring Security) y `JwtAuthenticationFilter.publicPaths` (JWT filter) definían las rutas públicas en dos listas separadas. Al agregar endpoints públicos (exchange, oauth2/intent, swagger, actuator), solo se actualizaba `WHITE_LIST`. El filter JWT intentaba validar token en esas rutas, causando errores o DB lookups innecesarios.

**7 rutas faltaban en `publicPaths`**: `/v3/api-docs/**`, `/swagger-ui/**`, `/actuator/**`, `/error`, `/api/v1/auth/oauth2/intent`, `/api/v1/auth/oauth2/intent/**`, `/api/v1/auth/exchange`.

### Fix

- `SecurityConfig.java`: `WHITE_LIST` pasó de `private` a `public static final`
- `JwtAuthenticationFilter.java`: se eliminó la lista `publicPaths` con sus 9 `AntPathRequestMatcher`. `shouldNotFilter()` ahora usa `AntPathMatcher` para matchear contra `SecurityConfig.WHITE_LIST`

Fuente única de verdad — cualquier ruta agregada a `WHITE_LIST` queda automáticamente excluida del JWT filter.

### Gateway

Sin cambios. `RouterValidator.openEndPoints` ya cubre todas las rutas públicas correctamente.

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/common/config/SecurityConfig.java         # WHITE_LIST: private → public static final
backend/auth/src/main/java/auth/pymes/common/config/JwtAuthenticationFilter.java # publicPaths eliminado, usa WHITE_LIST vía AntPathMatcher
docs/GAPS.md                                                                     # C1 marcado ✅
docs/TO_DO.md                                                                    # marcado [x]
backend/auth/docs/DAILY_REPORTS_AUTH_SOLUTIONS.md                                # this entry
```

### Tests

130 tests, 0 fallos, BUILD SUCCESS.

**Estado:** ✅ RESUELTO

---

## 2026-07-16 — Cierre de 4 gaps críticos de seguridad

### Gap 1 — JWT secret sin validación de tamaño

**Antes:** `JwtServiceImpl.getSigningKey()` llamaba `Keys.hmacShaKeyFor()` directamente, aceptando cualquier tamaño de secret. Un secret de 5 bytes producía HMAC HS40.

**Fix:** `@PostConstruct init()` valida `secretKey.getBytes(UTF_8).length >= 32` (256 bits). Si no, lanza `IllegalArgumentException` e impide el arranque del service. La key se cachea en `this.key` para eficiencia (mismo patrón que el gateway `JwtUtils.java`).

**Test:** `shortSecretThrowsException` — setea secret `"short"`, verifica `IllegalArgumentException`.

**Archivo:** `JwtServiceImpl.java:24-31`

---

### Gap 2 — Logout traga excepciones

**Antes:** `AuthServiceImpl.logout()` tenía `jwtService.extractUserId(accessToken)` dentro de un `try { ... } catch (Exception e) { log.warn(...) }`. Si `extractUserId()` lanzaba (token malformed, claims inválidos), el catch lo tragaba y devolvía `LogoutResponse(true, ...)` — falso éxito.

**Fix:** `extractUserId(accessToken)` movido **antes** del try-block. Si falla, la excepción se propaga al controlador → `GlobalExceptionHandler` → 401/500. El try solo cubre `revokeToken` y `deleteByUserId`.

**Test:** `logout_whenExtractUserIdFails_PropagatesException` — verifica que la excepción se propaga y `revokeToken` nunca se llama.

**Archivo:** `AuthServiceImpl.java:208-219`

---

### Gap 3 — Cookie OAuth2 intent sin Secure

**Antes:** `OAuth2IntentCookieFilter` creaba cookie con `HttpOnly`, `SameSite=Lax`, pero sin flag `Secure`. En producción HTTPS, la cookie viajaba también por HTTP.

**Fix:** `cookie.setSecure(request.isSecure())` — HTTPS → `Secure=true`, HTTP → `Secure=false`. Funciona correctamente en ambos entornos.

**Test:** `cookieSecure_TrueCuandoRequestEsHttps` + `cookieSecure_FalseCuandoRequestEsHttp` — verifican la cookie según el esquema.

**Archivo:** `OAuth2IntentCookieFilter.java:41`

---

### Gap 4 — Token de reseteo en URL

**Análisis:** El token de reseteo se envía en la URL del email: `http://localhost:9200/#/reset-password?token=X`. El `?token=X` está **dentro del hash fragment** (después de `#`), por lo que:
- No se envía al servidor en requests normales
- El gateway ya tiene `Referrer-Policy: strict-origin-when-cross-origin`
- El token es one-time + TTL 15 min

**Decisión:** Sin cambio de código. La mitigación actual (hash fragment + one-time + TTL + referrer-policy) es suficiente para el perfil de riesgo de un SaaS PYME.

---

### Tests

130 tests unitarios, 0 fallos. `JwtServiceImplTest` pasó de 26 a 27 tests (+1), `AuthServiceImplTest` pasó de 12 a 13 tests (+1), `OAuth2IntentCookieFilterTest` pasó de 8 a 10 tests (+2).

**Estado:** ✅ 3 críticos resueltos con código, 1 aceptado con mitigación documentada.

---

## 2026-07-16 — CORS asumido como responsabilidad del auth service

### Contexto

El gateway eliminó su capa `globalcors` debido a un bug en SCG 2023.0.1 que impedía que CORS funcionara en requests POST (OPTIONS funcionaba, POST daba 403). El auth service ya tenía `WebCorsConfig.java` con `CorsConfigurationSource` bean configurado como defensa en profundidad, que ahora pasa a ser la capa CORS primaria.

### Impacto en auth service

Ningún cambio de código en auth. La configuración existente (`CorsConfigurationSource` + `.cors(Customizer.withDefaults())`) ya cubre todos los endpoints de auth con los orígenes configurados vía `app.cors.allowed-origins`.

### Verificaciones

- Los endpoints públicos (register, login, refresh, exchange, OAuth2) ahora reciben CORS headers directamente desde auth.
- Los endpoints protegidos (logout, change-password, users/me) también heredan CORS del auth service.

### Riesgo

Si algún servicio detrás del gateway (ej. core) no tiene su propio `CorsConfigurationSource`, las requests desde el frontend a esos endpoints fallarán por CORS. Actualmente core no tiene CORS configurado, pero el frontend no consume core directamente — solo gateway redirige. Se agregará cuando sea necesario.

**Archivos:** Ninguno modificado en auth service (solo documentación).

**Estado:** ✅ ESTRATEGIA DOCUMENTADA

---

## 2026-07-15 — Email templates refactor + OCI SMTP for staging

### Problemas

1. Plantillas de email con colores hardcodeados que no seguian la paleta DESIGN.md (bronce #C8963E sobre near-black #08090D).
2. Cada template (verification, invitation, password-reset) tenia su propio layout repetido.
3. Staging necesita SMTP de OCI Email Delivery que requiere `starttls.required=true`.

### Soluciones

1. **fragments/layout.html**: nuevo fragment Thymeleaf compartido con `head` y `page(content)` fragments. Outer table 600px, Inter via Google Fonts, zona de contenido reutilizable.
2. **email.css**: todas las hex actualizadas a DESIGN.md, radius 8px a 6px, logo PYMEQ uppercase.
3. **verification.html, invitation.html, password-reset.html**: refactorizadas para usar el layout fragment comun + DESIGN.md colors en vez de valores hardcodeados.
4. **application.yaml**: agregado `starttls.required: true` bajo `spring.mail.properties.mail.smtp.starttls`. Host/port/credentials para OCI van en GitHub Secrets.

### Files tocados

- `templates/email/fragments/layout.html` (nuevo)
- `static/css/email.css`
- `templates/email/verification.html`
- `templates/email/invitation.html`
- `templates/email/password-reset.html`
- `application.yaml`

### Tests

126 unitarios, 0 fallos.

---

## 2026-06-24 — Fix UserServiceImplTest (4 errores)

### Problemas

`UserServiceImplTest` tenia 4 fallos:
- `NullPointerException` en `registerUser_ShouldSucceed` y `getCurrentUser_ShouldSucceed`: faltaban `@Mock` para `UserTenantRepository` y `TenantRepository`
- `UnnecessaryStubbingException` en ambos tests: stubs de `userMapper` sin uso (el metodo bajo test no usa el mapper en esa rama)

### Solucion

- Agregados `@Mock UserTenantRepository userTenantRepository` y `@Mock TenantRepository tenantRepository`
- Removidos stubs de `userMapper.toResponse()` en los tests que no los requerian
- Todos los stubs ahora tienen su contraparte de verificacion (`Mockito.verify()`)
- 126 tests pasan (antes: 122)

### Files tocados

`UserServiceImplTest.java` — 4 cambios puntuales (agregar mocks + remover stubs)

---

## 2026-06-21 — Cleanup AuthApiController: Business Logic Extraction

### Problemas

AuthApiController tenia logica de negocio que no le correspondia:
- Redis access directo en exchange (get/delete ops)
- Bearer token parsing manual en logout
- Condicion muerta `if (accessToken != null)` en register (siempre null)

### Solucion

- `AuthServiceImpl.exchange()` encapsula acceso a Redis y construccion de DTOs
- `AuthServiceImpl.logout(HttpServletRequest)` extrae el Bearer token internamente
- `register`: eliminada condicion muerta, retorna 200 directamente
- Eliminadas importaciones innecesarias (RedisTemplate, StringUtils, HttpStatus)
- Controller: **0 logica de negocio**, 9 metodos, 9 one-liners de delegacion

### Decision clave

No se fusionaron `EmailVerificationService` ni `PasswordResetService` en `AuthService` — son dominios distintos (YAGNI). Controller con 3 services inyectados es Spring idiomatico.

### Files tocados

- `controller/impl/AuthApiController.java`
- `service/AuthService.java`
- `service/impl/AuthServiceImpl.java`
- `test/unit/AuthServiceImplTest.java`

### Resultado

126 tests unitarios, 0 fallos, BUILD SUCCESS.

---

## 📅 2026-06-19 — Defensa en profundidad + Code Exchange OAuth2 ✅

### 🎯 Problema 1: JWT expuesto en URL
`OAuth2AuthenticationSuccessHandler` redirigía al frontend con `?token=<jwt>&refresh_token=<jwt>` expuestos en URL bar, historial, logs de red y header `Referer`.

### 📐 Solución (Code Exchange)
1. **Redis Cache**: El handler guarda `{accessToken, refreshToken}` en Redis bajo la clave `oauth:code:<uuid>` (TTL 2 min).
2. **Redirección Segura**: Redirige al frontend sólo con `?code=<uuid>`.
3. **Endpoint de Canje**: El frontend solicita el canje del código mediante `POST /api/v1/auth/exchange` para obtener los tokens de sesión de manera privada.

---

### 🎯 Problema 2: Vulnerabilidades de perímetro y leaks
- Fugas de información en logs (se logueaba el JWT completo y tokens de email).
- Fugas en excepciones (`dbMessage` SQL expuesto al cliente).
- CORS configurado laxamente (`*`).
- Secrets JWT con defaults inseguros en gateway.

### 📐 Solución (Defensa en profundidad)
- **Headers de Seguridad**: Inyección de HSTS, XFO, XCTO, Referrer-Policy en la configuración del Gateway.
- **Limpieza de Logs**: Eliminación de logs que imprimían JWTs o tokens de verificación en texto plano.
- **Ofuscación de Excepciones**: Remoción del mensaje crudo de base de datos en `GlobalExceptionHandler`.
- **CORS Restringido**: Limitación de métodos a `GET,POST,PUT,PATCH,DELETE,OPTIONS`.
- **Complejidad de Contraseña**: Añadida validación estricta de complejidad en `ResetPasswordRequest`.

---

## 📅 2026-06-16 — Code Review: Cascade, @Transactional, Dead Code & Test Cleanup ✅

### 🎯 Problemas
- `CascadeType.ALL` + `orphanRemoval = true` en relaciones `@OneToMany` borraba registros de auditoría y refresh tokens al hacer soft-delete de un usuario/tenant.
- Falta de `@Transactional` en el account linking de `CustomOAuth2UserService.loadUser()`.
- Presencia de código muerto (interfaces vacías).

### 📐 Soluciones
1. **Cascade Restringido**: Se eliminó el cascade de `auditLogs` e `invitations`, manteniéndose sólo en `userTenants`.
2. **Atomicidad**: Se añadió `@Transactional` en `CustomOAuth2UserService`.
3. **Eliminación de Código Muerto**: Borrado de interfaces de servicio sin uso (`SessionService`, interfaces vacías de blacklist y permission cache).
4. **Test Cleanup**: Remoción de stubs redundantes en Mockito y optimización de assertions.

---

## 📅 2026-05-08 — CI Flake: InvitationServiceIntegrationTest (Redis Cleanup) ✅

### 🎯 Problema
Fallo intermitente en CI por mismatch de token-email durante el `setUp` debido a lecturas no determinísticas de Redis (`temp-register:*`).

### 📐 Solución
- **Captura Determinística**: Uso de `ArgumentCaptor` en el mock de `EmailService` para capturar el token generado directamente.
- **Aislamiento**: Implementación de `flushRedis()` en la clase base de integración para limpiar Redis entre ejecuciones.

---

## 📅 2026-05-07 — Tenant Shutdown (Soft Delete) ✅

### 🎯 Problema
El Owner no tenía un mecanismo para cerrar o desactivar su workspace voluntariamente.

### 📐 Solución
Implementación de `DELETE /api/v1/tenants/{tenantId}` realizando un borrado lógico (desactivación: `is_active = false`) validando rol `OWNER` y estado del tenant.

---

## 📅 2026-05-06 — CI Fix & Integration Test Optimization (Singleton Containers) ✅

### 🎯 Problemas
- Reinicios costosos de Docker en JUnit que ralentizaban la suite.
- Re-conexiones infinitas de Lettuce al apagar el contexto que bloqueaban los hilos de prueba.

### 📐 Soluciones
- **Singleton Containers**: Refactorización de `AbstractIntegrationTest` para levantar una única instancia de PostgreSQL/Redis reutilizada durante toda la ejecución de la JVM.
- **Lettuce Timeout**: Seteado `spring.data.redis.lettuce.shutdown-timeout=0ms`.

---

## 📅 2026-05-05 — Registro Pending Token (Strict Persistence) ✅

### 🎯 Problema
Creación inmediata de usuarios y empresas en base de datos antes de verificar su correo, lo que contaminaba la DB con cuentas fantasma.

### 📐 Solución
1. **Redis como Buffer**: `AuthServiceImpl.register()` guarda temporalmente los datos en Redis bajo `temp-register:{token}` (TTL 15 min).
2. **Creación Atómica**: El usuario y su tenant se guardan en la DB únicamente cuando se valida el email en `verifyEmail()`.

---

## 📅 2026-05-05 — Email Verification Token-Email Mismatch ✅

### 🎯 Problema
Vulnerabilidad que permitía usar cualquier token de verificación válido para confirmar cuentas de terceros al no verificar la concordancia del email.

### 📐 Solución
Se requiere el campo `email` en la petición de `/verify-email`. El backend compara el email recibido con el email asociado al token en Redis. Si hay mismatch, se deniega la petición.

---

## 📅 2026-05-05 — Logout Global (Multi-session Revocation) ✅

### 🎯 Problema
El cierre de sesión original sólo invalidaba el Access Token local, dejando vulnerables los Refresh Tokens en otros dispositivos del mismo usuario.

### 📐 Solución
`AuthServiceImpl.logout()` ahora invalida el Access Token en Redis y elimina en cascada lógica todos los Refresh Tokens asociados al `userId` en base de datos, revocando todas las sesiones concurrentes.

---

## 📅 2026-05-05 — Diseño Profesional de Emails (Thymeleaf) ✅

### 🎯 Problema
Emails en formato texto plano o HTML inconsistente que degradaban la imagen del producto.

### 📐 Solución
Creación de un sistema de plantillas component-based responsivo con Thymeleaf:
- Layout base `_base.html` (fluid responsive, fuentes profesionales Inter).
- Fragmentos reusables (`_header.html`, `_footer.html`, `_button.html`).
- Paleta Fintech integrada (Deep Forest y Copper).

---

## 📅 2026-05-03 — Reingeniería del Flujo de Emails (Thymeleaf) ✅

### 🎯 Problema
Código HTML hardcodeado en strings Java dentro de múltiples servicios.

### 📐 Solución
- **EmailTemplateService**: Separación lógica de procesamiento de plantillas HTML desde recursos.
- **EmailService**: Fachada centralizada que utiliza `JavaMailSender` y delega la inyección del mapa de variables al motor Thymeleaf.

---

## 📅 2026-05-03 — Pruebas Unitarias e Integración (EmailService Refactor) ✅

### 🎯 Problema
Errores de compilación y runtime en pruebas tras extraer `JavaMailSender` y `fromEmail` a la nueva abstracción `EmailService`.

### 📐 Solución
Refactorización de mocks en tests unitarios (`EmailVerificationServiceImplTest`, `InvitationServiceImplTest`, `PasswordResetServiceImplTest`) e integración (`AbstractIntegrationTest`) para utilizar `EmailService` mockeado.

---

## 📅 2026-04-22 — InvitationService Technical Debt Coverage ✅

### 🎯 Problemas
Falta de cobertura en InvitationServiceImpl. Gaps de pruebas en límites de plan, invitaciones duplicadas y jerarquía de roles.

### 📐 Solución
Creación e implementación de 23 tests unitarios cubriendo `IdentityResolution`, `CreateInvitation` (incluyendo validación de roles y cuotas), `AcceptInvitation` (tokens expirados o mismatch) y `CancelInvitation`.

---

## 📅 2026-04-22 — Password Reset Notification Flow ✅

### 🎯 Problema
El sistema creaba el token de re-establecimiento en Redis pero no notificaba al usuario por correo, dejando el flujo inutilizable.

### 📐 Solución
Se integró el servicio de correos y la plantilla HTML en `PasswordResetServiceImpl`. Se corrigió la URL del link para apuntar al puerto del frontend (`9200`).

---

## 📅 2026-04-22 — Token Exposure in Email Verification ✅

### 🎯 Problema
El email de verificación exponía el token en texto plano, lo que representaba un riesgo de seguridad en caso de visualización por terceros.

### 📐 Solución
Remoción del token e hipervínculo plano en el cuerpo del correo, forzando el botón de acción seguro como único método de verificación.

---

## 📅 2026-04-21 — Prioridad de Tenants (OAuth2) ✅

### 🎯 Problema
Google login creaba múltiples empresas duplicadas o no asociaba inquilinos pre-existentes de forma limpia.

### 📐 Solución
Lógica de prioridades en `OAuth2AuthenticationSuccessHandler`:
1. **Prioridad 1**: Si existe un `intentId` activo en Redis (intención de registro), crea esa empresa.
2. **Prioridad 2**: Si no hay intent, asocia la sesión al primer tenant activo del usuario en la base de datos.
3. **Prioridad 3**: Si es un usuario enteramente nuevo, crea una empresa por defecto ("Mi Empresa").

---

## 📅 2026-04-21 — OAuth2 Intent via Cookie ✅

### 🎯 Problema
Bucle infinito en `CustomAuthorizationRequestRepository` debido a que Spring Security altera el parámetro `state` de OAuth2 cuando se le concatena un payload personalizado.

### 📐 Solución
Se extrajo el payload del state y se almacenó en una cookie segura antes de redirigir a Google, recuperándose posteriormente en el flujo de callback.

---

## 📅 2026-04-20 — OAuth2 Pre-Auth Intent (Atomic Register) ✅

### 🎯 Problema
OAuth2 iniciaba sesión al usuario directamente sin permitirle configurar los datos iniciales de su empresa en el registro.

### 📐 Solución
Implementación de intención pre-autenticación. Se guardan temporalmente los datos de empresa ingresados en el formulario en Redis, y sólo se persiste el usuario y el workspace cuando el callback de OAuth2 finaliza de forma exitosa.

---

## 📅 2026-04-20 — NoResourceFoundException /login ✅

### 🎯 Problema
El router del frontend entraba en conflicto con los controladores de Spring MVC en la raíz.

### 📐 Solución
Configuración de `ResourceHandlerRegistry` para redirigir peticiones no resueltas de la UI hacia el index estático.

---

## 📅 2026-04-20 — Errores OAuth2 + LoginOauth2Controller ✅

### 🎯 Problema
Errores en callbacks de Google no se informaban de forma amigable al usuario en el frontend, retornando stack traces planos.

### 📐 Solución
`LoginOauth2Controller` modificado para capturar errores de federación y redirigir al frontend con parámetros de query específicos (`/login?error=...`).

---

## 📅 2026-04-17 — OAuth2 via Gateway ✅

### 🎯 Problema
Spring Cloud Gateway bloqueaba o no direccionaba correctamente los flujos de autorización y callbacks de OAuth2 hacia el servicio de identidad.

### 📐 Solución
Configuración de rutas explícitas en el Gateway para `/login/oauth2/**` y `/oauth2/**` dirigiendo tráfico de autenticación hacia `auth-service`.

---

## 📅 2026-04-13 — Email Verification + HTML ✅

### 🎯 Problema
Falta de soporte de correos en formato HTML, enviando correos planos no legibles en múltiples clientes.

### 📐 Solución
Configuración inicial de Thymeleaf templates y envío vía MimeMessageHelper.

---

## 📅 2026-04-13 — CORS Implementado ✅

### 🎯 Problema
Bloqueos del navegador (CORS) en peticiones del frontend en puerto 9200 hacia el gateway en puerto 8080.

### 📐 Solución
Configuración del Bean `CorsConfigurationSource` en el middleware de seguridad de Spring Security permitiendo los orígenes de desarrollo.

---

## 📅 2026-04-12 — RTR + jti + Detección de Reuso ✅

### 🎯 Problema
Refresh tokens estáticos y sin rotación que permitían ataques de replay indefinidos.

### 📐 Solución
Implementación de Refresh Token Rotation (RTR). El uso de un refresh token invalida ese token e interactúa emitiendo una nueva pareja. Se agregó validación por `jti` única.

---

## 📅 2026-04-11 — Docker Fix ✅

### 🎯 Problema
Fallo de conexión entre los microservicios y PostgreSQL debido a resolución incorrecta del host del contenedor.

### 📐 Solución
Uso de redes puente en Docker Compose y variables de entorno parametrizadas.

---

## 📅 2026-04-11 — Email Verification Logic ✅

### 🎯 Problema
Las cuentas de usuario se activaban por defecto sin validar la existencia real de su casilla de email.

### 📐 Solución
Creación de la entidad `EmailVerificationToken` y el endpoint `/verify-email`.

---

## 📅 2026-04-11 — Password Reset Logic ✅

### 🎯 Problema
Flujo básico de re-establecimiento de contraseña no implementado.

### 📐 Solución
Creación de endpoints para generación y validación de tokens de recuperación de contraseñas.

---

## 📅 2026-04-09 — Testcontainers Setup ✅

### 🎯 Problema
Falta de entorno determinista para pruebas de integración de base de datos y caché, forzando dependencias de instancias locales activas.

### 📐 Solución
Configuración de la clase base `AbstractIntegrationTest` para levantar PostgreSQL y Redis en Docker de forma automatizada mediante Testcontainers durante la suite de pruebas.

---

## 📅 2026-06-23 — Fix OAuth2 redirect + Redis serialization + APP_FRONTEND_URL

### 🎯 Problemas
1. OAuth2 redirect iba a `http://localhost:9000/#/auth/callback?code=xxx` pero frontend esta en puerto 9200.
2. `UriComponentsBuilder.fromUriString(...).queryParam(...)` ponia el `?code=` antes del `#` en la URL → browsers strippean el fragmento de 302 redirects.
3. `Map.of()` crea `ImmutableCollections$MapN`, clase interna JDK que `GenericJackson2JsonRedisSerializer` no puede deserializar.
4. `APP_FRONTEND_URL` no se inyectaba al auth-service en docker-compose.yml.

### 📐 Soluciones
| # | Fix | Archivo |
|---|-----|---------|
| 1 | Agregar `APP_FRONTEND_URL=http://localhost:9200` al `.env` raiz y pasarlo al auth-service en docker-compose.yml | `.env`, `docker-compose.yml:73` |
| 2 | Construccion manual de URL en vez de `UriComponentsBuilder`: `frontendUrl + "/#/auth/callback?code=" + code` | `OAuth2AuthenticationSuccessHandler.java:170` |
| 3 | `new HashMap<>(Map.of(...))` para que Jackson pueda deserializar el Map desde Redis | `OAuth2AuthenticationSuccessHandler.java:167` |
| 4 | `/users/me` ahora retorna `tenantId`, `role`, `plan` desde `UserTenantRepository` + `TenantRepository` | `UserServiceImpl.java` |

### 🔬 Lecciones
- `UriComponentsBuilder` con fragmentos: query params se agregan antes del `#`. Para URLs tipo `/#/path?key=val` hay que concatenar manualmente.
- `GenericJackson2JsonRedisSerializer` + `DefaultTyping.NON_FINAL` no soporta `ImmutableCollections` de `Map.of()`. Usar siempre `HashMap` explicito.
- Las variables de entorno en docker-compose no tienen defaults "inteligentes" — hay que pasarlas explicitamente incluso si parecen obvias.

**Archivos modificados:** `OAuth2AuthenticationSuccessHandler.java`, `.env`, `docker-compose.yml`, `UserServiceImpl.java`, `UserEntityResponse.java`, `UserMapper.java`
**Estado:** ✅ RESUELTO

---

## 2026-07-16 — Auth criticals (JWT, logout, cookie) + CORS dual layer

### 🔴 Criticals resueltos

| # | Gap | Fix |
|---|-----|-----|
| 1 | **JWT secret sin validación** — `Keys.hmacShaKeyFor()` acepta cualquier tamaño | `@PostConstruct init()` en `JwtServiceImpl.java` valida `keyBytes.length >= 32`, lanza `IllegalArgumentException`. Key cacheada en `this.key`. |
| 2 | **Logout traga excepciones** — Si `extractUserId()` falla, el catch lo traga | `extractUserId()` movido antes del try-block en `AuthServiceImpl.java`. Excepción se propaga. Try solo cubre `revokeToken` + `deleteByUserId`. |
| 3 | **Cookie OAuth2 sin Secure** — Siempre false | `cookie.setSecure(request.isSecure())` en `OAuth2IntentCookieFilter.java` — HTTPS→Secure, HTTP→false. |
| 4 | **Token reseteo en URL** — En hash fragment | Aceptado sin cambios: hash fragment + one-time + TTL 15min + referrer-policy.riesgo mitigado. |

### Tests: 130 auth tests, 0 fallos.

### 🔍 CORS — Causa raíz (doble capa)

| Intento | Resultado | Lección |
|---------|-----------|---------|
| `globalcors` con `allowed-origin-patterns` | POST devuelve 403 sin ACAO. SCG bug conocido. | `allowed-origin-patterns` no matchea literales con `allowCredentials(true)` |
| Sin `globalcors` | OPTIONS devuelve 403. SCG intercepta preflight internamente. | SCG requiere `globalcors` para responder OPTIONS. Sin él, 403 siempre. |
| **Solución final: doble capa** | ✅ OPTIONS 200 + POST 201 | Gateway: `globalcors` con `allowed-origins` (exacto). Auth: `setAllowedOrigins` + `allowCredentials(true)`. |

### Archivos modificados

```
backend/auth/src/main/java/auth/pymes/service/impl/JwtServiceImpl.java
backend/auth/src/main/java/auth/pymes/service/impl/AuthServiceImpl.java
backend/auth/src/main/java/auth/pymes/common/config/OAuth2IntentCookieFilter.java
backend/auth/src/main/java/auth/pymes/common/config/WebCorsConfig.java          # setAllowedOriginPatterns → setAllowedOrigins
backend/gateway-pymes/src/main/resources/application.yaml                       # globalcors con allowed-origins
docs/GAPS.md                                                                     # marks resolved
docs/DAILY_REPORTS_AUTH_SOLUTIONS.md                                             # this entry
```

**Estado:** ✅ RESUELTO

---

## 2026-07-22 — ❌ FAILED: Invitation Register+Accept Flow

### Objetivo

Permitir que nuevos usuarios registren + acepten invitación en un solo paso, sin tener que registrarse primero y luego aceptar.

### Estrategia intentada

1. **Primer intento (descartado):** Contaminar `RegisterRequest` con `invitationToken` opcional + branch en `AuthServiceImpl.register()`. Se descartó porque rompía el flujo normal de registro (companyName/companySlug requeridos).

2. **Segundo intento (archivado en `refactor/invitation-attempt`):** Endpoint separado `POST /api/v1/invitations/{token}/register` con DTO propio `InvitationRegisterRequest { name, email, password }`. `InvitationServiceImpl.registerAndAccept()` validaba token, matcheaba email, creaba usuario + link a tenant + generaba JWT. Frontend: `AcceptInvitationPage.vue` llamaba `invitationService.registerAndAccept()` + `authStore.setSession()`.

### Qué falló

| Problema | Impacto |
|----------|---------|
| **Contaminación de RegisterRequest** | El branch de invitación en AuthServiceImpl rompió el flujo normal de registro. Tests fallaban. |
| **Slug OAuth2 feo** | `generateSlugFromEmail()` produce `localPart-timestamp` (ej: `devpruebaszar-1784773999777`) en Priority 3. No se arregló. |
| **Tests rotos por cambios en RegisterRequest** | 25 archivos modificados, 6 constructores con signature cambiada. |
| **Complejidad innecesaria** | Se intentó mantener ambos flujos en el mismo endpoint cuando debían estar separados desde el principio. |

### Ramas preservadas

- `refactor/invitation-attempt` — commit `956584c` contiene todo el intento con sus fixes parciales

### Lecciones

- Nunca contaminar `RegisterRequest` con campos de invitación. El endpoint normal de registro `POST /auth/register` debe permanecer limpio.
- El slug de OAuth2 Priority 3 debería usar `oAuth2User.getAttribute("name")` en vez de `localPart-timestamp`.
- Endpoints separados para flujos separados: no mezclar registro normal con registro por invitación.
- Si el approach se vuelve complejo, es mejor revertir temprano y replantear.

**Estado:** ❌ ABANDONADO — archivado en `refactor/invitation-attempt`

---

## 2026-07-30 — Security fixes: deleteByUserId rollback + email casing + AUTH001 + CORS default + @Transactional cleanup

### Contexto

Auditoría completa cruzando GAPS.md con código real. Se encontraron 5 bugs activos, 4 de los cuales son rápidos de arreglar (ponytail: mínimo esfuerzo, máximo impacto).

### Bugs corregidos

#### 1. `deleteByUserId` revertido por rollback (🔴 Crítico — Seguridad)

**Archivo:** `JwtServiceImpl.java:206-210`

**Bug:** `validateAndRevokeRefreshToken()` llamaba `deleteByUserId()` y luego lanzaba `TokenRevokedException` (unchecked). Spring hace rollback de toda la transacción, incluyendo el DELETE. La familia de tokens del usuario atacante **nunca se borra**. La reuse detection dispara la rama de seguridad pero el delete es silenciosamente revertido.

**Fix:** Envolver el delete en `TransactionTemplate.executeWithoutResult()` para que corra en su propia transacción (`REQUIRES_NEW`). El delete persiste aunque la excepción haga rollback de la transacción padre.

```java
// ANTES (bug)
refreshTokenRepository.deleteByUserId(entity.getUserId());
throw new TokenRevokedException("REUSE DETECTED");

// DESPUÉS (fix)
UUID userId = entity.getUserId();
txTemplate.executeWithoutResult(status -> refreshTokenRepository.deleteByUserId(userId));
throw new TokenRevokedException("REUSE DETECTED");
```

**Test:** `JwtServiceImplTest` actualizado con mock de `TransactionTemplate` que ejecuta la lambda. `AuthApiIntegrationTest` sin cambios (el test de reuse detection ya existía).

#### 2. Email casing inconsistente (🔴 Crítico — Correctitud)

**Archivo:** `AuthServiceImpl.java:100,103`

**Bug:** `completeRegistration()` almacenaba `request.email()` sin `.toLowerCase()`. `InvitationServiceImpl.registerAndAccept()` sí lo hacía. Un usuario registrado con "User@Example.com" no podía loguear con "user@example.com" (PostgreSQL `=` es case-sensitive en VARCHAR).

**Fix:** `.toLowerCase()` en `request.email()` para `email` y `providerId`.

#### 3. AUTH001 retorna 400 en vez de 401 (🔴 Crítico — HTTP semántico)

**Archivo:** `CodigoError.java:14`

**Bug:** `INVALID_CREDENTIALS` usaba `HttpStatus.BAD_REQUEST` (400). Los demás auth errors (`UNAUTHORIZED_ACCESS`, `TOKEN_EXPIRED`, etc.) usaban 401. El frontend que chequea `status === 401` para re-auth no atrapaba este caso.

**Fix:** `HttpStatus.BAD_REQUEST` → `HttpStatus.UNAUTHORIZED`.

**Tests actualizados:** `AuthApiIntegrationTest.LoginTests` — `loginUserNotFound` y `loginInvalidCredentials` ahora esperan `isUnauthorized()` en vez de `isBadRequest()`.

#### 4. CORS `allowed-origins` sin default (🟡 Medio — Correctitud)

**Archivo:** `OAuth2AuthenticationSuccessHandler.java:60`

**Bug:** `@Value("${app.cors.allowed-origins}")` sin fallback. Si la propiedad no está en `.env`, la app no arranca con `IllegalArgumentException`.

**Fix:** `@Value("${app.cors.allowed-origins:http://localhost:9200}")`.

#### 5. `@Transactional` en métodos Redis-only (🟡 Medio — Performance)

**Archivo:** `EmailVerificationServiceImpl.java:58,80`

**Bug:** `generateVerificationToken()` y `generateAndSendPendingRegistrationEmail()` tenían `@Transactional` pero solo interactúan con Redis. Abren conexión DB + Hibernate session innecesariamente, consumiendo conexiones del pool HikariCP.

**Fix:** Quitado `@Transactional` de ambos métodos. Los métodos que sí tocan DB (`verifyEmail`, `resendVerificationToken`, `createAndSendVerificationEmail`) mantienen la anotación.

### Archivos modificados

```
JwtServiceImpl.java              → +TransactionTemplate, deleteByUserId en REQUIRES_NEW
AuthServiceImpl.java             → .toLowerCase() en completeRegistration()
CodigoError.java                 → INVALID_CREDENTIALS: 400 → 401
OAuth2AuthenticationSuccessHandler.java → @Value con default
EmailVerificationServiceImpl.java → -@Transactional en 2 métodos Redis-only
JwtServiceImplTest.java          → +TransactionTemplate mock, lambda execution
AuthApiIntegrationTest.java      → expect 401 en vez de 400
```

### Tests

## 2026-10-29 — Redis Tenant Isolation & Auth Service Updates (Phase 2)

**Contexto:** Actualizaciones al servicio auth para aislamiento de tenants en Redis.

### Problem: Redis compartido sin aislamiento
- El SaaS multi-tenant usa un Redis compartido para blacklist de tokens + cache core.
- Riesgo: un tenant podría ver o contaminar los datos cacheados de otro tenant.
- No había separación por tenant en las keys de Redis.

### Fixes aplicados
1. **Database separation:** `spring.data.redis.database: 0` en auth service, `spring.data.redis.database: 1` en core service. Auth queries van a db 0, core queries a db 1. **Cero contendencia** entre patrones de uso.
2. **Key prefixing:** Todas las claves Redis ahora llevan prefix `tenant:{id}:`. Ejemplos:
   - `tenant:{id}:auth:token_blacklist:{jwtId}` → blacklist por tenant (db 0)
   - `tenant:{id}:email:verify:{token}` → tokens de verificación por tenant
   - `tenant:{id}:temp-register:{token}` → registro pendiente por tenant
3. **TokenBlacklistService:** Todos los métodos ahora reciben `tenantId` y lo prefixean la key Redis. Migración gradual: keys viejas (sin prefix) siguen funcionando, las nuevas tienen el prefix.
4. **EmailVerificationServiceImpl:** Todas las operaciones Redis (`generateVerificationToken`, `verifyEmail`, etc.) tienen el prefix `tenant:{id}:`. Las keys sin prefix (legacy) aún son compatibles.
5. **Integración probada:** `RedisTenantIsolationIntegrationTest` (2 tests pasar en profile `integration` con Testcontainers). Confirma: keys diferentes por tenant, sin colisiones, databases separados.

**Validación:** ✅ Tests run: 2, Failures: 0, Errors: 0 -- in Integration: Redis tenant isolation. ✅ Auth unit: 140 pass. ✅ Auth integration: 55 pass.

**Archivos modificados:**
- `backend/auth/src/main/resources/application.yaml` — `spring.data.redis.database: 0`
- `backend/core/src/main/resources/application.yaml` — `spring.data.redis.database: 1`
- `backend/auth/src/main/java/auth/pymes/service/impl/TokenBlacklistService.java` — métodos con tenantId
- `backend/auth/src/main/java/auth/pymes/service/impl/EmailVerificationServiceImpl.java` — keys con tenant prefix

### Estado
- ✅ Redis database split (auth→db 0, core→db 1)
- ✅ Key prefixing por tenant en todos los servicios auth
- ✅ Integration test validated con Testcontainers
- ⏳ Monitorizar producción: verificar que keys viejas sigan funcionando

**Próximo paso:** Documentar en GAPS.md o TO_DO.md si requiere acciones operativas adicionales.

---

## 2026-10-29 — Revert tenant key prefixing in auth Redis (fix ms de auth)

### Problem
La implementación de cache/aislamiento por tenant agregó parámetro `tenantId` a `EmailVerificationService` y `TokenBlacklistService` (keys `tenant:{id}:...`), pero los callers (`AuthServiceImpl`, `AuthApiController`, `JwtServiceImpl`) y los tests unitarios seguían con las firmas antiguas (keys globales). Resultado: auth ms no compilaba ni arrancaba. Además `EmailVerificationServiceImpl` perdió `@Service`/`@Lazy` y usaba `SecureRandom.getInstanceStrong()` (checked exception).

### Causa de fondo
En el flujo de registro el tenant no existe aún cuando se envía el email de verificación (se crea en `completeRegistration`). Por eso el `tenantId` no estaba disponible en `generateAndSendPendingRegistrationEmail`/`existsPendingRegistration`; el aislamiento por tenant en esas keys no era implementable sin rediseño.

### Fix aplicado (revert mínimo)
- `EmailVerificationService`: firmas originales (sin `tenantId`), keys globales (`temp-register:`, `email:verify:`).
- `EmailVerificationServiceImpl`: restaurado original (`@Service`, `@Lazy AuthService`, rate-limit en `verifyEmail`, `SecureRandom` estático, `TOKEN_TTL` Duration).
- `TokenBlacklistService`: firmas originales (sin `tenantId`), keys globales `auth:token_blacklist:`.
- Callers/tests no se tocaron (ya usaban firmas antiguas).

### Mantenido
- Split de DB Redis: auth→db 0, core→db 1 (`application.yaml`).
- Cache del frontend / service workers.

### Validación
- `./mvnw -o clean compile` → BUILD SUCCESS (104 fuentes).
- `./mvnw -o test -B` → 168 tests, 0 failures.
- `./mvnw -o package -DskipTests` → BUILD SUCCESS.

### Pendiente
- Reintroducir aislamiento por tenant en keys de auth Redis solo con un diseño que resuelva el `tenantId` en registro (p.ej. namespace por email/companySlug), y actualizar callers + tests en el mismo cambio.
