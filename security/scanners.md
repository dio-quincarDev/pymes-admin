# Escáneres en CI (Fase 2)

Dos escáneres complementarios corren en `.github/workflows/ci.yml` sobre cada push a
`feature/**`, `develop` y `main`, y en cada PR a `develop`/`main`. En esta primera fase son
**informativos**: reportan, no bloquean.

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
```

## Criterio para pasar a bloqueante

La decisión se toma con la línea base, no antes:

1. Acumular al menos 3 corridas y clasificar cada hallazgo como verdadero o falso positivo.
2. Bloquear solo lo que tenga **cero falsos positivos conocidos** y un dueño claro.
3. Semgrep: pasar a `--error` con las reglas que queden tras curar el ruido. Los falsos
   positivos justificados se marcan con `nosemgrep` y un comentario con el motivo.
4. Trivy: pasar a `exit-code: '1'` solo con `ignore-unfixed: true`; un CVE sin versión
   corregida no debe frenar un deploy. Las excepciones aceptadas se documentan en
   `.trivyignore` con su justificación.
5. Todo cambio a bloqueante va en su propio PR, para que el equipo sepa que el CI ahora
   puede detener merges.

## Limitaciones

- Semgrep no entiende el contexto de negocio ni el aislamiento multi-tenant; por eso no vio
  los hallazgos del [Lab 1](audit-tenant-isolation.md). Los escáneres complementan la
  auditoría, no la sustituyen.
- Trivy escanea el sistema de archivos: no construye imágenes ni ejecuta el stack. Eso queda
  en el CD.
- Mientras sean informativos, un CI verde no significa "sin hallazgos": hay que mirar los
  artefactos.
