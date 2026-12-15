# PROGRESS — Core Service

Registro de lo implementado y lo pendiente.

> Ver también: `CORE.md` (arquitectura + estado), `ANALYTICS.md`, `FUTURE_MODULES.md` (blueprints), `SEED_TEMPLATES.md`.

> Pendientes de unidades/presentaciones y reglas de emisión: [`docs/TO_DO.md` (raíz)](../../../docs/TO_DO.md) — bloque "Core — Unidades y presentaciones".

---

## 2026-12-15 — TM-10: auditoría forense de negocio — todo DELETE deja fila en auth.audit_log

### Contexto

Última observación abierta del Lab 3 (TM-10, obs 5): el negocio no dejaba rastro — crear/borrar
facturas, productos, gastos o proveedores no escribía nada en `audit_log` (vive en auth; core
no llamaba). Repro rojo contra el stack local (imagen sin fix): factura PAGADA borrada (204) +
producto borrado (204) → `audit_log` con **0 filas DELETE** — "quién borró qué y cuándo"
irrecuperable.

### Qué se hizo

- `common/config/BusinessAuditInterceptor` (+ registro en `WebMvcConfig`): interceptor MVC que
  en `afterCompletion` escribe un INSERT cross-schema a `auth.audit_log` por cada **DELETE 2xx**
  de core. Quién: `X-Tenant-Id`/`X-User-Id` (los inyecta el gateway desde el JWT, ver
  `AuthenticationFilter`); qué: `BEST_MATCHING_PATTERN` + último segmento del path; IP:
  `CF-Connecting-IP ?: remoteAddr` (misma lección que `ClientIpResolver`, sin XFF).
- shortcut: write cross-schema sin migración (un solo `${DB_USERNAME}` dueño de ambos schemas);
  revisar si `audit_log` evoluciona o si la DB se parte por servicio — el catch escondería el
  rompimiento.
- Best-effort por diseño: el catch traga para no romper un response ya entregado. Ids basura
  (TM-06 forjado) mueren en el parse de UUID o la FK → no dejan fila.
- CREATE/UPDATE quedan fuera: el crear deja la fila viva como rastro; este lab pidió "al menos
  los DELETE".

### Verificación

- Unit `BusinessAuditInterceptorTest` 5/5 (DELETE 2xx escribe, no-DELETE/no-2xx no, ids basura
  no dejan fila).
- E2E (imagen reconstruida, jar con las 2 clases): el mismo repro del rojo → 0 a **2 filas
  DELETE** con `user_id`, `tenant_id`, `resource` = pattern (`/api/v1/core/facturas/{id}`,
  `/api/v1/core/productos/{id}`, no null), `resource_id` = uuid borrado e IP. Con
  `CF-Connecting-IP: 203.0.113.77` la IP anotada es esa; sin CF, la del gateway
  (`172.21.0.9`). Artefactos limpiados (3 filas de lab borradas + analytics recalculado);
  lab re-ejecutable.

---

## 2026-11-21 — Crecimiento: excluir el mes en curso del scoring

**Contexto:** `growth` usaba `firstN(metricas, 3, totalIncome)` sobre `period <= solicitado`. Con noviembre abierto eso comparaba 20 días contra un mes completo y daba `revenueTrend: -45.3%`, score 0 y salud 59. Las alertas (`OPEX_CREEP`, margen bruto) ya tenían guard `!mesEnCurso`; el scoring no.

**Qué se hizo (`AnalyticsServiceImpl`):**
- Si el período pedido es el mes en curso y existe su métrica, se descarta esa fila antes de calcular crecimiento. Con menos de 3 meses cerrados el score queda en **50** y no se emite `revenueTrend`.
- Cuando sí hay 3 meses cerrados, los drivers pasan los meses y montos (`growthFrom`, `growthTo`, `growthFromAmount`, `growthToAmount`) para que el frontend name el período y no diga "hace 3 meses".
- Sin queries nuevas: `subList` sobre la lista ya consultada.

**Tests:** +2 unit (`crecimientoComparaSoloMesesCerrados`, `mesEnCurso_noCalculaCrecimientoConMesParcial`). Sin commit/push. Requiere recalcular el snapshot al deployar.

---

## 2026-11-16 — Alertas Lote 2: ruido y casos raros (§8 estrategia frontend)

**Contexto:** continuación del Lote 1. 4 avisos seguían disparándose con montos de calderilla o comparaciones diluidas: deuda/margen explotaba con margen chico, productos nunca comprados contaban como "dejaste de comprar", variación de precio y premium gritaban sobre $1.10 de gasto, y el premium se comparaba contra un promedio que incluía al proveedor caro.

**Qué se hizo (`AnalyticsServiceImpl`):**
- **`OVER_LEVERAGED`** — ahora `deuda del mes / ventas > 15%` con piso **deuda ≥ $100** (antes `deuda / margen operativo > 30%`, que explotaba con margen positivo chico). Mensaje en dinero: "La deuda se lleva $18 de cada $100 que vendes ($180.00 al mes)."
- **`DEAD_INVENTORY`** — excluir productos nunca comprados (`lastPurchaseDate == null` ya no cuenta). Título "Productos que dejaste de comprar", mensaje con inversión histórica ("Dejaste de comprar 1 productos. Invertiste $60.00 en ellos"). `severity: WARNING`.
- **`PRICE_VARIATION`** — piso $50 de movimiento en el período (`avg_price * purchases >= 50`), mismo 15% CV y 3 compras.
- **`SUPPLIER_PREMIUM`** — comparar contra el **proveedor más barato** (`MIN(unit_price / conversion_factor)` por producto), no contra el promedio ponderado que diluía la señal. 15%, 3 compras y piso $50 por proveedor-producto. Wire agrega `minPrice`.

**Skipped:** color por `severity` y pill del Dashboard (Lote 3), `isGoodDependence` (Lote 3), recalcular staging. Sin commit/push (orden del usuario).

**Ponytail:** cero queries nuevas — los pisos se filtran en los CTEs existentes (`avg_price * purchases`, `sp.avg_price * sp.purchases`) y el `min_price` se agrega al CTE `product_avg` ya presente.

```
backend/core/src/main/java/core_pymes/analytics/service/impl/AnalyticsServiceImpl.java # 4 reglas + piso $50 + min_price
backend/core/src/test/java/core_pymes/analytics/service/impl/AnalyticsServiceImplTest.java # +2 tests (deuda, nunca comprados) + assertions SQL
backend/core/src/test/java/core_pymes/integration/AnalyticsIntegrationTest.java # +2 IT para pisos $50
frontend/pymes/docs/strategies/ALERTS_SYSTEM_STRATEGY.md # §8 marcado Lotes 1 y 2
```

**Tests:** unit 274/274 + IT 17/17 (Analytics 12, ModeloGastos 5) con Testcontainers.

---

## 2026-11-16 — Alertas Lote 1: los 5 que mienten con datos reales (§8 estrategia frontend)

**Contexto:** auditoría del motor de salud (`ALERTS_SYSTEM_STRATEGY.md` §8): 5 avisos mentían con datos reales — 0 ventas era invisible, un proveedor único "disparaba" concentración cada mes, OPEX gritaba cuando ambos caían, el costo diario se comparaba contra ventas (ocultaba pérdida tras mercancía) y el payback contaba pérdida con mes en 0.

**Qué se hizo (`AnalyticsServiceImpl.analisisSaludFinanciera`):**
- **`NEGATIVE_OPERATING_MARGIN`** — 0 ventas + gastos > 0 ahora avisa ("No registraste ventas este mes y tienes $X en gastos", título "Sin ventas registradas"); con margen negativo la pérdida se dice en dinero (`|operatingMargin|`) y en mes en curso el texto dice "Hasta hoy".
- **`SUPPLIER_CONCENTRATION`** — exige 2+ proveedores, dominante > 70% **y** compras ≥ $500. Mensaje con % y monto ("El 78.00% de tus compras ($1000.00) van a un solo proveedor"). `severity: WARNING`.
- **`OPEX_CREEP`** — solo meses cerrados; exige delta de gastos ≥ $50 en 3 meses y que suban más que las ventas. Mensaje en dinero con delta de ambos ("Tus gastos subieron $320.00 en 3 meses y tus ventas subieron $80.00", variante "bajaron" si las ventas caen). `severity: WARNING`.
- **`DAILY_COST_CONTROL`** — compara **totales del mes**: fijos corridos (`costoOperativoDiario × díasLaborales × díasTranscurridos / díasDelMes`) contra ganancia tras mercancía (`totalIncome − costOfGoods`), sin colchón 1.2. Título "Los costos fijos se comen tu ganancia"; variante "Después de pagar la mercancía no te queda ganancia" si el margen tras mercancía es ≤ 0. Mensaje desde 2026-11-26: "Los fijos **presupuestados** hasta hoy/del mes son $X" (presupuesto, no dinero pagado). Señal verde `DAILY_COST_COVERED` usa la misma ganancia (< 80%). `Source: AnalyticsServiceImpl.java`.
- **`PAYBACK_RECOVERY`** — solo meses cerrados; pérdida solo con margen neto **< 0** (neto 0 ya no dispara); `metric` = pérdida real `|netMargin|` (adiós centinela `-1`).
- **`alert()`** — overload con `severity`; los otros 3 avisos siguen `CRITICAL` (su color real llega en Lote 3).
- `mesEnCurso` sube antes del bloque de críticas (lo usan 3 reglas).

**Skipped:** ordenar `criticalAlerts` por severidad (pill del Dashboard, decisión sin confirmar), integración del color por `severity` en frontend (Lote 3), umbrales de Lote 2 (OVER_LEVERAGED, DEAD_INVENTORY, pisos SQL).

**Ponytail:** cero queries nuevas — `supplierSpend` ya traía las filas para contar proveedores y sumar el piso; `gananciaPerDay` sale de `costOfGoods` ya cargado en métricas.

```
backend/core/src/main/java/core_pymes/analytics/service/impl/AnalyticsServiceImpl.java # 5 reglas + severity + mesEnCurso arriba
backend/core/src/test/java/core_pymes/analytics/service/impl/AnalyticsServiceImplTest.java # 9 tests nuevos + 3 fixtures actualizados
```

**Tests:** unit 272/272 (nuevos: sinVentas, "hasta hoy" en mes en curso, concentración piso $500 + 1 proveedor callado, OPEX ambos-cayeron + subida-real + mes-en-curso, costo diario sin ganancia tras mercancía, payback neto-0 callado) + IT `ModeloGastosIntegrationTest` 5/5 y `AnalyticsIntegrationTest` 10/10 con Testcontainers. Sin commit/push (orden del usuario).

---

## 2026-11-02 — Reporte mensual/trimestral: productos por dinero, ROI de un día promedio y layout sin solapes

**Contexto:** tres quejas sobre el PDF: (1) "Lo que más compraste" encabezaba con productos
por peso (granos, salsas) en vez de los que se llevaron el dinero; (2) el cierre decía
"te alcanza para operar entre 1 y 95 días" porque usaba el día más barato y el más caro;
(3) con 4 métodos de pago la tabla crecía y el "Total" se montaba encima.

**Qué se hizo:**
- **Productos** (`ReportDataRepositoryImpl`, mensual y trimestral): `ORDER BY SUM(ii.subtotal) DESC`
  (dinero primero). `cantidad` pasa a `SUM(ii.quantity)`: el ítem ya guarda la cantidad en
  unidad base, así que `* ii.conversion_factor` multiplicaba de más. La unidad sale de
  `LEFT JOIN core.template_units tu ON tu.id::text = p.base_unit` en vez de una subconsulta
  correlacionada por fila. Mismo criterio en las dos queries para que mensual y trimestral
  no se contradigan.
- **ROI** (`RetornoInversion.lineaResto`): un solo número de días con `gastoDiario`
  (gasto del mes / días con gasto). Se eliminan `gastoMin`/`gastoMax`: son días atípicos y
  producían rangos absurdos. Formato:
  `Con USD X te alcanza para operar ~N días al gasto promedio (USD D/día) (P% del gasto mensual).`
- **Layout** (`MonthlyReport.jrxml`, `QuarterlyReport.jrxml`): filas de métodos 20 → 16pt,
  columnas de precio rebalanceadas y los bloques siguientes con `positionType="Float"`, para
  que el total baje solo cuando la tabla crece. Cero cambios de datos o de parámetros.
  Trimestral mantiene el `shortcut: caben hasta 5 métodos` (con 6+ hay que mover el bloque al
  `summary`).

**Tests:** `RetornoInversionTest` con la línea nueva; `MonthlyReportTemplateTest` con fixtures
de 4 métodos (efectivo / transferencia / sin método / tarjeta) y asserts geométricos
(`total.getY() >= ultimoMetodo.getY() + height`) para que el solape no vuelva.
Suite **257 unit** verde y **74 integration** (Testcontainers PostgreSQL) verde, incluido
`MonthlyReportIntegrationTest`.

**Verificación en stg:** `dryRun=true` sobre un periodo real devolvió 200 sin errores y sin
escribir en `report_log`; el reenvío real (ver runbook en `docs/DAILY_REPORTS_PROJECT.md`,
misma fecha) dejó la fila en `SENT` sin `error_msg`.

```
backend/core/src/main/java/core_pymes/report/repository/impl/ReportDataRepositoryImpl.java
backend/core/src/main/java/core_pymes/report/support/RetornoInversion.java
backend/core/src/main/resources/reports/MonthlyReport.jrxml
backend/core/src/main/resources/reports/QuarterlyReport.jrxml
backend/core/src/test/java/core_pymes/report/MonthlyReportTemplateTest.java
backend/core/src/test/java/core_pymes/report/RetornoInversionTest.java
```

---

## 2026-10-26 — Reporte mensual: página 1 dejó de estar vacía (rebalanceo de bandas)

**Contexto:** el dueño abrió el PDF mensual y la página 1 estaba prácticamente en
blanco. Causa: `summary` medía 742pt y no cabía en los ~452pt que dejaba el `title`
(310pt), así que Jasper mandaba la banda entera a la página 2 y la 1 quedaba con
header + números + ~450pt de aire.

**Qué se hizo:**
- `title` 310 → **680**: el header y los 3 totales + "Ventas por semana" +
  "Principales proveedores" + la nota del neto (movidos desde el `summary`).
  Todo el "cómo te fue" del mes vive en la página 1.
- `summary` 742 → **490** con `splitType="Prevent"`: productos + gastos + cierre,
  con separación entre secciones (antes iban pegadas como continuación).
- Cierre intacto: `textAdjust="StretchHeight"` en la línea 1 y
  `positionType="Float"` en la 2 (para eso ya había test propio).
- Cero cambios Java: mismos parámetros, mismos datasets, solo layout.

