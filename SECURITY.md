# Seguridad

Pymeq es un SaaS multi-tenant en desarrollo. La seguridad se documenta y se prueba contra el
stack real, no solo con análisis estático.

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

- [Auditoría de aislamiento multi-tenant (Lab 1)](security/audit-tenant-isolation.md)
- [Índice de hallazgos](security/README.md)
- [Escáneres en CI](security/scanners.md)
- [Gestión de secretos](deployment/SECRETS.md)

La línea base de los hallazgos es la auditoría externa de **DEXA Panamá** (2026-10-31). La
reproducción dinámica, la remediación y los tests de regresión son trabajo propio.
