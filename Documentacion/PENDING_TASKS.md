# Tareas Pendientes — AndroidRemote

*Actualizado en Fase D.2.8.2 — Versión Estable `stable-d2.8.1` (2026-11-25)*

## 1. Requisitos obligatorios previos a activar Fase D.3 en producción
- **Pruebas físicas de seguridad con un segundo dispositivo Android:** exclusividad de cliente (`SERVER_BUSY`), rechazo de acceso no autorizado y revocación en vivo.
- **Revisión formal de seguridad del `InputBroker` elevado** antes de habilitar el control elevado en producción.

## 2. Próxima fase mayor — Fase D.3: Control Elevado Automático (NO implementada; espera aprobación explícita)
- Gestión automática de entrada elevada comparable a un teclado y ratón físicos.
- **Eliminado definitivamente:** temporizadores artificiales de expiración, cuentas regresivas, renovaciones periódicas y activación/desactivación manual rutinaria.
- **Requisitos obligatorios:** autorización administrativa inicial explícita en Windows cuando se requiera, instalación protegida (`C:\Program Files\AndroidRemote\`), política de autorización persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), persistencia segura tras reinicios del receptor y de Windows, autenticación de dispositivo, revocación, mecanismo de desactivación administrativa de emergencia, `InputBroker` estrictamente acotado con IPC mutuo seguro y comportamiento *fail-closed*.
- **Límites inalterables:** sin debilitar UAC ni protecciones de escritorio seguro; UAC Secure Desktop, pantalla de bloqueo e inicio de sesión permanecen fuera de alcance.

## 3. Autorización explícita de limpieza histórica (Pendiente — Cero archivos eliminados)
Respaldos históricos verificados en `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719) y `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip` (9/9). Pendiente de autorización explícita del usuario para eliminar originales (`staging\`, `backups\`, `diag-c5-2-c8\`, `windows-receiver\iniciar-receptor.bat` — ~192.76 MiB).

## 4. Hoja de ruta futura adicional (NO implementada)
- **Teclado inteligente adaptativo:** aprendizaje individual de desviaciones táctiles, objetivos táctiles adaptativos, diccionarios español/inglés, predicción, autocorrección configurable y dictado por voz (investigación previa: HeliBoard, AOSP LatinIME y FlorisBoard; sin APIs propietarias de Gboard).
- **Conectividad adicional:** USB y Bluetooth.
- **Instalador oficial de Windows (Fase E):** despliegue `.NET 10`, inicio automático opcional con Windows, bandeja del sistema y actualizaciones seguras.
- **Distribución gratuita futura de la aplicación Android.**