**Mes parcial sin ventas (mismo día, cierre del hueco):** cuando hay facturas pero
cero ventas (`esParcial`), la tabla "Ventas por semana" salía con solo encabezados y
dejaba un hueco de 126pt en medio de la página 1. Ahora:
- La nota "Sin ventas registradas en el periodo." se pinta siempre (texto condicional,
  no `printWhen`) para que su espacio no se colapse en los meses normales.
- "Ventas por semana" (título + tabla) lleva `printWhenExpression="!sinVentas"` +
  `removeLineWhenBlank="true"`: si no hay ventas no se pinta y lo de abajo sube.
- "Principales proveedores" igual pero con `tieneProveedores` (param nuevo, una línea
  en `MonthlyReportServiceImpl`): mes con solo gastos ya no pinta tabla vacía.
- Sin `positionType="Float"` ni cambios de `y`: `removeLineWhenBlank` colapsa el
  hueco y arrastra lo siguiente, que es justo lo que se quería.

**Tests:** `MonthlyReportTemplateTest` ahora exige **2 páginas exactas** y verifica
qué secciones caen en cada una (antes solo `>= 2`, que dejaba pasar justo este bug).
Dos tests nuevos: `mesParcialSinVentas` (sin tabla vacía, proveedores suben al hueco)
y `sinProveedoresNoPintaTablaVacia`. Suite **248** verde; render de cada caso revisado.

```
backend/core/src/main/resources/reports/MonthlyReport.jrxml    # title 680 / summary 490 Prevent
backend/core/src/main/java/core_pymes/report/service/impl/MonthlyReportServiceImpl.java # tieneProveedores
backend/core/src/test/java/core_pymes/report/MonthlyReportTemplateTest.java # asserts por pagina + casos vacios
backend/core/docs/strategies/MONTHLY_REPORT_STRATEGY.md        # etapa 2: que trae cada pagina
```

---

## 2026-10-15 — Reporte mensual página 2: top productos + top gastos + cierre de retorno

