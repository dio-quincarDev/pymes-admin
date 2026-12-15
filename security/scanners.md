# Escáneres en CI (Fase 2)

Dos escáneres complementarios corren en `.github/workflows/ci.yml` sobre cada push a
`feature/**`, `develop` y `main`, y en cada PR a `develop`/`main`. Semgrep sigue siendo
**informativo**; Trivy mantiene el reporte informativo del repo completo y, además, **bloquea**
el merge si aparece un hallazgo HIGH/CRITICAL nuevo en las **dependencias directas** de
`backend/` (ver *Limitaciones*).

## Qué corre

### Semgrep

- `semgrep==1.188.0`, reglas `p/java` y `p/security-audit` sobre `backend/`.
- Análisis estático (SAST): inyección, criptografía débil, deserialización, XSS, etc.
- El paso de escaneo usa `continue-on-error: true`, así que un hallazgo o un fallo del escáner
  no pone el CI en rojo.
- Resultado en el artefacto `semgrep-sarif`.

### Trivy

- `aquasecurity/trivy-action` v0.36.0, `scan-type: fs`.
- `scanners: vuln,misconfig`, severidad `HIGH,CRITICAL`.
- `vuln` resuelve las dependencias declaradas en los `pom.xml`; `misconfig` revisa Dockerfiles
  y `docker-compose*.yml`.
- `exit-code: '0'` y `limit-severities-for-sarif: true`: el reporte solo trae HIGH/CRITICAL y no
  falla el job.
- Resultado en el artefacto `trivy-sarif`.
- Un segundo paso `Gate backend (bloqueante)` escanea solo `backend/` con `exit-code: '1'`
  e `ignore-unfixed: true`: un CVE sin versión corregida no frena un deploy. Sin caché Maven,
  Trivy solo resuelve dependencias directas: ese es el alcance real del gate (la limitación
  aplica solo a `vuln`; `misconfig` revisa todos los Dockerfiles).
- `.trivyignore` en la raíz lista las excepciones aceptadas con su justificación; el gate la
  aplica vía `trivyignores`. El paso informativo sigue reportando el repo completo (npm y
  `docker-compose*.yml` incluidos), así que el SARIF no pierde visibilidad.

## Cómo leer los resultados

En la corrida de Actions: **Artifacts** → `semgrep-sarif` o `trivy-sarif`. El resumen del job
muestra el conteo total. Para listar hallazgos sin abrir el SARIF:

```bash
jq -r '.runs[].results[] | "\(.ruleId) \(.level) \(.locations[0].physicalLocation.artifactLocation.uri)"' semgrep.sarif
jq -r '.runs[].results[] | "\(.ruleId) \(.level) \(.locations[0].physicalLocation.artifactLocation.uri)"' trivy.sarif
```

## Reproducir en local

```bash
pip install semgrep==1.188.0
semgrep scan --config=p/java --config=p/security-audit backend/

docker run --rm -v "$PWD:/src" aquasec/trivy:latest fs /src \
  --scanners vuln,misconfig --severity HIGH,CRITICAL

# Reproducir el gate (sin montar ~/.m2, igual que CI: deps directas)
docker run --rm -v "$PWD:/src" aquasec/trivy:latest fs /src/backend \
  --scanners vuln,misconfig --severity HIGH,CRITICAL --ignore-unfixed \
  --ignorefile /src/.trivyignore --exit-code 1
```

## Línea base (2026-12-05)

Primera corrida sobre `feature/security-scanners`: **2 hallazgos de Semgrep y 36 de Trivy**
(HIGH/CRITICAL). El runner no tenía caché Maven, así que Trivy solo resolvió dependencias
directas; con `~/.m2` local, el árbol completo da ~196.

### Semgrep: 2 falsos positivos

- `http-response-splitting` en `OAuth2IntentCookieFilter`: el valor de la cookie viene del
  request, pero Tomcat rechaza CRLF en headers → no explotable.
- `no-direct-response-writer` en `IdempotencyFilter`: escribe un JSON cacheado previamente,
  no contenido del usuario → no es XSS.

### Trivy: 36 (deps directas), clasificados por riesgo real

- **Grave, corregido:** JasperReports 7.0.4 → CVE-2026-6009 (deserialización → RCE).
  Bump a 7.0.7.
- **Medio, corregido:** pgjdbc 42.7.5 (auth) y 42.7.10 (core) → CVE-2026-54291 (downgrade de
  la autenticación SCRAM). Bump a 42.7.12.
- **Bajo, corregido (2026-12-14):** Spring Boot actuator → CVE-2026-22731/22733
  (bypass en endpoints de health). Auth: parent 3.4.3 → 3.5.14; gateway: 3.3.10 → 3.5.14 +
  Spring Cloud 2023.0.1 → 2025.0.0 (verificados con las suites completas; en gateway, un
  test extra afirma que las 3 rutas del yaml bindean — un boot con rutas huérfanas sería
  un gateway vacío en silencio). El bump de gateway exigió migrar claves: rutas y cors a
  `spring.cloud.gateway.server.webflux.*` (el namespace corto quedó deprecado con mapeo
  temporal) y `management.*enabled*` a `access: READ_ONLY` (Boot 3.5 ignora las viejas
  por tipo incompatible). `.trivyignore` quedó vacío.
