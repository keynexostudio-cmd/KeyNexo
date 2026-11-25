# Estado del Proyecto — AndroidRemote

*Consolidado: Fase D.2.5.2 — Versión Estable `stable-d2.5.1` (2026-11-25)*

## Versión estable actual (`Actual\` — Promovida y Verificada)
- **Android (Estable, Fase D.2.5.1):** `D:\Downloads\AndroidRemote\Actual\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes
  - SHA-256: `D915EE155893EEEAE1CB407393E79A09062240D635A1715A7D36A0C7436924BA`
  - Certificado APK Signature Scheme v2: `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D`
- **Windows (Estable, Fase D.2.5.1):** `D:\Downloads\AndroidRemote\Actual\Windows\AndroidRemote.Receiver.exe` (entorno completo 9/9 archivos)
  - `AndroidRemote.Receiver.exe`: `86C597188AD7EEB5D4E6B3DCDE50307CB3D5E2A8F3DA3CC8BAA650F79108D45C`
  - `AndroidRemote.Receiver.dll`: `155FDAF07F9CC9185865DDD83B34810DA410A6E431EA5254A891747BA54A1A8F`
  - `AndroidRemote.InputCore.dll`: `D8CA19796149C77DA8E9612DF88A3788DCEF5E3137723DCF76F76D47B410DFC4`
  - Lanzador permanente: `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`

## Resultados de validación (Fase D.2.5.1 / D.2.5.2)
- **Validación física:** **14/15 Correcto**, **0 Fallido**, **0 No probado**, **1 No disponible** (Prueba 15 — exclusividad con un segundo teléfono Android físico no disponible; NO clasificada como aprobada).
- **Pruebas automatizadas:** **138/138 aprobadas** (**29/29** Android JVM + **109/109** Windows).
- **Revisión técnica final de seguridad:** Aprobada sin defectos bloqueantes (1 observación menor no bloqueante documentada: el jitter `+10%` sobre el techo de `30 s` puede programar hasta `33 s`; pendiente de ajuste en futura compilación de mantenimiento).

## Control de versiones local (Git) y Respaldos
- **Rama principal:** `main` (repositorio exclusivamente local, cero remotos).
- **Etiqueta estable actual:** `stable-d2.5.1`.
- **Etiqueta estable anterior preservada:** `stable-d2.7` (commit `b70961f`).
- **Respaldo estable anterior verificado:** `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.5.1\` (19 archivos verificados por SHA-256: Android D.2.6.4 + Windows D.2.6.2 + lanzador + documentación + referencia Git, 0 secretos).
- **Archivos históricos preservados (sin eliminaciones):** `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719) y `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip` (9/9). Limpieza de originales pendiente de autorización explícita.

## Próxima fase planificada (NO implementada)
- **Fase D.3 — Control elevado automático de aplicaciones** (sin temporizadores, sin cuentas regresivas ni renovaciones periódicas; política persistente protegida por administrador; requiere pruebas físicas de seguridad con segundo Android y revisión formal antes de activación en producción).