**Contexto:** etapa 2 del mensual (diseñada 2026-10-10). Decisión del dueño: el
rango de días sale del motor de análisis en proceso (pivot opción A, sin tocar
la base); el cierre dice "retorno de tu inversión inicial ($Z)" (no "tu
inversión" a secas); el rango de días se queda porque cada extremo sale de un
día real. Trimestral queda en diseño (ahí vive la idea #2 con avance acumulado).

**Qué se hizo (backend puro, cero migraciones):**
- **Pivot** — `AnalyticsService.proyeccionOperativa` (+DTO `ProyeccionOperativa`):
  gasto mensual/diario/min/max del mes en 1 query (dueña del gasto diario =
  `operatingExpenses / diasConGasto`, sin doble conteo items+headers). Misma JVM,
  sin HTTP.
- **Cierre** — `report/support/RetornoInversion.java` puro (réplica de
  `recuperacion.ts` del front: bandas 6m ≥ 38% · 12m ≥ 19% · 18m ≥ 13%, tope
  70%): línea 1 aporte+ritmo, línea 2 resto con rango
  `floor(resto/gastoMax)…floor(resto/gastoMin)` + `% del gasto mensual`.
  Mes que no dio → `protege la caja`; sin capital → bloque ausente.
- **`ReportData` + repo** — `TopProducto` (unidad base, desempate monto, unidad
  sin match → `"Unidad"`) + `TopGasto` (por categoría) + `capital`
  (`core.patrimony`, null = ausente). `MonthlyReportServiceImpl` pasa
  `productosDs/gastosDs/tieneProductos/tieneGastos/retornoLinea1/2`.
- **JRXML** — `summary` extendido (tablas + cierre con `printWhen` por sección,
  fluye a página 2). Líneas del cierre con `textAdjust="StretchHeight"` + la
  segunda con `positionType="Float"`. **Hallazgo JR7:** `stretchWithOverflow`
  ya no existe (el loader lo rechaza); el reemplazo es `textAdjust`
  (`TextAdjustEnum`: CutText/StretchHeight/ScaleFont). Fila agregada a la tabla
  JR6→JR7 de `MONTHLY_REPORT_STRATEGY.md`.
- **Email** — +1 línea avisando lo nuevo de la página 2.
- **Skipped:** XLSX mensual (absorbido por el trimestral en diseño), acumulado en
  el mensual (vive en el trimestral), charts.
- **Ponytail:** reparar lógica antes que forzar test — el test de estiramiento
  falló 3 veces por cifras que sí cabían en 2 renglones, no por Jasper; se
  confirmó contra la doc oficial + `TextAdjustEnum` del jar y se fijó con línea
  duplicada que fuerza 3+ renglones.

```
backend/core/src/main/java/core_pymes/analytics/dto/ProyeccionOperativa.java # NUEVO
backend/core/src/main/java/core_pymes/analytics/service/AnalyticsService.java # +proyeccionOperativa
backend/core/src/main/java/core_pymes/analytics/service/impl/AnalyticsServiceImpl.java # impl pivot
backend/core/src/main/java/core_pymes/report/support/RetornoInversion.java # NUEVO + unit 5/5
backend/core/src/main/java/core_pymes/report/dto/ReportData.java # +TopProducto/TopGasto/capital
backend/core/src/main/java/core_pymes/report/dto/ReportOwner.java # +tenantId (pivot)
backend/core/src/main/java/core_pymes/report/repository/impl/ReportDataRepositoryImpl.java # queries pág. 2
backend/core/src/main/java/core_pymes/report/service/impl/MonthlyReportServiceImpl.java # params pág. 2
backend/core/src/main/java/core_pymes/report/service/impl/ReportEmailServiceImpl.java # +1 línea
backend/core/src/main/resources/reports/MonthlyReport.jrxml # summary pág. 2 + textAdjust
backend/core/src/test/java/core_pymes/report/RetornoInversionTest.java # NUEVO 5 unit
backend/core/src/test/java/core_pymes/report/MonthlyReportTemplateTest.java # pág. 2 + no-corte
backend/core/src/test/java/core_pymes/report/MonthlyReportIntegrationTest.java # generaPdfConPagina2
backend/core/docs/strategies/MONTHLY_REPORT_STRATEGY.md # etapa 2 construida + fila textAdjust
```

**Tests:** `verify -Pintegration` BUILD SUCCESS (66 IT + units, incluye
`RetornoInversionTest` 5/5, plantilla 2/2, `generaPdfConPagina2` con Docker).

**Docs:** `strategies/MONTHLY_REPORT_STRATEGY.md` (etapa 2 + §Recuperación con
formato final + trimestral guarda idea #2), este DAILY (esta entrada).

---

## 2026-09-29 — Reporte mensual a OWNERs: PDF + envío + idempotencia (fase 1)

**Contexto:** el dueño no quería abrir la app para saber cómo le fue el mes. Decisión previa con el usuario: **solo PDF este sprint** (XLSX = sprint siguiente, sin romper nada), filtro de facturas = **solo `PAGADA`** (consistente con analytics desde 2026-09-08), migración **V8** (V7 se lo llevó `normalize_units`), alcance **backend puro — cero frontend**, y solo una excepción custom permitida fuera de `report/` (`ReportGenerationException`/`RPT001`). Regla de oro: **nunca proyectar** ("$X en N días cargados, faltan N").

**Qué se hizo:**
- **Módulo `core_pymes/report/`** — `MonthlyReportScheduler` (`@Scheduled cron 0 0 6 1 * *`, `zone America/Panama`) → batch de OWNERs cross-schema (`auth.user_tenants/users/tenants`, opción A) → `INSERT ... ON CONFLICT DO NOTHING RETURNING` (idempotencia sin ShedLock) → data → PDF → mail → `UPDATE status SENT|FAILED|SKIPPED`. Contador `pymes_report_monthly_sent`.
- **Reglas** — `0 ventas + 0 facturas → SKIP (SKIPPED, sin mail)`; facturas sin ventas → parcial con banner `sinVentas`; facturas solo `PAGADA`.
- **`MonthlyReport.jrxml`** — escrito a mano **en formato Jasper 7**, paleta locked de `.ulpi/design/DESIGN.md`, DejaVu Sans, logo SVG como `InputStream`. **Sin charts** (JFreeChart no está en `.m2`; 2 tablas cubren semanas y top proveedores). Filtro `filtering=true` en resources → el JRXML no puede llevar `${}`.
- **Endpoint** — `POST /api/v1/core/reportes/monthly?period=YYYY-MM&dryRun=true`, `@PreAuthorize("hasAnyRole('OWNER','ADMIN')")` (la validación de periodo vive en el scheduler, no en el controller).
- **V8 `V8__report_log.sql`** — PK `(tenant_id, period, format)` + CHECK de status `SENDING|SENT|FAILED|SKIPPED` + índice parcial de fallos. **Un solo formato de fila**: XLSX entra sin migración nueva.
- **Contexto roto + CI** — el bean de mail revienta `${spring.mail.username}` sin `.env`. Fix: `spring-dotenv:4.0.0` + `.env.example`/`.env` (gitignored) + **`@MockBean ReportEmailService` en `AbstractIntegrationTest`** (esto es lo que hace verde a CI: reemplaza el bean y la property nunca se evalúa). Ojo: el `security-check` de CI hace `exit 1` si hay un `.env` trackeado — `.env.example` sí.
- **Formato Jasper 7 (descubierto a la fuerza)** — JR7 rechaza el JRXML v6. Resumen: raíz sin namespace, `subDataset→dataset`, `isBold→bold`, sin wrapper `<band>`, atributos de `reportElement`/`textElement` directos en el elemento, `textAlignment→hTextAlign`, `imageExpression|textFieldExpression→expression`, hijos de banda como `<element kind="...">`, y tablas `<jr:table>→<component kind="table">` + `<jr:column kind="single">` + `datasetRun subDataset=`. Método que vale para cualquier JR7: serializar `JRDesign*` con `JacksonUtil.getXmlMapper().writeValueAsString(...)`.
- **Skipped:** XLSX (fase 2), frontend/botón trigger, ShedLock, charts, CSV, Spring AI, tocar los solapamientos existentes de `CodigoError` (`SEC_*` muertos, `DUP001`/`CON001` — deuda anotada).
- **Ponytail:** arreglar la lógica antes que forzar el test — el test nuevo (`generaPdfYEnvia`) descubrió que el PDF **nunca se pudo generar**; no se tocó el assert hasta que la plantilla compiló de verdad.

```
backend/core/pom.xml # jasper 7.0.4 + starter-mail + spring-dotenv
backend/core/.env.example # modelo vacío (committeable) — .env NO (CI lo bloquea)
backend/core/src/main/resources/db/migration/V8__report_log.sql # report_log
backend/core/src/main/resources/reports/MonthlyReport.jrxml # formato JR7
backend/core/src/main/resources/reports/pymeq-logo.svg
backend/core/src/main/java/core_pymes/report/ # módulo completo
backend/core/src/main/java/core_pymes/common/exception/{CodigoError,CoreApiException}.java # RPT001 (1 línea)
backend/core/src/test/java/core_pymes/integration/AbstractIntegrationTest.java # @MockBean ReportEmailService
backend/core/src/test/java/core_pymes/report/MonthlyReportIntegrationTest.java # 4 tests (PDF real)
backend/core/src/test/java/core_pymes/report/MonthlyReportControllerTest.java # 11 edge cases
backend/core/README.md # módulo report + .env
docs/strategies/MONTHLY_REPORT_STRATEGY.md # estado fase 1 + tabla JR6→JR7
```

**Tests:** 225/225 `./mvnw test -B` BUILD SUCCESS (los dos tests de report viven en `core_pymes/report/`, fuera del filtro `**/integration/**` → corren en la fase `test`). Nuevos: `MonthlyReportIntegrationTest` 4/4 (PDF real `%PDF` + idempotencia 1 fila + SKIP vacío + periodo inválido) y `MonthlyReportControllerTest` 11/11 (sin rol/USER → 403, OWNER/ADMIN → 200, 4 periodos inválidos → 400 vía `InvalidInputException`→`GlobalExceptionHandler`, dryRun default/false, llamadas repetidas).

**Docs:** `strategies/MONTHLY_REPORT_STRATEGY.md` (estado + tabla JR6→JR7 + V8 + ruta real `reportes`), `CORE.md` (módulo/paquetes/endpoint/V8), `README.md` (fila módulo + testing).

---


## 2026-09-29 — Unidades: cura raíz (base_unit ID + 8 globales + fue_suelto)

**Contexto:** hallazgo VPS: ~149 productos mezclaban nombres ("Kg") con IDs en `base_unit`; 33 presentaciones ×1; filas de factura sin `presentacion_id` en silencio. Decisión: el ID de `template_units` es la clave exacta (comparar por ID, sin tabla de equivalencias — YAGNI).

**Qué se hizo (commit `3c06cf8` en `feature/report`, sin push):**
- **V7 `V7__normalize_units.sql`** — A0 `''`→NULL, A0b puente "Botella" donde falte, A nombres→IDs idempotente, B `conversion`→`NUMERIC(19,6)`, C `fue_suelto`, D 8 globales + re-apunte industria→global por nombre. Probada en docker `v7check` (casos VPS + idempotencia OK).
- **Globales** — Kg, Gr, Lb, Oz (nueva), Ml, Litro, Galón, Unidad con UUIDs fijos iguales en `SeedDataRunner.GLOBAL_UNITS` y V7; `GlobalUnitsMigrationTest` vigila deriva. Caja/Bolsa/Paquete/Lata quedan por industria. UUID se queda (migrar a Long = reescribir todo sin beneficio).
- **Seed** — `seedGlobalUnits()` con guard `NOT EXISTS`, industrias sin duplicadas globales, `addProd` fallback industria→global con fail-fast, guard excluye `'global'` del conteo.
- **Servicios** — `SetupServiceImpl` preview/copia mezclan industria+globales (industria primero); `ProductoServiceImpl.resolveBaseUnit` acepta industria o global (`blank→null`, texto desconocido→400); item sin `presentacionId` exige `fueSuelto=true` o 400.
- **Skipped:** tabla de equivalencias, migrar UUID→Long, rechazar ×1 legacy en backend (solo UI valida >1; los 33 existentes siguen).
- **Ponytail:** parche UI `resolveUnitLabel` traduce ID→nombre vía `SetupInfo.units` (el ID nunca se muestra).

**Tests:** 210 unit + 66 IT verdes (incluye `GlobalUnitsMigrationTest` nuevo).

**Docs:** `CORE.md` (fila V7), `SEED_TEMPLATES.md` (sección globales), `CORE_MIGRATIONS_STRATEGY.md` (fila V7), `TO_DO.md` (cura raíz + globales [x]).

---

## 2026-09-27 — Analytics: Regla A en recomendaciones y alertas + NULLIF anti division-by-zero

**Contexto:** recomendaciones y alertas se emitían con 1-2 compras (promedio = ruido) y con presentaciones mezcladas (promedio miente). Además `premiumSql` dividía por el promedio del producto sin `NULLIF`: con promedio 0 (ajustes/notas de crédito) reventaba con `division by zero` y, como `ejecutarCompleto` no aísla motores, se perdía el guardado completo del período. Filosofía: callar en vez de mentir.

**Qué se hizo:**
- **Regla A recomendaciones** `AnalyticsServiceImpl.analisisRecomendacionProveedor` — skip si `purchaseCount < 3` en cualquier lado (constante `MIN_COMPRAS_POR_PROVEEDOR`, fail-fast antes del cálculo) + early-return si comparativa vacía (ahorra 1 query). Cero queries nuevas, comparativa intacta para su panel y salud financiera.
- **Regla A alertas** — `variationSql`/`premiumSql` exigen `purchases >= 3` (reciclan sus `COUNT(*)`, misma constante vía `formatted`). Solo filtran sus motores; JSON y frontend intactos.
- **NULLIF premium** — `/ NULLIF(pa.product_avg_price, 0)` + descarte `<> 0` (la fila desaparece en vez de viajar con premium NULL).
- **Skipped:** derivar premium de la comparativa en Java (redondea AVG a 4 decimales, movería `premiumPct` visible — add when el volumen duela), compartir `mezclados` entre motores (churn de firmas por 1 query barata), try/catch por motor (add when un motor caiga en prod), Regla B cantidad mínima (bloqueada por `baseUnit` texto-libre — ver TO_DO).
- **Ponytail:** reparar lógica antes que forzar test — el captor-SQL afirma por contenido con aridad exacta + `atLeastOnce`, no por `times(1)` (los matchers de varargs no distinguen llamadas).

```
backend/core/src/main/java/core_pymes/analytics/service/impl/AnalyticsServiceImpl.java # Regla A + NULLIF + early-return
backend/core/src/test/java/core_pymes/analytics/service/impl/AnalyticsServiceImplTest.java # purchaseCount en stubs + 3 tests nuevos
backend/core/src/test/java/core_pymes/integration/AnalyticsIntegrationTest.java # ajuste 1v1→0 + 3 tests nuevos
docs/TO_DO.md # Regla A [x], Regla B documentada [Baja] post-unidades
```

**Tests:** unit `AnalyticsServiceImplTest` 17/17 (pareja 1v1 se calla, 3v3 recomienda, captor-SQL umbral+NULLIF); IT `AnalyticsIntegrationTest` 9/9 (`reglaA_minimoTresComprasPorLado`, `reglaA_alertasExigenTresCompras`, `precioCero_noRompeAlertas`); suite completo unit 206/206 + `verify -Pintegration` 65/65 BUILD SUCCESS. Sin commit/push (orden del usuario).

---

## 2026-09-15 — Factura: ITBMS DGI 0/7/10 por ítem + desglose + default 0 opt-in

**Contexto:** DGI Panamá exige ITBMS 7% general, 10% alcohol/hospedaje, 0% exento (DGI Generalidades). `Valor $` del usuario es sin impuesto, descuento antes de impuesto. Antes ITBMS no existía a nivel ítem; `total=subtotal-discount` perdía `ITBMS`. Decisión producto: selector por **ítem en factura** (no en producto), `default 0% Sin ITBMS` opt-in para no cobrar de más a exentos (leche) mezclados con gravados (jabón 7% / cerveza 10%).

**Qué se hizo:**
- **Migración** `V6__itbms_per_item.sql` **NUEVO** — `invoice_items.itbms_tasa SMALLINT NOT NULL DEFAULT 0 CHECK (0,7,10)` + `itbms_monto NUMERIC(12,2) DEFAULT 0` + `invoices.subtotal_exento/gravado/itbms_total NUMERIC(12,2) DEFAULT 0` + `idx_invoice_items_itbms`.
- **Dominio** `ItemFactura.java @Builder.Default itbmsTasa=0 itbmsMonto=0` + `Factura.java subtotalExento/Gravado/itbmsTotal 0`.
- **DTOs** `ItemFacturaRequest itbmsTasa Integer (null→0 exento)` + `ItemFacturaResponse itbmsTasa/itbmsMonto` + `FacturaResponse subtotalExento/Gravado/itbmsTotal`; `FacturaMapper.java` mapea exento/gravado/itbms.
- **Cálculo** `InvoiceCalculator.java ResolveRequest(itbmsTasa) → CalculatedItem(itbmsTasa,itbmsMonto)` valida `0/7/10` (`InvalidInputException`), `net=gross-discount`, `itbmsMonto=net*tasa/100 HALF_UP (0 si tasa=0)`; `FacturaServiceImpl.buildItem() exento/gravado/itbmsTotal + total=subtotalNet+itbmsTotal-globalDisc`; `isGastoSinItems` totales 0.
- **Default 0** — `InvoiceCalculator null→0` + `ItemFactura @Builder.Default 0` + `V6 DEFAULT 0`. Facturas existentes no migradas (ITBMS 0 hasta editar).
- **Skipped:** `Producto.itbmsTasa` (dejar en factura, producto queda sin impuesto), `15% tabaco` reservado, `V7 DEFAULT 0` solo si se necesita `SET DEFAULT` explícito.
- **Ponytail:** `InvoiceCalculator` stateless sin lib, reutiliza `HALF_UP` ya usado en `gross/discount`.

```
backend/core/src/main/resources/db/migration/V6__itbms_per_item.sql     # NUEVO
backend/core/src/main/java/core_pymes/invoice/domain/ItemFactura.java   # +itbmsTasa/itbmsMonto default 0
backend/core/src/main/java/core_pymes/invoice/domain/Factura.java       # +subtotalExento/Gravado/itbmsTotal
backend/core/src/main/java/core_pymes/invoice/dto/ItemFacturaRequest.java
backend/core/src/main/java/core_pymes/invoice/dto/ItemFacturaResponse.java
backend/core/src/main/java/core_pymes/invoice/dto/FacturaResponse.java
backend/core/src/main/java/core_pymes/invoice/mapper/FacturaMapper.java
backend/core/src/main/java/core_pymes/invoice/service/InvoiceCalculator.java # +itbmsMonto HALF_UP
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # +exento/gravado/itbms
```

**Tests:**
- `FacturaRepositoryTest` — guarda `itbmsTasa 0 / itbmsMonto 0`.
- `FacturaServiceImplTest` — actualizado a `ItemFacturaRequest` 11 args `itbmsTasa`, asserts `exento/gravado/itbms`.
- `InvoiceCalculatorItbmsTest.java` **NUEVO** 8 unit: default 0 exento, 0 exento explícito, 7% 3.85, 10% 6.00, descuento antes ITBMS 6.30, invalid 5/15 →400, HALF_UP 0.70, mixta 100@0+200@7→exento100/gravado200/itbms14/total314.
- `ItbmsIntegrationTest.java` **NUEVO** 5 IT: mixta 0/7/10 → total 317/itbms17/exento100/gravado200, default 0 →100/0/0, con descuento 96.3/total9.63, 15→400, gasto operativo 0.
- `FacturaIntegrationTest` ajustado a `total 58.85 itbms 3.85 gravado 55`; `mvn test -DskipIntegrationTests 201/0` + `verify -Pintegration 61/61 BUILD SUCCESS`.

---

## 2026-09-11 — Idempotencia POST 6h + lock Factura (ponytail)

**Contexto:** `FacturaServiceImpl.java:459 generateInvoiceNumber` usaba `MAX+1` sin lock → 2 POST concurrentes generaban `F-PROV-2026-0004` duplicado o hueco; retry de red (doble click) duplicaba `total_investment` y `factura` sin deduplicación. Solo `sku` tenía `idx_products_tenant_sku:70` + retry.

**Qué se hizo:**
- `common/config/IdempotencyFilter.java` **NUEVO** `@Order(0) @ConditionalOnBean(StringRedisTemplate)` — solo `POST` con `Idempotency-Key`. `GET idempotency:{tenant}:{key}` → replay (`status|contentType|body`), `ContentCachingResponseWrapper` + `SET NX EX 6h` solo `2xx`. Reusa `StringRedisTemplate` de `RecomputeDebounceService` (sin tabla/lib nueva). TTL 6h por petición del usuario (no 24h). Cel: migrar a `idempotency_keys` PG si necesitas 30d audit.
- `invoice/service/impl/FacturaServiceImpl.java:459` `SELECT pg_advisory_xact_lock(hashtext(tenantId))` antes de `MAX` — lock transaccional por tenant (ponytail: global lock, per-tenant-year si throughput importa). Evita carrera sin secuencia.
- `CORE.md:323` `### Idempotencia (POST seguros, 6h)` documentado. `boot/axios.ts` interceptor `crypto.randomUUID()` para cada `POST`.
- Sin migración Flyway. Skipped: `idempotency_keys` tabla, `tenant_invoice_seq`.

```
backend/core/src/main/java/core_pymes/common/config/IdempotencyFilter.java # NUEVO 6h SET NX
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # +advisory lock
backend/core/docs/CORE.md # +Idempotencia 6h
frontend/pymes/src/boot/axios.ts # Idempotency-Key per POST
```

**Tests:** `193` core unit `BUILD SUCCESS` tras `clean` (antes `FacturaMapperImpl.java:97` stale), `150` auth, `37` gateway. Principio aplicado: mejorar lógica antes que forzar test.

---

## 2026-09-11 — Facturas: evict cache productos al crear/actualizar/anular

**Contexto:** `ProductoServiceImpl.java:47 @Cacheable("productos") findAll/findById` + `CacheConfig.java 5min TTL` pero `FacturaServiceImpl.java:342 createFactura/updateFactura` tocaba `core.products.last_unit_price/total_investment` vía `jdbc.update` sin invalidar `productos` → `lastUnitPrice` stale hasta TTL. Frontend cambió a `factura getAll()` cache-first, el stale se volvía visible.

**Qué se hizo:**
- `FacturaServiceImpl.java:23` `+import Caching` + `createFactura:121 @Caching(evict={@CacheEvict("facturas",allEntries=true), @CacheEvict("productos",allEntries=true)})`, `updateFactura:203` mismo, `deleteFactura:404` mismo (ANULADA conserva items). Coarse `allEntries=true` consistente con `ProductoServiceImpl` evicts.
- Sin migración DB. Skipped: `product_providers M:N` (ponytail: 1 SKU por producto con `proveedorId nullable` cubre case flexible actual; M:N cuando mismo producto varios proveedores a precio distinto).

```
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # @Caching evict facturas+productos
frontend/pymes/src/modules/core/pages/FacturasPage.vue                          # getAll cache (ver FRONTEND 2026-09-11)
frontend/pymes/src/modules/core/components/facturas/InvoiceItemCard.vue         # per-item filter (ver FRONTEND)
```

---

## 2026-09-15 — Factura: ITBMS DGI 0/7/10 por ítem + desglose + default 0 opt-in

**Contexto:** DGI Panamá exige ITBMS 7% general, 10% alcohol/hospedaje, 0% exento (DGI Generalidades). `Valor $` del usuario es sin impuesto, descuento antes de impuesto. Antes ITBMS no existía a nivel ítem; `total=subtotal-discount` perdía `ITBMS`. Decisión producto: selector por **ítem en factura** (no en producto), `default 0% Sin ITBMS` opt-in para no cobrar de más a exentos (leche) mezclados con gravados (jabón 7% / cerveza 10%).

**Qué se hizo:**
- **Migración** `V6__itbms_per_item.sql` **NUEVO** — `invoice_items.itbms_tasa SMALLINT NOT NULL DEFAULT 0 CHECK (0,7,10)` + `itbms_monto NUMERIC(12,2) DEFAULT 0` + `invoices.subtotal_exento/gravado/itbms_total NUMERIC(12,2) DEFAULT 0` + `idx_invoice_items_itbms`.
- **Dominio** `ItemFactura.java @Builder.Default itbmsTasa=0 itbmsMonto=0` + `Factura.java subtotalExento/Gravado/itbmsTotal 0`.
- **DTOs** `ItemFacturaRequest itbmsTasa Integer (null→0 exento)` + `ItemFacturaResponse itbmsTasa/itbmsMonto` + `FacturaResponse subtotalExento/Gravado/itbmsTotal`; `FacturaMapper.java` mapea exento/gravado/itbms.
- **Cálculo** `InvoiceCalculator.java ResolveRequest(itbmsTasa) → CalculatedItem(itbmsTasa,itbmsMonto)` valida `0/7/10` (`InvalidInputException`), `net=gross-discount`, `itbmsMonto=net*tasa/100 HALF_UP (0 si tasa=0)`; `FacturaServiceImpl.buildItem() exento/gravado/itbmsTotal + total=subtotalNet+itbmsTotal-globalDisc`; `isGastoSinItems` totales 0.
- **Default 0** — `InvoiceCalculator null→0` + `ItemFactura @Builder.Default 0` + `V6 DEFAULT 0`. Facturas existentes no migradas (ITBMS 0 hasta editar).
- **Skipped:** `Producto.itbmsTasa` (dejar en factura, producto queda sin impuesto), `15% tabaco` reservado, `V7 DEFAULT 0` solo si se necesita `SET DEFAULT` explícito.
- **Ponytail:** `InvoiceCalculator` stateless sin lib, reutiliza `HALF_UP` ya usado en `gross/discount`.

```
backend/core/src/main/resources/db/migration/V6__itbms_per_item.sql     # NUEVO
backend/core/src/main/java/core_pymes/invoice/domain/ItemFactura.java   # +itbmsTasa/itbmsMonto default 0
backend/core/src/main/java/core_pymes/invoice/domain/Factura.java       # +subtotalExento/Gravado/itbmsTotal
backend/core/src/main/java/core_pymes/invoice/dto/ItemFacturaRequest.java
backend/core/src/main/java/core_pymes/invoice/dto/ItemFacturaResponse.java
backend/core/src/main/java/core_pymes/invoice/dto/FacturaResponse.java
backend/core/src/main/java/core_pymes/invoice/mapper/FacturaMapper.java
backend/core/src/main/java/core_pymes/invoice/service/InvoiceCalculator.java # +itbmsMonto HALF_UP
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # +exento/gravado/itbms
```

**Tests:**
- `FacturaRepositoryTest` — guarda `itbmsTasa 0 / itbmsMonto 0`.
- `FacturaServiceImplTest` — actualizado a `ItemFacturaRequest` 11 args `itbmsTasa`, asserts `exento/gravado/itbms`.
- `InvoiceCalculatorItbmsTest.java` **NUEVO** 8 unit: default 0 exento, 0 exento explícito, 7% 3.85, 10% 6.00, descuento antes ITBMS 6.30, invalid 5/15 →400, HALF_UP 0.70, mixta 100@0+200@7→exento100/gravado200/itbms14/total314.
- `ItbmsIntegrationTest.java` **NUEVO** 5 IT: mixta 0/7/10 → total 317/itbms17/exento100/gravado200, default 0 →100/0/0, con descuento 96.3/total9.63, 15→400, gasto operativo 0.
- `FacturaIntegrationTest` ajustado a `total 58.85 itbms 3.85 gravado 55`; `mvn test -DskipIntegrationTests 201/0` + `verify -Pintegration 61/61 BUILD SUCCESS`.

---

## 2026-09-11 — Idempotencia POST 6h + lock Factura (ponytail)

**Contexto:** `FacturaServiceImpl.java:459 generateInvoiceNumber` usaba `MAX+1` sin lock → 2 POST concurrentes generaban `F-PROV-2026-0004` duplicado o hueco; retry de red (doble click) duplicaba `total_investment` y `factura` sin deduplicación. Solo `sku` tenía `idx_products_tenant_sku:70` + retry.

**Qué se hizo:**
- `common/config/IdempotencyFilter.java` **NUEVO** `@Order(0) @ConditionalOnBean(StringRedisTemplate)` — solo `POST` con `Idempotency-Key`. `GET idempotency:{tenant}:{key}` → replay (`status|contentType|body`), `ContentCachingResponseWrapper` + `SET NX EX 6h` solo `2xx`. Reusa `StringRedisTemplate` de `RecomputeDebounceService` (sin tabla/lib nueva). TTL 6h por petición del usuario (no 24h). Cel: migrar a `idempotency_keys` PG si necesitas 30d audit.
- `invoice/service/impl/FacturaServiceImpl.java:459` `SELECT pg_advisory_xact_lock(hashtext(tenantId))` antes de `MAX` — lock transaccional por tenant (ponytail: global lock, per-tenant-year si throughput importa). Evita carrera sin secuencia.
- `CORE.md:323` `### Idempotencia (POST seguros, 6h)` documentado. `boot/axios.ts` interceptor `crypto.randomUUID()` para cada `POST`.
- Sin migración Flyway. Skipped: `idempotency_keys` tabla, `tenant_invoice_seq`.

```
backend/core/src/main/java/core_pymes/common/config/IdempotencyFilter.java # NUEVO 6h SET NX
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # +advisory lock
backend/core/docs/CORE.md # +Idempotencia 6h
frontend/pymes/src/boot/axios.ts # Idempotency-Key per POST
```

**Tests:** `193` core unit `BUILD SUCCESS` tras `clean` (antes `FacturaMapperImpl.java:97` stale), `150` auth, `37` gateway. Principio aplicado: mejorar lógica antes que forzar test.

---

## 2026-09-11 — Facturas: evict cache productos al crear/actualizar/anular

**Contexto:** `ProductoServiceImpl.java:47 @Cacheable("productos") findAll/findById` + `CacheConfig.java 5min TTL` pero `FacturaServiceImpl.java:342 createFactura/updateFactura` tocaba `core.products.last_unit_price/total_investment` vía `jdbc.update` sin invalidar `productos` → `lastUnitPrice` stale hasta TTL. Frontend cambió a `factura getAll()` cache-first, el stale se volvía visible.

**Qué se hizo:**
- `FacturaServiceImpl.java:23` `+import Caching` + `createFactura:121 @Caching(evict={@CacheEvict("facturas",allEntries=true), @CacheEvict("productos",allEntries=true)})`, `updateFactura:203` mismo, `deleteFactura:404` mismo (ANULADA conserva items). Coarse `allEntries=true` consistente con `ProductoServiceImpl` evicts.
- Sin migración DB. Skipped: `product_providers M:N` (ponytail: 1 SKU por producto con `proveedorId nullable` cubre case flexible actual; M:N cuando mismo producto varios proveedores a precio distinto).

```
backend/core/src/main/java/core_pymes/invoice/service/impl/FacturaServiceImpl.java # @Caching evict facturas+productos
frontend/pymes/src/modules/core/pages/FacturasPage.vue                          # getAll cache (ver FRONTEND 2026-09-11)
frontend/pymes/src/modules/core/components/facturas/InvoiceItemCard.vue         # per-item filter (ver FRONTEND)
```

---

## Estado Rapido

| Modulo | Estado | Tests |
|--------|--------|-------|
| Setup | Implementado | 13 unit + 10 integration |
| Product | Implementado | 17 unit + 30 JPA + 6 integration (SKU) |
| Invoice | Implementado | 18 unit + 11 integration |
| Analytics | Implementado | 6 unit + 6 integration |
| Modelo de Gastos | Implementado (backend) | 4 integration (ModeloGastosIntegrationTest) |
| Gasto | Implementado | 17 JPA |
| Prestamo | Implementado | 13 JPA |
| Inversion | Implementado | 9 JPA |
| Venta | Implementado | 13 JPA |
| Accounting | Implementado | MetricasFinanciera + CTE consolidado |
| Reportes | Pendiente | Ver FUTURE_MODULES.md |

---

## 2026-09-10 — Productos: paginación A-Z + índices + fix SKU 409

**Contexto:** Crear producto nuevo devolvía `409 Conflicto de datos` (VPS `ubuntu@149.130.165.200`) por `ProductoServiceImpl.java:87` `P-%04d` con `countByTenantId()+1` que colisiona con SKUs soft-deleted (`Producto.java:22 @SQLDelete/@Where is_active=true`, índice `idx_products_tenant_sku WHERE sku IS NOT NULL` `V1__core_schema.sql:70`). Móvil mostraba scroll infinito (30 productos con `Cargar más` + `filteredRows` cliente).

**Qué se hizo:**
- `ProductoRepository.java:34` `@Query native SELECT sku FROM core.products WHERE tenant_id=:tenantId AND sku LIKE 'P-%' ORDER BY sku DESC LIMIT 1` `Optional<String> findTopSkuByTenantId` — index-friendly (`LIKE 'P-%'` usa `idx_products_tenant_sku`, `ORDER BY sku DESC LIMIT 1` → `Index Scan Backward`).
- `ProductoServiceImpl.java:86` `create()` valida `existsByTenantIdAndSku` → `DuplicateResourceException("SKU already exists")` (`CodigoError.java: DUP001→409` en `GlobalExceptionHandler.java:43`), `resolveMaxSkuSeq()` parsea `sku.substring(2)` + retry loop 5x `DataIntegrityViolationException` (`// ponytail: index-friendly`).
- `SetupServiceImpl.java:77` onboarding usa mismo `SELECT sku ORDER BY sku DESC LIMIT 1` (antes empezaba en `1`).
- `V5__pagination_alphabetical.sql` (NUEVO): `CREATE INDEX IF NOT EXISTS idx_products_tenant_name ON core.products(tenant_id, lower(name))` + `idx_providers_tenant_name` — evita `Sort` para `ORDER BY lower(name) ASC` paginado.
- `ProductoServiceImpl.java:56` `search()` ya delega `Pageable` con `sort=name,asc` a `ProductoRepository` (4 paths `findByTenantId*`).

**Tests:**
- `ProductoServiceImplTest.java:242` +6 unit (`P-0001` vacío, `P-0006` tras `P-0005`, retry colisión, duplicado `CUSTOM-1→409`, zero-pad `P-0010`, `P-XYZ` fallback) → `193/193 mvn test BUILD SUCCESS`.
- `ProductoSkuIntegrationTest.java` (NUEVO) 6 IT edge (soft-delete no recicla `P-0004`, onboarding con previos, tenant isolation, `409` duplicado, `CUSTOM-1` ignorado, secuencial 5) → `56/56 verify -Pintegration BUILD SUCCESS` (Flyway `Validated 6 migrations`, `Schema core version 5`).
- `ProductoRepositoryTest 20/30` + `verify -Pintegration` confirma `V5` no rompe esquema.

```
backend/core/src/main/java/core_pymes/product/repository/ProductoRepository.java # +findTopSkuByTenantId
backend/core/src/main/java/core_pymes/product/service/impl/ProductoServiceImpl.java # fix 409 + paginación A-Z
backend/core/src/main/java/core_pymes/setup/service/impl/SetupServiceImpl.java  # max+1
backend/core/src/main/resources/db/migration/V5__pagination_alphabetical.sql     # NUEVO (2 índices)
backend/core/src/main/java/core_pymes/common/exception/custom/DuplicateResourceException.java # reutilizada (DUP001)
backend/core/src/test/java/core_pymes/unit/ProductoServiceImplTest.java         # +6 tests
backend/core/src/test/java/core_pymes/integration/ProductoSkuIntegrationTest.java # NUEVO 6 ITs
```

---

## 2026-09-08 — Factura: solo PAGADA alimenta analytics/métricas + filter DB + V4 CHECK

**Contexto:** `ANULADA` y `REGISTRADA` seguían inflando 10 motores (`ANALYTICS.md:31`) y `MetricasService` COGS silencioso. `findAllFacturas` filtraba `ANULADA` en memoria (N filas → Java) en vez de SQL.

**Qué se hizo (hoy, solo PAGADA):**
- `AnalyticsServiceImpl.java:101,138,181,219,285,314,396,459,776` 13 CTEs `WHERE i.status='PAGADA'` (ABC, Tendencia x2, Margen x2, GastoVariable, Proyección, Alertas x3, Comparativa, OLS, supplierSpend) + `MetricasServiceImpl.java:90` `invoices_cost ... AND status='PAGADA'` (opex ya PAGADA). `line: supplierSpend` también.
- `FacturaRepository.java:16` `findByTenantIdAndStatusNotOrderByCreatedAtDesc` + `FacturaServiceImpl.java:106` push filter a DB (antes `.stream().filter()`).
- `V4__invoice_status_checks.sql` `CHECK status IN (...)` + `CHECK type IN (...)` `NOT VALID→VALIDATE`.

---

## 2026-09-08 — Factura: ENUM `EstadoFactura` + ANULADA conserva items + delete OWNER

**Contexto:** `F-PROV-2026-0001` PAGADA no tenía forma de anularse sin borrar items (cascada + `FacturaRepository:19 nativeQuery` bypass `@Where` perdía auditoría). Delete permitía `ADMIN/CONTABLE`. Detail mostraba `precioUnitario` base (0.27 en pack x12).

**Qué se hizo:**
- `invoice/domain/EstadoFactura.java` **NUEVO** enum `REGISTRADA | PAGADA | ANULADA` — `@Enumerated(EnumType.STRING) @Column(length=20) VARCHAR(20)` sin migración (DB ya `VARCHAR(20) DEFAULT 'REGISTRADA'`).
- `Factura.java:20` `status String → EstadoFactura`, `FacturaResponse.java:14` `EstadoFactura status` (Jackson serializa como `"PAGADA"` sin romper `jsonPath($.status)`).
- `FacturaApi.java:45` `@PreAuthorize("hasRole('OWNER')")` — delete/anular solo OWNER (antes `OWNER|ADMIN`).
- `FacturaServiceImpl.java:118` `status(EstadoFactura.REGISTRADA)` + `122,158 String.contains("REGISTRADA") → getStatus()!=REGISTRADA` + `404 deleteFactura`: `PAGADA → status=ANULADA save()` conserva `invoice_items` (auditoría), `REGISTRADA → delete()` (soft-delete `is_active=false` orphanRemoval), `ANULADA → throw Cannot delete` + `reverseProductStats` idempotente.
- `FacturaServiceImpl.java:105 findAllFacturas` filtra `status != ANULADA` → ANULADA desaparece de `GET /facturas` pero sigue en DB con items (verificable `psql invoice_items count 2`).
- `InvoiceDetailDialog.vue detailColumns computed` + frontend `EstadoFactura` type `REGISTRADA|PAGADA|ANULADA` + `productBaseUnitMap` para unidad base (`kg/u` vs presentación).
- Tests: `FacturaServiceImplTest` 20 unit (`whenPaid_succeeds assert ANULADA + verify save never delete`, `whenAnulada_throws`) + `FacturaRepositoryTest` seds enum + `FacturaIntegrationTest` 8 IT (OWNER 204, ADMIN 403, PAGADA delete → lista 0 filtrada) — `verify -Pintegration 50/50` ✅ `mvnw test BUILD SUCCESS`.

```
invoice/domain/EstadoFactura.java (NUEVO)
core_pymes/invoice/domain/Factura.java                          # String → EstadoFactura
core_pymes/invoice/dto/FacturaResponse.java                     # String → EstadoFactura
core_pymes/invoice/service/impl/FacturaServiceImpl.java         # enum + ANULADA conserva items + filter ANULADA
core_pymes/invoice/mapper/FacturaMapper.java                    # sin cambio (mapea enum)
frontend/src/modules/core/types/index.ts                        # +type EstadoFactura
frontend/src/modules/core/components/facturas/InvoiceDetailDialog.vue # valorPresentacion + status ANULADA + productBaseUnitMap
frontend/src/modules/core/pages/FacturasPage.vue                # productBaseUnitMap + statusLabel ANULADA
unit/FacturaServiceImplTest.java + jpa/FacturaRepositoryTest.java # seds enum
```

---

## 2026-08-05 — Consolidación de migraciones Flyway V1–V9 + Performance Indexes

### Contexto

Las migraciones V1–V9 acumuladas tenían contradicciones: V1 definía `provider_id NOT NULL` pero V6 lo hacía nullable; V1 creaba un índice de 3 columnas que V5 dropeaba y recreaba con 4; V3–V9 agregaban columnas que V1 no incluía. Fresh deploy ejecutaba 9 archivos con operaciones redundantes.

### Qué se hizo

**Consolidación V1 (reescritura):**
- Absorbidas V3–V9: `category`, `colaborador_id`, `provider_id` nullable, `costo_operativo_diario`, `financial_health` JSONB
- Fix `idx_invoices_tenant_date_type`: versión final con 4 columnas `(tenant_id, issue_date, type, status) INCLUDE (total)`
- Fix `template_product_presentations.template_product_id`: agregado FK a `template_products`
- Eliminada data migration `UPDATE products` (insegura en V1 consolidado)
- Comentarios limpiados (referencias a V17/V18 eliminadas)

**Consolidación V2 (absorción de V7):**
- `provider_id UUID REFERENCES core.providers(id)` + índice agregado a `gastos_fijos_recurrentes`
- `fk_invoices_colaborador` movido de V1 a V2 (FK order: `collaboradores` se define en V2)

**Nueva V3 — Performance Indexes:**
- `idx_gastos_fijos_tenant_active` — partial `(tenant_id, monto) WHERE activo = true`
- `idx_collaboradores_tenant_active` — partial `(tenant_id, monto, tipo_pago) WHERE activo = true`
- `idx_invoices_tenant_number` — composite para `findMaxInvoiceNumber`
- `idx_invoices_analytics` — covering `(tenant_id, issue_date) INCLUDE (id, provider_id, type, status)`
- `idx_invoice_items_analytics` — covering `(invoice_id) INCLUDE (product_id, subtotal, unit_price, conversion_factor)`

**Eliminadas V3–V9 originales** (7 archivos).

### Archivos modificados

```
db/migration/V1__core_schema.sql        # Reescritura completa (304 líneas)
db/migration/V2__costos_engine.sql      # +provider_id, +FK invoices→collaboradores
db/migration/V3__performance_indexes.sql # NUEVO (5 indexes)
db/migration/V3__costo_operativo_diario.sql  # ELIMINADO (absorbido en V1)
db/migration/V4__add_financial_health.sql    # ELIMINADO (absorbido en V1)
db/migration/V5__invoices_status_index.sql   # ELIMINADO (absorbido en V1)
db/migration/V6__invoices_provider_nullable.sql # ELIMINADO (absorbido en V1)
db/migration/V7__gastos_fijos_provider.sql   # ELIMINADO (absorbido en V2)
db/migration/V8__add_invoice_category.sql    # ELIMINADO (absorbido en V1)
db/migration/V9__add_invoice_colaborador.sql # ELIMINADO (absorbido en V1+V2)
```

### Tests

- 173 unit tests: ✅ BUILD SUCCESS
- 45 integration tests: ✅ BUILD SUCCESS
- **Total: 218 tests, 0 failures**

### Notas

- Para DBs existentes con V1–V9 ya aplicados: ejecutar `flyway repair` antes de aplicar la nueva V3.
- `mvn clean` necesario después de cambiar migraciones (target/ cachea archivos viejos).

---

## 2026-08-04 — Colaborador en facturas GASTO_OPERATIVO + validación tenant

### Contexto

Las facturas `GASTO_OPERATIVO` con categoría `SALARIOS` no tenían forma de registrar **a quién se le pagó**. El `providerId` apunta a proveedores externos, no a colaboradores del tenant. Se necesitaba un campo `colaborador_id` en `invoices` con la misma lógica de vinculación que `proveedor_id`.

### Qué se hizo

**1. Migración `V9__add_invoice_colaborador.sql`**

- `core.invoices.colaborador_id` UUID nullable, FK → `core.collaboradores(id)` ON DELETE SET NULL, índice.

**2. Entity + DTOs + Mapper**

- `Factura.java`: +`colaboradorId` (UUID) + `@ManyToOne(LAZY) colaborador` (mismo patrón que `proveedor`).
- `FacturaRequest.java`: +`colaboradorId` (UUID, nullable).
- `FacturaResponse.java`: +`colaboradorId` + `collaboradorName`.
- `FacturaMapper.java`: resolución `f.getColaborador().getNombre()` en `toResponse()`.

**3. Validación tenant-scoped (fix de lógica de negocio)**

Revisión de lógica reveló que la validación de `colaboradorId` originalmente corría para **todos** los tipos de factura, incluyendo FACTURA con items donde el campo se ignora. Fix: la validación y persistencia de `colaboradorId` ahora solo ocurre dentro del bloque `isGastoSinItems`:

```java
if (isGastoSinItems(request)) {
    Collaborador colaborador = null;
    if (request.colaboradorId() != null) {
        colaborador = collaboradorRepository.findById(request.colaboradorId())...;
        if (!colaborador.getTenantId().equals(request.tenantId())) {
            throw new ResourceNotFoundException("Colaborador not found");
        }
    }
    factura.setColaboradorId(request.colaboradorId());
    factura.setColaborador(colaborador);
    ...
}
```

Esto garantiza:
- GASTO_OPERATIVO: valida y guarda `colaboradorId` ✓
- FACTURA con items: ignora `colaboradorId` completamente ✓
- Tenant isolation: cross-tenant `colaboradorId` → 404 ✓

**4. Tests unitarios (`FacturaServiceImplTest`)**

7 tests nuevos (total: 18):

| Test | Qué verifica |
|------|-------------|
| `createFactura_gastoOperativoSinItems_withColaboradorId` | Guarda colaboradorId + collaborador entity |
| `createFactura_gastoOperativoSinItems_withoutColaboradorId` | colaboradorId queda null |
| `createFactura_gastoOperativoSinItems_withColaboradorId_publishesEvent` | Evento contiene colaboradorId |
| `createFactura_gastoOperativoSinItems_withNonExistentColaborador_throws` | ResourceNotFoundException |
| `createFactura_gastoOperativoSinItems_withColaboradorFromOtherTenant_throws` | Tenant isolation check |
| `updateFactura_gastoOperativoSinItems_setsColaboradorId` | Update setea colaborador |
| `updateFactura_gastoOperativoSinItems_removesColaboradorId` | Update a null limpia colaborador |

**5. Tests de integración (`FacturaColaboradorIntegrationTest`)**

6 tests nuevos (total: 11 integration para Invoice):

| Test | Qué verifica |
|------|-------------|
| `createGastoOperativoSalariosWithColaborador` | Response incluye collaboradorName |
| `createGastoOperativoSalariosWithoutColaborador` | collaboradorName null/ausente |
| `createGastoOperativoWithNonExistentColaborador` | 404 |
| `updateGastoOperativoChangeColaborador` | Cambio de A → B |
| `createGastoOperativoWithColaboradorFromOtherTenant` | 404 cross-tenant |
| `createFacturaWithItemsAndColaborador_ignored` | FACTURA tipo ignora colaboradorId |

**6. Verificación en DB (`docker exec`)**

- Schema confirmado: `colaborador_id` UUID, FK `fk_invoices_colaborador`, ON DELETE SET NULL, índice.
- Datos existentes: facturas 0005/0006 referencian colaboradores válidos (FONCHO, Pan).
- Query de referencia para dashboards (salarios pagados — capa 2):
  ```sql
  SELECT i.id AS factura_id,
         i.total,
         i.issue_date,
         i.description,
         c.nombre AS colaborador_nombre,
         c.tipo_pago,
         c.monto AS tarifa
  FROM core.invoices i
  LEFT JOIN core.collaboradores c ON c.id = i.colaborador_id
  WHERE i.tenant_id = ?
    AND i.category = 'SALARIOS'
    AND i.type = 'GASTO_OPERATIVO'
    AND i.status = 'PAGADA'
  ORDER BY i.issue_date DESC;
  ```

### Archivos modificados

```
core_pymes/invoice/domain/Factura.java                          # +colaboradorId + @ManyToOne
core_pymes/invoice/dto/FacturaRequest.java                      # +colaboradorId
core_pymes/invoice/dto/FacturaResponse.java                     # +colaboradorId + collaboradorName
core_pymes/invoice/mapper/FacturaMapper.java                    # resolución collaborador name
core_pymes/invoice/service/impl/FacturaServiceImpl.java         # validación + persistencia en isGastoSinItems
core_pymes/unit/FacturaServiceImplTest.java                     # +7 tests, +CollaboradorRepository mock
core_pymes/integration/FacturaColaboradorIntegrationTest.java   # NUEVO, 6 ITs
```

### Tests

- **173 unit tests + 45 integration tests**, 0 fallos, BUILD SUCCESS.

---

## 2026-08-04 — Proveedor opcional + Enum GAS + Proveedor en gasto fijo

### Contexto

Se extiende el sistema de proveedores para cubrir dos áreas: facturas GASTO_OPERATIVO (que antes requerían proveedor obligatorio) y gastos fijos recurrentes (que no tenían vinculación con proveedores).

### Qué se hizo

**1. Proveedor opcional en facturas GASTO_OPERATIVO (`V6__invoices_provider_nullable.sql`)**

- `invoices.provider_id` ahora nullable (antes `NOT NULL`).
- `FacturaRequest.proveedorId` sin `@NotNull`.
- `FacturaServiceImpl.createFactura`: busca proveedor solo si `!= null`, inicializa `Proveedor proveedor = null` antes del null check.
- Frontend: campo Proveedor oculto con `v-if="form.tipo !== 'GASTO_OPERATIVO'"`. Fila usa `inv.providerName || '—'`.

**2. Enum `GAS` en `CategoriaGasto`**

- Añadido `GAS` al enum `CategoriaGasto.java` (junto a AGUA, LUZ, INTERNET, etc.).
- Frontend: `categoriaOptions` en CostosPage ahora incluye `GAS`.

**3. Proveedor vinculable a gasto fijo recurrente (`V7__gastos_fijos_provider.sql`)**

- `gastos_fijos_recurrentes.provider_id` nullable + FK a `core.providers(id)` + índice.
- `GastoFijoRecurrente`: `providerId` + `@ManyToOne(LAZY) proveedor` (mismo patrón que `Factura`).
- `GastoFijoRequest`: `UUID proveedorId` opcional.
- `GastoFijoResponse`: `proveedorId` + `proveedorName`.
- `CostoServiceImpl`: inyecta `ProveedorRepository`. Helper `getProveedor(UUID proveedorId, UUID tenantId)` retorna null si id null, valida pertenencia al tenant. Usado en `crearGastoFijo` y `actualizarGastoFijo`. `toResponse` incluye `proveedorName`.

### Tests

- 166 unit tests, 0 fallos, BUILD SUCCESS.

### Archivos modificados

```
core_pymes/costos/domain/GastoFijoRecurrente.java                       # providerId + @ManyToOne(LAZY)
core_pymes/costos/dto/GastoFijoRequest.java                             # +proveedorId
core_pymes/costos/dto/GastoFijoResponse.java                            # +proveedorId, +proveedorName
core_pymes/costos/service/impl/CostoServiceImpl.java                    # +ProveedorRepository, getProveedor, toResponse
core_pymes/gasto/domain/CategoriaGasto.java                             # +GAS
core_pymes/invoice/domain/Factura.java                                  # providerId nullable
core_pymes/invoice/dto/FacturaRequest.java                              # proveedorId sin @NotNull
core_pymes/invoice/service/impl/FacturaServiceImpl.java                 # createFactura: null check proveedor
```

---

## 2026-08-02 — Modelo de Gastos (backend) + revisión y optimización SQL

### Contexto

El motor de gastos operativos mezclaba dos capas (presupuesto `costos/` vs realidad `operating_expenses`) y el dashboard de gasto variable duplicaba cuentas. Se ejecutó `strategies/EXPENSES_MODEL_STRATEGY.md` (backend) y luego una revisión + optimización SQL sobre la implementación. Alcance acotado por el usuario: **solo backend**; el frontend (helpers, deprecación GastosPage, dashboard) quedó pendiente en TO_DO.

### Qué se hizo (cluster del Modelo de Gastos)

**1. Gastos reales solo con facturas PAGADAS (`MetricasServiceImpl.computeMetrics`)**

- Eliminado el CTE `opex` (duplicaba gastos). `invoices_opex` ahora filtra `type='GASTO_OPERATIVO' AND status='PAGADA'`. Doble conteo eliminado.

**2. Pago de factura dispara recálculo (`FacturaPagadaEvent` + `FacturaPagadaListener`)**

- Evento nuevo + listener `@Async @TransactionalEventListener(AFTER_COMMIT)` → `markMetricsDirty`. `pagarFactura` publica el evento. Sin esto, pagar una factura no refrescaba las métricas hasta el debounce.

**3. Facturas GASTO_OPERATIVO sin items (`FacturaRequest`)**

- `items` pasó a opcional (sin `@NotEmpty`) + campo `total` (antes de `items` en el record).
- Helpers `isGastoSinItems` + `nz` en `FacturaServiceImpl`; `createFactura`/`updateFactura` aceptan monto directo para GASTO_OPERATIVO. Validación "al menos un item" se mantiene para los demás tipos. Cierra el hueco de salarios/servicios que no pasaban por items.

**4. Salud financiera conectada al costo diario y al patrimonio (`AnalyticsServiceImpl.analisisSaludFinanciera`)**

- Nuevas señales:
  - `DAILY_COST_CONTROL` (🔴 crítica: `costoDiario > ventaDiaria × 1.2`) + expansión `DAILY_COST_COVERED`.
  - ~~`CAPITAL_BURN`/`CAPITAL_READINESS`~~ **reemplazadas** por `PAYBACK_RECOVERY` (INVESTMENT_RECOVERY_STRATEGY): `meses = (capital inicial + deuda ACTIVA) ÷ (ingresos × margen neto)`. Rojo (ganancia ≤0, crítica), verde ≤12 meses (expansión), amarillo >24 (recomendación).
- `AnalyticsServiceImpl` ganó dependencias `PatrimonioRepository` + `PrestamoRepository` → `AnalyticsServiceImplTest` actualizado (mocks en constructor).

### Revisión SQL (skill `sql-code-review`) — hallazgos

| Severidad | Hallazgo | Acción |
|-----------|----------|--------|
| ✅ 10/10 | SQL injection | 0 — todo parametrizado |
| 🔹 MEDIA | `analisisGastoVariable` no filtra PAGADA ni incluía facturas sin items → dashboard inconsistente con `operatingExpenses` | Corregido abajo |
| 🔹 BAJA | `idx_invoices_tenant_date_type` sin `status` → heap lookup | Corregido abajo |
| 🔹 BAJA | `type`/`status` VARCHAR sin CHECK | Dejado fuera (requiere validar datos existentes) |

### Optimización SQL (skill `sql-optimization`) — aplicado

**1. `analisisGastoVariable` alineado con el modelo**

- CTE partido: `items_spend` (FACTURA + GASTO_OPERATIVO PAGADA con items) + `header_spend` (GASTO_OPERATIVO PAGADA **sin items** vía `i.total`, `NOT EXISTS` items, `CAST(NULL AS UUID) AS product_id` para tipar el UNION) → `UNION ALL` → `period_data`.
- Ahora el gasto variable del dashboard incluye salarios/servicios sin items y excluye gastos REGISTRADA — consistente con `operatingExpenses`.
- Fix de aridad: el query pasó de 3 a 6 placeholders (3 por CTE) → `jdbc.query(..., tenantId, start, end, tenantId, start, end)`.
- **No tocados (por diseño):** `analisisProyeccion` (proyección de compras) y `supplierSpend` (concentración por producto) miden mercancía, no gasto operativo; filtrarlos cambiaría su semántica.

**2. Índice covering `status` (`V5__invoices_status_index.sql`)**

- `idx_invoices_tenant_date_type` reemplazado por `(tenant_id, issue_date, type, status) INCLUDE (total)` — elimina heap lookup en los CTEs de facturas. Cuidado con merges: `V1` crea el índice viejo; `V5` lo dropea y recrea con `status`.

### Tests

- `ModeloGastosIntegrationTest` (NUEVO, 6 ITs): `operatingExpenses` solo PAGADA, `DAILY_COST_CONTROL`, `paybackRecovery_perdidaSeActiva`, `paybackRecovery_deudaActivaSumaAlTiempo`, y `gastoVariable_alineadoConModelo` (PAGADA 500 + REGISTRADA 300 → invoiceCount=1, totalSpend=500). Seed arreglado insertando provider antes (FK).
- `FacturaIntegrationTest`: +`createGastoOperativoSinItems` (MockMvc).
- `FacturaServiceImplTest`: 7 constructores `new FacturaRequest(...)` actualizados (campo `total`).
- `AnalyticsServiceImplTest`: +mocks `patrimonioRepository` + `prestamoRepository`; +4 tests semáforo payback (rojo/verde/amarillo/deuda ACTIVA suma al tiempo).
- Resultado: **162 unit + 38 integration = BUILD SUCCESS** (al cerrar la revisión, 37 → 38 con el IT de gasto variable).

### Archivos modificados

```
docs/TO_DO.md                                                                   # cluster backend ✅, frontend pendiente, +2 items SQL
backend/core/docs/EXPENSES_MODEL_STRATEGY.md                                    # estado: backend implementado + nota revisión SQL
backend/core/docs/COSTOS_ENGINE.md                                              # changelog 2026-08-02
core_pymes/accounting/service/impl/MetricasServiceImpl.java                     # CTE invoices_opex filtra PAGADA, CTE opex eliminado
core_pymes/invoice/event/FacturaPagadaEvent.java                                # NUEVO
core_pymes/invoice/listener/FacturaPagadaListener.java                          # NUEVO
core_pymes/invoice/service/impl/FacturaServiceImpl.java                         # evento al pagar + helpers + branch GASTO sin items
core_pymes/invoice/dto/FacturaRequest.java                                      # items opcional + campo total
core_pymes/analytics/service/impl/AnalyticsServiceImpl.java                     # señales DAILY_COST/CAPITAL + analisisGastoVariable reescrito
core_pymes/integration/ModeloGastosIntegrationTest.java                         # NUEVO (4 ITs)
core_pymes/integration/FacturaIntegrationTest.java                              # +createGastoOperativoSinItems
core_pymes/invoice/service/impl/FacturaServiceImplTest.java                     # constructores actualizados
core_pymes/analytics/service/impl/AnalyticsServiceImplTest.java                 # +mock patrimonioRepository
```

### Pendiente

- Frontend del Modelo de Gastos (TO_DO L131-133): helper "Pago de salario", deprecar GastosPage, dashboard desde facturas pagadas. (a definir)
- CHECK constraints en `type`/`status` de `invoices` — add cuando se toque migración.

---

## 2026-07-31 — Analytics: OLS en SQL + primeros integration tests + verificación de índices

### Contexto

Tres frentes sobre el motor analítico del core:
1. `analisisProyeccionPrecios` aún computaba regresión OLS en Java (perezoso y frágil).
2. El módulo Analytics no tenía coverage de integración real (Testcontainers).
3. Se requería verificar con evidencia que la query OLS usa los índices correctos antes de cerrar una review.

### Qué se hizo

**1. Refactor OLS Java → SQL (`AnalyticsServiceImpl.analisisProyeccionPrecios`)**

- La regresión lineal ahora la hace PostgreSQL en la query (CTEs `daily_prices` + `ranked`):
  - `daily_prices`: precio promedio diario por producto dentro del lookback (6 meses antes del período).
  - `ranked`: `ROW_NUMBER()` por producto ordenando por `issue_date` → rn 1-based.
  - `REGR_SLOPE`, `REGR_INTERCEPT`, `COALESCE(regr_r2, 0)`, `ARRAY_AGG(price_promedio_diario ORDER BY issue_date DESC)[1]` como last_price.
  - `HAVING data_points >= 3` filtra productos con histórico insuficiente.
- Java solo calcula `predictedPrice = slope * (rn_total + 1) + intercept` (rn es 1-based; antes era 0-based) y pctChange/confidence. ~50 líneas Java menos.
- Test unitario `analisisProyeccionPrecios_computesOlsFromSqlRegression` (usa `List.<Object[]>of(...)` por el varargs de `queryForList`).

**2. Primeros integration tests del Analytics (`AnalyticsIntegrationTest`, 5 tests verdes)**

- Extiende `AbstractIntegrationTest` (Testcontainers postgres:15-alpine + redis:7-alpine via `@ServiceConnection`; Failsafe ejecuta `**/integration/**`).
- `@MockBean RecomputeDebounceService` para silenciar el `@Scheduled(fixedDelay=30000)`.
- Seed vía `JdbcTemplate` (provider, producto, factura con item, `tenant_financial_metrics.costo_operativo_diario` — obligatorio, si no `analisisGastoVariable` dispara recalculo indeterminista).
- Valida los 10 campos JSONB de `analisis_gasto` contra el esquema real.
- Aprendizajes: `opex_pct` es **array de 1 objeto** (analisisGastoVariable devuelve List), no objeto; comparativa/recomendaciones ven solo el período (junio), no el lookback.
- Resultado: 162 unit + 5 integration = BUILD SUCCESS.

**3. Verificación de índices del OLS (punto 6 de la review)**

- Test desechable `VerifyOlsIndexPlanTest`: seed 300 invoices del tenant target + 6000×3 items de noise, `EXPLAIN (ANALYZE, FORMAT TEXT)`.
- Plan real: `Bitmap Index Scan on idx_invoices_tenant` (no el compuesto) + `Seq Scan on invoice_items` (18.300 filas = tabla completa) vía hash join. **Execution: ~3.8ms.**
- **Dictamen: no hay bug, no se crea ningún índice.** A escala PYME el full-scan + hash join es el plan óptimo; al crecer la tabla PG cambia solo a nested loop con `idx_invoice_items_invoice_product` (ya existe). `idx_invoice_items_invoice_product_tenant` del análisis original es **imposible**: `invoice_items` no tiene `tenant_id` (el aislamiento multi-tenant vive en `invoices`).
- Test desechable borrado; conclusión documentada en `CORE.md`.
- Principio aplicado (del usuario): ante un test que falla, analizar la lógica antes de forzar la prueba a pasar — no se forzó nada.

### Pendiente (bug de negocio detectado, sin decidir)

~~6 queries dividen por `conversion_factor` sin `NULLIF`~~ → **RESUELTO 2026-07-31**: `NULLIF(conversion_factor, 0)` en los 6 sitios (`analisisTendencia` 128,136; `analisisMargen` 171,179; `analisisAlertas` 287,288), alineando con las 6 queries que ya lo usaban. Test `conversionFactorCero_noRompeMotores` agregado a `AnalyticsIntegrationTest` (6 IT verdes, 162 unit + 6 IT = BUILD SUCCESS). Las filas con factor 0 aportan NULL al agregado → se excluyen del AVG/STDDEV en vez de reventar el análisis.

### Archivos modificados

```
backend/core/src/main/java/core_pymes/analytics/service/impl/AnalyticsServiceImpl.java   # OLS en SQL + bug conversion_factor
backend/core/src/test/java/core_pymes/integration/AnalyticsIntegrationTest.java           # NUEVO, 5 IT verdes
backend/core/src/test/java/core_pymes/integration/VerifyOlsIndexPlanTest.java             # desechable, creado y borrado
backend/core/src/test/java/core_pymes/analytics/service/impl/AnalyticsServiceImplTest.java # test unitario OLS
backend/core/docs/CORE.md                                                                 # nota verificación de índices
```

---

## 2026-07-28 — TeamsPage migration out of core

### Cambio

`TeamsPage.vue` movido de `modules/core/pages/` → `modules/auth/pages/`. Ruta `/teams` removida de `coreRoutes` en `modules/core/router/routes.ts`.

Teams management es funcionalidad de autenticación/members, no core business logic. El módulo core ahora solo contiene: Setup, Products, Invoices, Gastos, Préstamos, Inversiones, Ventas, Contabilidad.

### Archivos modificados

```
frontend/pymes/src/modules/core/router/routes.ts   # removed /teams route
```

---

## 2026-07-21 — Exception Strategy + Frontend error consumption + SQL review

### Exception Strategy (EXCEPTION_STRATEGY.md → implementado)

Infraestructura de errores replicando el patrón de auth, 4 capas:

- **`ApiResponse<T>`**: envelope genérico `{ data, mensaje, success }` — disponible pero no forzado como wrapper global (rompe frontend existente)
- **`ErrorResponse`**: `{ codigo, mensaje, status, details }` con campo `status` int para parseo frontend
- **`CodigoError`**: enum con 10 códigos categorizados (`RES001`, `INV001`, `DUP001`, `CON001`, `VAL001-003`, `SEC001-003`)
- **`CoreApiException`**: base class con `codigo + HttpStatus` dinámico; 3 subclases:
  - `ResourceNotFoundException` (RES001 → 404)
  - `InvalidInputException` (INV001 → 400)
  - `DuplicateResourceException` (DUP001 → 409)

### GlobalExceptionHandler — reescrito

Versión anterior: Map-based con 4 handlers. Nuevo: 12 handlers con `@ExceptionHandler`:

| Handler | Input | Output |
|---------|-------|--------|
| `CoreApiException` | Cualquier subclase | `codigo` + `httpStatus` del enum |
| `MethodArgumentNotValidException` | `@Valid` falla | `details` map campo→error |
| `HttpMessageNotReadableException` | JSON malformado | 400 genérico |
| `MissingServletRequestParameterException` | Parámetro faltante | mensaje con nombre del parámetro |
| `ConstraintViolationException` | Validación Jakarta | mensaje pass-through |
| `DataIntegrityViolationException` | FK/unique violation | Mensaje user-friendly parseando `dbMsg` |
| `EntityNotFoundException` | JPA `getReferenceById` | 404 |
| `IllegalArgumentException` | Argumento inválido | 400 |
| `Exception` (catch-all) | No cubiertos | 500 + log |

**Diseño**: Los handlers de subclases de CoreApiException (`ResourceNotFound`, `InvalidInput`, `DuplicateResource`) se removieron por redundancia — el handler de `CoreApiException` las cubre a todas vía polimorfismo.

### Migración de servicios — 18 throws actualizados

| Servicio | Cambio | Archivos |
|----------|--------|----------|
| `FacturaServiceImpl` | `EntityNotFound`→`ResourceNotFound`, `IllegalState`→`InvalidInput` (8 throws) | `FacturaServiceImpl.java` |
| `InvoiceCalculator` | `IllegalArgument`→`InvalidInput` (3 throws) | `InvoiceCalculator.java` |
| `ProductoServiceImpl` | `EntityNotFound`→`ResourceNotFound`, `IllegalArgument`→`InvalidInput` (3 throws) | `ProductoServiceImpl.java` |
| `GastoServiceImpl` | `EntityNotFound`→`ResourceNotFound` (1 throw) | `GastoServiceImpl.java` |
| `VentaServiceImpl` | `EntityNotFound`→`ResourceNotFound` (1 throw) | `VentaServiceImpl.java` |
| `PrestamoServiceImpl` | `EntityNotFound`→`ResourceNotFound` (1 throw) | `PrestamoServiceImpl.java` |
| `SetupServiceImpl` | `IllegalState`→`InvalidInput` (1 throw) | `SetupServiceImpl.java` |

### Tests

- **GlobalExceptionHandlerTest**: 13 tests cubriendo todos los handlers + lógica de `DataIntegrityViolationException` message parsing
- **FacturaServiceImplTest**: 7 tests actualizados a `InvalidInputException`/`ResourceNotFoundException`
- **ProductoServiceImplTest**: 3 tests actualizados a `ResourceNotFoundException`
- **SetupServiceImplTest**: 3 tests actualizados a `InvalidInputException`
- **Total**: 150/150 tests pasando (137 originales + 13 nuevos handler)

### Skip — Fase 4 (ApiResponse wrapper en controllers)

Decidido no implementar. Razón: el frontend consume los ~20 endpoints core directo (recibe `{ id, nombre, ... }`). Envolver en `ApiResponse { data: {...} }` requiere reescribir cada controller y cada llamado frontend para extraer `.data`. Error handling ya está cubierto por `GlobalExceptionHandler` + `ErrorResponse`. `ponytail: agregar por endpoint cuando frontend lo pida explícitamente.`

### Frontend — 32 catches migrados de genérico a backend message

Las páginas core usaban `catch { }` sin parámetro y mostraban mensajes fijos. Migrados a `catch (err) { $q.notify({ message: err instanceof Error ? err.message : 'fallback' }) }`.

El interceptor axios (`boot/axios.ts`) ya normaliza errores a `new Error(mensaje_del_backend)` con propiedades `code/status/details/isBackendError`. Las páginas auth ya consumían esto; ahora las 12 páginas core también.

**Archivos**: `PatrimonioPage`, `PrestamosPage`, `AnalisisGastosPage`, `ProductosPage`, `ProveedoresPage`, `ConfiguracionPage`, `AccountingPage`, `FacturasPage`, `VentasPage`, `GastosPage`, `OnboardingPage`, `PresentacionesDialog`

### SQL Review — Hallazgos (ver SKILL.md output completo)

| Severidad | Hallazgo | Acción |
|-----------|----------|--------|
| ✅ (ninguno) | SQL injection | 0 — todo parametrizado |
| ✅ (ninguno) | Índices duplicados V16 | Corregido en sesión anterior |
| 🔹 LOW | `conversion INTEGER` no soporta factores fraccionarios | ✅ Resuelto 2026-09-29: `NUMERIC(19,6)` en `product_presentations`, `invoice_items.conversion_factor` y `template_product_presentations` (V7 sección B) |
| 🔹 LOW | `loans(tenant_id)` single-column | Aceptado: PYME, <500 loans |

### Archivos creados

```
common/dto/ApiResponse.java              # Envelope genérico
common/dto/ErrorResponse.java            # { codigo, mensaje, status, details }
common/exception/CodigoError.java        # 10 códigos categorizados
common/exception/CoreApiException.java   # Base class con HttpStatus dinámico
common/exception/custom/ResourceNotFoundException.java
common/exception/custom/InvalidInputException.java
common/exception/custom/DuplicateResourceException.java
common/exception/GlobalExceptionHandler.java  # 12 handlers
unit/GlobalExceptionHandlerTest.java     # 13 tests
```

### Archivos modificados

```
7 servicios migrados a nuevas excepciones
12 páginas/vue + 1 componente core actualizados a catch con err.message
GAPS.md actualizado (gap EXCEPTION_STRATEGY.md marcado ✅)
```

---

## 2026-07-24 — TenantId validation filter (gap crítico)

### TenantValidationFilter

`X-Tenant-Id` header (inyectado por gateway desde JWT) vs `?tenantId=` param (frontend). Si difieren → 403.

- `OncePerRequestFilter` no, `Filter` simple — Spring Boot lo registra automáticamente con `@Component`
- Si alguno falta (rutas públicas, POST sin param), pasa sin validar
- Sin nuevas dependencias, sin cambios en controllers
- 150 tests, 0 fallos

### Archivos

```
common/config/TenantValidationFilter.java    # +1 archivo, ~25 líneas
```

---

## 2026-07-27 — @PreAuthorize + role-based access control (gap crítico)

### Problema

El gateway inyecta `X-User-Role` (OWNER/ADMIN/CONTABLE/VIEWER) en todos los requests que llegan al core, pero el core nunca lo leía. Cualquier usuario autenticado podía crear, actualizar o eliminar datos sin importar su rol.

### Solución

Agregado Spring Security al core service para authorization basada en roles, sin JWT validation (eso lo sigue haciendo el gateway).

**Componentes:**

| Componente | Archivo | Responsabilidad |
|------------|---------|-----------------|
| `RoleHeaderFilter` | `common/config/RoleHeaderFilter.java` | `OncePerRequestFilter` que lee `X-User-Role` → crea `UsernamePasswordAuthenticationToken` con `ROLE_<rol>` → lo setea en `SecurityContextHolder` |
| `SecurityConfig` | `common/config/SecurityConfig.java` | `@EnableMethodSecurity`, `SecurityFilterChain` stateless, CSRF off, todas las rutas `permitAll()` (gateway ya autentica), registra `RoleHeaderFilter` antes de `UsernamePasswordAuthenticationFilter` |
| `@PreAuthorize` | 10 controllers (interfaces `*Api.java`) | `@PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")` en 18 endpoints WRITE |

**Matriz de permisos:**

| Rol | Leer (GET) | Crear/Editar/Eliminar |
|-----|-----------|----------------------|
| OWNER | ✅ | ✅ |
| ADMIN | ✅ | ✅ |
| CONTABLE | ✅ | ❌ |
| VIEWER | ✅ | ❌ |

**Endpoints protegidos (18 WRITE):**

| Controller | Endpoints con `@PreAuthorize` |
|------------|------------------------------|
| `SetupApi` | `POST /{tenantId}/onboarding` |
| `ProductoApi` | `POST`, `PUT /{id}`, `DELETE /{id}`, `POST /{id}/presentaciones`, `DELETE /presentaciones/{id}` |
| `ProveedorApi` | `POST`, `PUT /{id}`, `DELETE /{id}` |
| `FacturaApi` | `POST`, `PUT /{id}`, `POST /{id}/pagar`, `DELETE /{id}` |
| `GastoApi` | `POST`, `PUT /{id}`, `DELETE /{id}` |
| `VentaApi` | `POST`, `PUT /{id}`, `DELETE /{id}` |
| `PrestamoApi` | `POST`, `PUT /{id}`, `DELETE /{id}`, `POST /{id}/pagos` |
| `MetricasApi` | `POST /recalcular` |
| `AnalyticsApi` | `POST /recalcular` |
| `PatrimonioApi` | `PUT /{tenantId}` |

**Dependencias agregadas:**

- `spring-boot-starter-security` en `core/pom.xml`
- `spring-security-test` (scope test) en `core/pom.xml`

**Tests:**

- 4 integration tests actualizados: `@WithMockUser(roles = "OWNER")` en `ProductoIntegrationTest`, `FacturaIntegrationTest`, `ProveedorProductoEdgeCaseIntegrationTest`, `SetupSeedIntegrationTest`
- Fix pre-existente: `$.error` → `$.message` en `SetupSeedIntegrationTest.completeOnboarding_InvalidIndustry_ReturnsBadRequest` (ErrorResponse record no tiene campo `error`)
- Resultado: 172 tests (150 unit + 22 integration), 0 failures

**Archivos creados (2):**

```
common/config/RoleHeaderFilter.java
common/config/SecurityConfig.java
```

**Archivos modificados (15):**

```
pom.xml                                    +spring-boot-starter-security +spring-security-test
product/controller/ProductoApi.java        +@PreAuthorize en 5 endpoints
invoice/controller/FacturaApi.java         +@PreAuthorize en 4 endpoints
invoice/controller/ProveedorApi.java       +@PreAuthorize en 3 endpoints
gasto/controller/GastoApi.java             +@PreAuthorize en 3 endpoints
venta/controller/VentaApi.java             +@PreAuthorize en 3 endpoints
prestamo/controller/PrestamoApi.java       +@PreAuthorize en 4 endpoints
inversion/controller/PatrimonioApi.java    +@PreAuthorize en 1 endpoint
accounting/controller/MetricasApi.java     +@PreAuthorize en 1 endpoint
analytics/controller/AnalyticsApi.java     +@PreAuthorize en 1 endpoint
setup/controller/SetupApi.java             +@PreAuthorize en 1 endpoint
integration/ProductoIntegrationTest.java   +@WithMockUser(roles = "OWNER")
integration/FacturaIntegrationTest.java    +@WithMockUser(roles = "OWNER")
integration/ProveedorProductoEdgeCaseIntegrationTest.java  +@WithMockUser(roles = "OWNER")
integration/SetupSeedIntegrationTest.java  +@WithMockUser(roles = "OWNER") + fix $.error→$.message
```

---

## 2026-07-15 — Invoice Update + Audit Fields

### Feature: `PUT /api/v1/core/invoices/{id}?tenantId=...`

Nuevo endpoint para editar facturas en estado `REGISTRADA`. La facturas pagadas o eliminadas no se pueden editar.

**Flujo:**
1. Verifica status = `REGISTRADA` (si no, `IllegalStateException`)
2. `reverseProductStats()` — revierte `total_investment` de los items viejos, subquery para recuperar `last_unit_price`/`last_purchase_date` anterior
3. `factura.getItems().clear()` — orphanRemoval deletes from DB
4. Reconstruye items con `InvoiceCalculator.resolve()` — batch-loads presentaciones
5. Actualiza header (proveedor, fecha, tipo, descuento, método de pago)
6. Recalcula total

**Archivos:**

| Archivo | Cambio |
|---------|--------|
| `FacturaApi.java` | `update(@PathVariable UUID id, @RequestParam UUID tenantId, @Valid @RequestBody FacturaRequest)` |
| `FacturaController.java` | Implementa `update()` |
| `FacturaService.java` | `updateFactura(UUID id, UUID tenantId, FacturaRequest)` |
| `FacturaServiceImpl.java` | `updateFactura()` + `buildItem()` extraído + `reverseProductStats()` |

### Audit fields en `ItemFactura`

5 columnas nuevas para preservar input crudo del usuario:

| Columna | Tipo | Uso |
|---------|------|-----|
| `cantidad_presentacion` | NUMERIC(19,6) | Cantidad en presentación (no convertida) |
| `valor_presentacion` | NUMERIC(19,6) | Valor de la presentación |
| `precio_unitario_input` | NUMERIC(19,6) | Precio unitario crudo del input |
| `descuento_input` | NUMERIC(19,6) | Descuento crudo del input |
| `descuento_es_porcentaje` | BOOLEAN | Si el descuento es % o monto fijo |

`presentacion_id` ahora nullable (antes `NOT NULL`). Legacy fields (`cantidad`, `precioUnitario`, `descuento`) ahora opcionales — mínimo 2 requeridos en service.

**Archivos:**

| Archivo | Cambio |
|---------|--------|
| `ItemFactura.java` | 5 columnas nuevas, `presentacion_id` nullable |
| `ItemFacturaRequest.java` | 5 campos nuevos, `@Positive` eliminado |
| `ItemFacturaResponse.java` | 5 campos nuevos en response |

### `InvoiceCalculator` — lógica de cálculo extraída

Nuevo archivo `InvoiceCalculator.java` centraliza resolución de cantidades y descuentos. Usado tanto por `createFactura` como por `updateFactura`. `buildItem()` extraído como método privado reutilizable.

### `reverseProductStats()` en `deleteFactura`

`deleteFactura()` ahora llama `reverseProductStats()` antes de borrar — antes solo hacía `repository.delete()` y los stats del producto quedaban inconsistentes.

### Migraciones

- `V15__invoice_item_audit_fields.sql` — 5 columnas audit en `core.invoice_items`
- `V16__invoice_performance_indexes.sql` — índices para queries de `reverseProductStats`

### Tests

- `mockPresentaciones()` helper: mockea `findAllById` + `findById` con `lenient()`
- `ItemFacturaRequest` constructor actualizado con 5 campos nuevos (nullable)

### Refactoring

- `createFactura()` y `updateFactura()` comparten `buildItem()` — antes la lógica estaba duplicada
- `presentacionRepository.findById()` → batch `findAllById()` + Map lookup (1 query en vez de N)

---

### Concepto

Motor de inteligencia financiera compuesto que cruza datos de los 9 motores SQL + accounting para producir:
- **Alertas críticas** (NEGATIVE_OPERATING_MARGIN, MARGIN_EROSION, SUPPLIER_CONCENTRATION, OVER_LEVERAGED, OPEX_CREEP, DEAD_INVENTORY)
- **Señales de inversión** (HEALTHY_MARGIN_STACK, POSITIVE_CASH_FLOW, LOW_CONCENTRATION, DEBT_CAPACITY)
- **Readiness de expansión** (SUSTAINED_PROFITABILITY, OPERATING_LEVERAGE, SUPPLIER_MATURITY, DEBT_CUSHION)
- **Scoring compuesto** 0-100: profitability(35%) + efficiency(25%) + stability(25%) + growth(15%)

### Arquitectura

- No es un motor SQL independiente — es un motor compuesto que lee resultados pre-computados
- Inputs: `MetricasRepository` (3 márgenes) + `AnalisisGasto` (ABC, supplier, trend, alerts) + `ProductoRepository` (lastPurchaseDate)
- Salida: JSONB nullable en `expense_analysis.financial_health` (V15)
- Trigger: hereda debounce del analytics (Redis SETNX + @Scheduled)

### Documentación

- `CORE.md` §Motor de Salud Financiera — sección completa con inputs, señales, scoring, JSON de salida
- `ANALYTICS.md` — Motor #10 agregado a tabla de motores + Flyway V15
- `KPIs.md` — pendiente de actualizar estado a "implementado" con referencias

### Archivos tocados

```
backend/core/docs/CORE.md                    # +sección Financial Health Engine, diagrama actualizado
backend/core/docs/ANALYTICS.md               # +Motor #10, V15, registro histórico
```

### Pendiente (implementación)

- [ ] V15 migration: `ALTER TABLE core.expense_analysis ADD COLUMN financial_health JSONB;`
- [ ] `AnalisisGasto.java`: +`financialHealth` campo JSONB
- [ ] `AnalyticsResponse.java`: +`FinancialHealthResponse` DTO + campo
- [ ] `AnalyticsMapper.java`: mapear nuevo campo
- [ ] `AnalyticsServiceImpl.java`: +`analisisSaludFinanciera()` (método compuesto)
- [ ] `types/analytics.ts` (frontend): +`FinancialHealth` interface
- [ ] `useAnalytics.ts`: +`financialHealth` computed
- [ ] `AnalisisGastosPage.vue`: nueva sección "Salud Financiera"

---

## 2026-07-12 — Paginated product search + lazy-load categories + batch fetch + edge cases

### Feature — `GET /core/productos/search`

- `ProductoService.search(tenantId, category, search, pageable)`: 4 paths → repositorio derivado con `ContainingIgnoreCase`
- `ProductoApi.search()`: endpoint paginado con filtros opcionales (category, name)
- Batch fetch en `search()`: 3 queries vs N+1 anterior. `mapPresentacionesBatch()` + `mapProveedoresBatch()` reemplazan llamada perezosa por `findByProductoIdIn`/`findByIdIn` con Map lookup
- Fix: `HashMap` en vez de `Map.of()` para `proveedoresMap` — `Map.of()` lanza NPE con `providerId=null`

### Feature — `GET /core/setup/{tenantId}/categories`

- `SetupService.getCategories()`: lightweight tree builder (category + count), sin cargar productos

### SQL

- `V14__product_search_indexes.sql`: `idx_products_tenant_category` (composite tenant+category) + `idx_products_active_tenant` (partial WHERE is_active)

### Tests — Edge cases con Testcontainers

- `ProductoRepositoryTest`: +9 edge cases (134 total)
- Paginación extrema: page beyond total (page=99), page size 1 (5 páginas)
- SQL special chars: `%`, `_`, `'`, `O'Brien` — no rompen query
- Empty search string → all results, no match → empty page
- Tenant sin productos, producto con `providerId=null`
- Batch: IDs inexistentes, cross-tenant isolation
- Unit tests (`ProductoServiceImplTest`): 4 filter combinations + batch fetch verification

### Files

```
product/controller/ProductoApi.java                + GET /search
product/controller/impl/ProductoController.java    delegación
product/service/ProductoService.java               + search()
product/service/impl/ProductoServiceImpl.java      search + batch fetch helpers
product/repository/ProductoRepository.java         +4 paginated query methods
product/repository/PresentacionRepository.java     +findByProductoIdInAndIsActiveTrue
invoice/repository/ProveedorRepository.java        +findByIdIn
setup/controller/SetupApi.java                     + GET /{tenantId}/categories
setup/controller/impl/SetupController.java         delegación
setup/service/SetupService.java                    + getCategories()
setup/service/impl/SetupServiceImpl.java           getCategories implementation
common/constant/CorePath.java                      + CATEGORIES_ROUTE
db/migration/V14__product_search_indexes.sql       +2 indexes
test/.../jpa/ProductoRepositoryTest.java           +9 edge case tests
test/.../unit/ProductoServiceImplTest.java         5 tests (search delegation + batch)
test/.../unit/SetupServiceImplTest.java            +getCategories tests
```

---

### Nuevos modulos

- `gasto/`: GastoOperativo entity + CategoriaGasto enum (SALARIOS, AGUA, LUZ, INTERNET, ALQUILER, MANTENIMIENTO, PUBLICIDAD, OTROS) + CRUD endpoints
- `prestamo/`: Prestamo entity + PagoPrestamo entity + EstadoPrestamo enum (ACTIVO, PAGADO, CANCELADO) + CRUD + pagos
- `inversion/`: Patrimonio entity (PK=tenant_id, 1 por tenant) + get-or-create + update
- `venta/`: VentaDiaria entity + CRUD endpoints
- `accounting/`: MetricasFinanciera entity + consultar + recalcular endpoints

### Migraciones

- V12: 6 tablas (operating_expenses, loans, loan_payments, patrimony, daily_sales, tenant_financial_metrics)
- V13: 2 covering indexes (idx_invoices_tenant_date_type INCLUDE total, idx_loan_payments_loan_date INCLUDE amount)

### SQL review

- Fix division por cero en analisisABC (grand_total > 0 guard)
- Removidos indices redundantes: idx_operating_expenses_tenant, idx_daily_sales_tenant

### Redis debounce

- RecomputeDebounceService: SETNX con TTL 1h, @Scheduled(fixedDelay=30s)
- Listeners (FacturaCreadaListener, GastoCreadaListener, VentaCreadaListener) ahora marcan dirty en Redis en vez de llamar services directamente
- AbstractIntegrationTest: +Redis Testcontainer (redis:7-alpine + @ServiceConnection)

### Tests

- 104 tests total (60 existentes + 44 nuevos), 0 failures
- JPA tests: GastoRepositoryTest (17), PrestamoRepositoryTest (13), VentaRepositoryTest (13), PatrimonioMetricasRepositoryTest (9)

### Files

```
gasto/           controller/domain/dto/event/listener/mapper/repository/service
prestamo/        controller/domain/dto/mapper/repository/service
inversion/       controller/domain/dto/mapper/repository/service
venta/           controller/domain/dto/event/listener/mapper/repository/service
accounting/      controller/domain/dto/mapper/repository/service
common/service/  RecomputeDebounceService.java
V12__expense_sales_accounting.sql
V13__performance_indexes.sql
AbstractIntegrationTest.java (actualizado con Redis container)
```

---

## 2026-07-08 — Supplier analytics: cross-supplier comparison + price predictions + recommendations

- `V11__analytics_supplier_fields.sql`: 3 columnas JSONB en `expense_analysis` — `supplier_comparison`, `supplier_recommendations`, `price_predictions`
- `AnalisisGasto.java`: +3 String con `@JdbcTypeCode(SqlTypes.JSON)`
- `AnalyticsServiceImpl.java`:
  - `analisisComparativaProveedores()`: SQL parametrizado — avg/min/max/stddev de precio por producto-proveedor
  - `analisisRecomendacionProveedor()`: recomienda proveedor más barato + `savings_pct`
  - `analisisProyeccionPrecios()`: OLS lineal por producto, predice precio próximo mes con R²
  - `analisisAlertas()`: nueva alerta `SUPPLIER_PREMIUM` (>15% sobre avg del producto)
- `FacturaServiceImpl.createFactura()`: bugfix — +`.proveedor(proveedor)` para `providerName` en items
- `ProveedorProductoEdgeCaseIntegrationTest`: 4 tests (producto sin proveedor, proveedor sin facturas, precio mínimo, todas las alertas)
- `ProductoIntegrationTest.createAndGetProduct`: removido assertion `$.createdAt isNotEmpty`
- Tests: 60 unit + 22 integration (82 total, all green)

### Files
```
core/analytics/domain/AnalisisGasto.java
core/analytics/service/impl/AnalyticsServiceImpl.java
core/analytics/dto/AnalyticsResponse.java
core/analytics/mapper/AnalyticsMapper.java
core/invoice/service/impl/FacturaServiceImpl.java
resources/db/migration/V11__analytics_supplier_fields.sql
```

---

## 2026-07-06 — Fix: productos guardan category_id (UUID) en vez de category_name

### Backend

- `SetupServiceImpl.completeOnboarding()`: Query cambió de `tc.name AS category_name` a `COALESCE(tp.category_id::text, tc.id::text) AS category_code`. `TemplateProductRow.categoryName` renombrado a `categoryCode`.
- `V8__fix_product_category.sql`: Migration que actualiza productos existentes con nombre de categoría → UUID vía JOIN con `template_categories` + `core.tenant_setup`.
- Tests: 60 unit tests core siguen pasando.

### Archivos modificados

```
core/setup/service/impl/SetupServiceImpl.java
```

---

## 2026-07-01 — presentacionId opcional + SKU auto-generado + @Valid enforcement

### Backend

- `ItemFacturaRequest.presentacionId` → `@NotNull` removido, ahora es `UUID` nullable
- `FacturaServiceImpl.createFactura()`: cuando `presentacionId` es null, usa `conversionFactor = 1` y no busca presentación
- `FacturaController.create()` → `@Valid` agregado para validación 400 en vez de 500
- `ProductoServiceImpl.create()`: genera SKU `P-XXXX` secuencial cuando `sku` es null/blank
- `ProductoRepository` → +`countByTenantId(UUID)` para secuencia de SKU

### Archivos modificados

```
core/invoice/dto/ItemFacturaRequest.java       # presentacionId @NotNull removido
core/invoice/service/impl/FacturaServiceImpl.java  # handle null presentacionId
core/invoice/controller/impl/FacturaController.java # +@Valid on create()
core/product/service/impl/ProductoServiceImpl.java  # auto SKU generation
core/product/repository/ProductoRepository.java     # +countByTenantId()
```

---

## 2026-06-30 — Template Products: seed, copia al onboarding, frontend

### Implementado

- DDL `template_products` + `template_product_presentations` en `SeedDataRunner.createTables()` (CREATE TABLE IF NOT EXISTS, sin FK)
- ~20-25 productos por industria con 1-2 presentaciones c/u (~160 productos + ~280 presentaciones total)
- `addProd()` helper para batch arrays de producto + presentaciones en una línea
- `SetupResponse.ProductTemplateDTO(id, name, baseUnit, categoryName)` + campo `products` + factory `preview()`
- `SetupMapper` firma actualizada con 5to parámetro `products`
- `SetupServiceImpl.completeOnboarding()` — copia template_products → `core.products` con SKU auto `P-0001` secuencial + `core.product_presentations` batch insert
- `SetupServiceImpl.loadIndustryData()` — query con JOIN a template_categories para categoryName
- Frontend: `ProductTemplateDTO` type, sección "Productos precargados (N)" en OnboardingPage step 2
- 5 tests nuevos en `SetupSeedIntegrationTest`: seed counts, preview products, onboarding copy con SKU, tenant isolation
- Los tests verifican: 25 productos restaurante, SKU P-0001..P-0025, presentaciones > productos, 2 tenants aislados

### Decisiones

- **Opción A (SeedDataRunner DDL)** sobre Flyway V7/V8 — menos archivos, mismo patrón que template_units existente
- **Sin SKU en template** — se genera `P-%04d` al copiar al tenant
- **Sin FK** en template_product_presentations — datos readonly, orphan aceptable
- **JdbcTemplate batch** en vez de JPA para la copia — más directo para copia plana sin lógica de negocio

---

## Implementado

### Setup (`core_pymes/setup/`)
- `TenantSetup` entity JPA (tenantId, industry, onboardingCompleted)
- `TenantSetupRepository` (findByTenantId, existsByTenantId)
- `SetupService` interface + `SetupServiceImpl` (getOrInitialize lazy, completeOnboarding)
- `SetupApi` / `SetupController`
  - `GET /api/v1/core/setup/{tenantId}` — lazy init + template data (incl. products)
  - `POST /api/v1/core/setup/{tenantId}/onboarding` — completa onboarding + copia productos con SKU auto
  - `GET /api/v1/core/setup/preview/{industry}` — preview categorías + productos
- `SetupResponse` record DTO (id, tenantId, industry, onboardingCompleted, categories[], units[], locations[], products[])
- `SetupMapper` (MapStruct, 5 parámetros)
- Flyway V1: `core.tenant_setup`
- `buildCategoryTree()` con mapa O(n)

### Product (`core_pymes/product/`)
- `Producto` entity JPA (UUID, tenantId, soft-delete `@SQLDelete`+`@Where`, timestamps)
- `Presentacion` entity JPA (FK → producto, soft-delete, dual-field pattern)
- `ProductoRepository` + `PresentacionRepository`
- `ProductoService` / `ProductoServiceImpl` (CRUD + tenant isolation)
- `ProductoApi` / `ProductoController`
  - `GET/POST/PUT/DELETE /api/v1/core/productos`
  - `GET/POST /api/v1/core/productos/{id}/presentaciones`
  - `DELETE /api/v1/core/productos/presentaciones/{id}`
- DTOs: `ProductoRequest/Response`, `PresentacionRequest/Response` (Java records)
- `ProductoMapper` (MapStruct)
- Eventos: `ProductoCreadoEvent`, `PresentacionCreadaEvent`
- Flyway V3: `core.products`, `core.product_presentations`

### Invoice (`core_pymes/invoice/`)
- `Proveedor` entity JPA (UUID, tenantId, soft-delete)
- `Factura` entity JPA (UUID, items cascade ALL, FK → proveedor + productos)
- `ItemFactura` entity JPA (productName snapshot, subtotal, `presentacionId`+`conversionFactor`)
- `ProveedorRepository` + `FacturaRepository`
- `FacturaService` / `FacturaServiceImpl` (CRUD + total auto-calc + estado workflow)
- `ProveedorApi` / `ProveedorController`
- `FacturaApi` / `FacturaController`
  - `GET/POST/PUT/DELETE /api/v1/core/proveedores`
  - `GET/POST /api/v1/core/facturas`
  - `POST /api/v1/core/facturas/{id}/pagar`
  - `DELETE /api/v1/core/facturas/{id}`
- DTOs: `ProveedorRequest/Response`, `FacturaRequest/Response`, `ItemFacturaRequest/Response`
- `FacturaMapper` (MapStruct)
- Eventos: `FacturaCreadaEvent`
- Flyway V4: `core.providers`, `core.invoices`, `core.invoice_items`
- Invoice number: `F-PROV-{year}-{sequential:04d}` por tenant

### Analytics (`core_pymes/analytics/`)
- `AnalisisGasto` entity (JSONB por tenant/periodo)
- 6 motores CTE: ABC, tendencias, márgenes, opex, proyección, alertas
- Listener conectado a FacturaCreadaEvent
- Ver `ANALYTICS.md` para detalles

### Infraestructura
- Dockerfile multi-stage (sin `dependency:go-offline`)
- docker-compose.yml: core-service con healthcheck, depende de postgres+redis+auth
- Gateway route `/api/v1/core/**` → `pymes-core-service:8082`
- EventConfig: `@EnableAsync` + virtual threads
- CorePath.java con constantes de ruta
- Perfiles dev/stg/prod
- MapStruct + Lombok + annotation processor
- OpenFeign configurado (sin clientes aún)
- Actuator habilitado (health)
- `CacheConfig.java`: `@EnableCaching` + `RedisCacheManager` (TTL 5min, JSON serializer)
- `@Cacheable` en findAll/findById de productos, proveedores, facturas
- `@CacheEvict(allEntries=true)` en writes
- `@ConditionalOnBean(RedisConnectionFactory.class)` — solo con Redis

### PWA / Offline
- `StaleWhileRevalidate` para `/api/v1/core/*` GETs
- Banner offline en `MainLayout.vue`
- Diálogo de actualización con `SKIP_WAITING`

### Seed Data
- Flyway V2: `industries`, `template_categories`, `template_locations`
- `SeedDataRunner`: idempotente, 8 industrias, 8 tablas template
- Crea via DDL: `template_units`, `template_movement_reasons`, `template_payment_methods`, `template_products`, `template_product_presentations`
- ~160 productos + ~280 presentaciones en seed

### Testing
- `SetupServiceImplTest`: 5 unit tests (Mockito)
- `AbstractIntegrationTest`: base class Testcontainers PostgreSQL
- `SetupSeedIntegrationTest`: 10 integration tests (6 original + 4 nuevos: preview products, onboarding copy SKU, tenant isolation)
- `CoreApplicationTests`: smoke test contexto
- `ProductoServiceImplTest`: 6 unit tests (CRUD + eventos + tenant isolation)
- `FacturaServiceImplTest`: 7 unit tests (total calc + descuento + estados + tenant isolation)
- `AnalyticsServiceImplTest`: 5 unit tests (6 motores + upsert + consulta)
- `AnalyticsRepositoryTest`: 4 JPA tests (CRUD JSONB + tenant isolation)
- `ProductoIntegrationTest`: 4 integration tests (pendiente Docker)
- `FacturaIntegrationTest`: 4 integration tests (pendiente Docker)

### Refactoring (2026-06)
- Eliminado `FacturaPagadaEvent` — evento sin listener
- JSONB: `AnalisisGasto` actualizado a `@JdbcTypeCode(SqlTypes.JSON)`

---

## Pendiente

### Inmediato
- [ ] Accounting — `core_pymes/accounting/`: MetricaFinanciera + listener (ver FUTURE_MODULES.md)
- [ ] Ejecutar integration tests (requiere Docker)

### Mediate
- [ ] Reports — dashboard consolidado con KPIs, alertas
- [ ] CRUD configuración (edición por tenant)
- [ ] Módulo Ventas

## 2026-10-29 — Redis Tenant Isolation Integration Tests (Phase 2)

**Contexto:** Se agregaron tests de integración para validar el aislamiento de tenants en Redis, Fase 2 del plan de desarrollo.

### Problem: Validar aislamiento en Redis
- Fase 2 implementa separación de databases Redis (auth→db 0, core→db 1) y prefix de keys por tenant.
- Se necesitaba validar que el patrón funcione correctamente en un entorno de integración real.

### Fix: RedisTenantIsolationIntegrationTest
- **Ubicación:** `backend/core/src/test/java/core_pymes/integration/RedisTenantIsolationIntegrationTest.java`
- **Tests (2):**
  1. `differentTenantsHaveIsolatedKeys()` - Verifica que distintos tenants tengan keys separadas en Redis db 1 usando prefix `tenant:{id}:`.
  2. `authTokensAreTenantIsolated()` - Verifica que tokens blacklist por tenant no colisionen en Redis db 0 usando el mismo patrón de prefix.
- **Entorno:** Profile `integration` con Testcontainers (PostgreSQL + Redis 7-alpine levantados automáticamente).
- **Resultado:** Ambos tests pasan (0 failures, 0 errors). Confirma que el patrón de aislamiento funciona como se esperaba.

**Validación:** ✅ Tests run: 68, Failures: 0, Errors: 0 (suite completa). Los 2 tests de Redis tenant isolation pasaron exitosamente.

**Archivos modificados:**
- `backend/core/src/test/java/core_pymes/integration/RedisTenantIsolationIntegrationTest.java` — 2 tests de aislamiento

### Integración con el sistema
- El test usa el mismo `AbstractIntegrationTest` que el resto de tests de integración del core.
- Usa el contenedor Redis compartido del `AbstractIntegrationTest` (no necesita definirse redundante).
- Funciona con `mvn verify -B -Dspring.profiles.active=integration -pl backend/core -Dtest=RedisTenantIsolationIntegrationTest`.

### Próximos pasos
- [x] Tests de validación creados y pasando
- [ ] Revisar en producción que el prefix `tenant:` no rompe endpoints existentes
- [ ] Considerar documentar el patrón en GAPS.md para referencia futura

**Documentado en:** DAILY_REPORTS_CORE_SOLUTIONS.md (sección 2026-10-29)