- **npm, cerrado por alcance (2026-12-15):** de los ~58 avisos, al bundle del PWA llegaban
  **tres**, no uno — corregidos todos con `npm update` dentro del rango semver:
  **axios** 1.13.6 → 1.22.0 (prototype pollution), **quasar** 2.18.6 → 2.36.0 (4 avisos;
  2 aplican al SPA: prototype pollution en `extend()` y DOM clobbering en `openURL()`; los
  otros 2 son SSR-only) y **vue-i18n** 11.3.0 → 11.5.0 (`@intlify` XSS en escapeParameter).
  Verificado: `npm audit --omit=dev` 13 (1 crítica) → 6 (0 críticas), 81 tests, build PWA.
  Los 6 restantes no llegan al cliente y quedan aceptados: `@vue/server-renderer` (SSR
  only), nanoid/picomatch/postcss (toolchain de build), `yaml` vía vue-router (no
  importado en runtime). El `npm audit fix` completo se probó y se revirtió: arrastra
  vite 7→8 y el dedupe de esbuild 0.27, que rompe el paso InjectManifest del SW de
  app-vite 2.4.1. La salida real es un refresh deliberado de la toolchain (app-vite 3.x +
  vite 8 + esbuild 0.28), tarea propia — no un lote automático.

Los fixes de JasperReports y pgjdbc se aplicaron en `07d1b41`, junto con el borrado del
fallback `tenantId` del `IdempotencyFilter` (código fósil del flujo OAuth previo al Lab 1).

### Pendientes que salieron de la línea base

1. Quitar `?tenantId=` de los tres POST del frontend (`factura.service.ts`,
   `prestamo.service.ts`, `producto.service.ts`): el backend ya lo ignora, pero un store
   desincronizado provoca un 403 "Tenant ID mismatch".
2. ~~Trivy bloqueante solo para backend, con `ignore-unfixed: true`~~ → cerrado: gate de
   backend con `.trivyignore` justificado (ver *Qué corre*), limitado a deps directas.
3. ~~Lote de dependencias npm~~ → cerrado por alcance (2026-12-15): axios + quasar + vue-i18n
   (los tres con impacto en bundle) corregidos con `npm update` dentro del rango semver;
   el resto clasificado dev/build/SSR-only y aceptado. Salida real: refresh de toolchain
   (app-vite 3.x) como tarea propia.
4. ~~Bump del parent Spring Boot en auth y gateway (PR propio)~~ → cerrado (2026-12-14):
   auth 3.5.14, gateway 3.5.14 + Cloud 2025.0.0; `.trivyignore` vacío.
5. SCA completo: cachear `~/.m2` + `dependency:go-offline` en el job Trivy, re-baseline
   (~196) y bumps de parents; recién entonces el gate cubre el árbol completo.

No son un laboratorio: son mantenimiento de la Fase 2 y se cierran como commits o PRs normales.

## Criterio para pasar a bloqueante

La decisión se toma con la línea base, no antes:

1. Acumular al menos 3 corridas y clasificar cada hallazgo como verdadero o falso positivo.
2. Bloquear solo lo que tenga **cero falsos positivos conocidos** y un dueño claro.
3. Semgrep: pasar a `--error` con las reglas que queden tras curar el ruido. Los falsos
   positivos justificados se marcan con `nosemgrep` y un comentario con el motivo.
4. Trivy: pasar a `exit-code: '1'` solo con `ignore-unfixed: true`; un CVE sin versión
   corregida no debe frenar un deploy. Las excepciones aceptadas se documentan en
   `.trivyignore` con su justificación. Ojo: `ignore-unfixed` solo no alcanzó en la
   línea base — los 2 CVE de actuator tienen fix (3.5.12) y tuvieron que ir al ignore
   con el bump del parent Boot como condición de salida.
5. Todo cambio a bloqueante va en su propio PR, para que el equipo sepa que el CI ahora
   puede detener merges.

## Limitaciones

- Semgrep no entiende el contexto de negocio ni el aislamiento multi-tenant; por eso no vio
  los hallazgos del [Lab 1](audit-tenant-isolation.md). Los escáneres complementan la
  auditoría, no la sustituyen.
- Trivy escanea el sistema de archivos: no construye imágenes ni ejecuta el stack. Eso queda
  en el CD.
- El análisis de `pom.xml` en CI es parcial: Trivy avisa `Dependency version cannot be
  determined. Child dependencies will not be found.` y solo resuelve dependencias directas
  (el runner no tiene caché Maven). El gate cubre ese subconjunto; poblar `~/.m2` en CI
  destapa el árbol completo y exige antes el bump de parents de auth y gateway.
- Lo que sigue siendo informativo (Semgrep y el reporte completo de Trivy) no implica
  ausencia de hallazgos: un CI verde no exime de mirar los artefactos. El gate de backend
  garantiza que no entre un HIGH/CRITICAL nuevo sin justificar en `.trivyignore` **solo
  sobre las dependencias directas** que Trivy resuelve.
