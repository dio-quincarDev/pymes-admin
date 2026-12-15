# Seguridad

> **Última verificación:** 2026-12-14 · **Estado:** Labs 1, 2 y 3 cerrados (0 hallazgos abiertos) ·
> Entorno activo: staging (`develop`).

Pymeq es un SaaS multi-tenant en desarrollo. La seguridad se documenta y se prueba contra el
stack real, no solo con análisis estático.

`Source: security/README.md`, `docs/architecture/ci-cd.md`, `.github/workflows/ci.yml`

## Reportar una vulnerabilidad

No abras un issue público. Usa **GitHub Security Advisories**:

<https://github.com/dio-quincarDev/pymes-admin/security/advisories/new>

Incluye impacto, pasos para reproducir, commit afectado y, si puedes, una prueba de concepto.
No envíes datos reales de clientes ni credenciales. Intentaré responder en un máximo de 7 días.

No hay programa de bug bounty.

## Alcance

- Aislamiento entre tenants (auth, gateway, core).
- Autenticación y sesiones (JWT, refresh, RBAC).
- Exposición de datos y secretos.
- Configuración de infraestructura y CI/CD.

Fuera de alcance: ingeniería social, denegación de servicio volumétrica y pruebas contra
entornos de terceros.

## Documentación

- [Auditoría de aislamiento multi-tenant (Lab 1, cerrado)](security/audit-tenant-isolation.md)
- [Auditoría de lógica de negocio (Lab 2, cerrado)](security/audit-business-logic.md)
- [Threat model (Lab 3, cerrado): TM-01…TM-10](security/threat-model.md)
- [Índice de hallazgos DS-001…DS-031](security/README.md)
- [Escáneres en CI (Semgrep informativo · Trivy bloqueante)](security/scanners.md)
- [Flujo de CI/CD](docs/architecture/ci-cd.md)
- [Gestión de secretos](deployment/SECRETS.md)
- [Diferencias documento/código](docs/GAPS.md)

La línea base de los hallazgos es la auditoría externa de **DEXA Panamá** (análisis estático del
commit `759f6d00`, 2026-10-31). La reproducción dinámica, la remediación y los tests de
regresión son trabajo propio. Los scripts de reproducción son **solo para entorno local**
(usuarios `@audit-test.local`); no ejecutarlos contra staging ni producción.
