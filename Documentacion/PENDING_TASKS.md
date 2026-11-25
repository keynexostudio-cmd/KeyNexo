# Tareas Pendientes — AndroidRemote

*Actualizado en Fase D.2.8.1 (candidata combinada en `feature/d2.8-function-keys`) (2026-11-25)*

## 1. Pendiente de validación física y aprobación explícita (inmediato)
- **Validación física combinada (Fase D.2.8 + D.2.8.1):** Probar `D:\Downloads\AndroidRemote\Pruebas\Android\AndroidRemote.apk` (SHA-256 `B79701CB96454BC7737497526E79217C0298234F517962EDDAE83C4D92FB099A`) contra el receptor Windows estable actual (sin necesidad de cerrarlo ni recompilar Windows).
- **Promoción y fusión Git (solo tras aprobación física):** Promover a `Actual\Android\` y fusionar `feature/d2.8-function-keys` en `main`.
- **Autorización explícita de limpieza histórica (pendiente, cero archivos eliminados):** `staging\`, `backups\`, `diag-c5-2-c8\` y `windows-receiver\iniciar-receptor.bat` (~192.76 MiB; respaldos verificados 719/719 y 9/9 en `Respaldo\`).

## 2. Validación física de seguridad pendiente (obligatoria antes de activar Fase D.3)
- Prueba física real con un **segundo dispositivo Android** (exclusividad `SERVER_BUSY`, rechazo de no autorizados y revocación en vivo).
- Revisión formal de seguridad del broker elevado antes de activación en producción.

## 3. Futura Fase D.3 — Control Elevado Automático (NO implementada)
- Sin temporizadores, sin cuentas regresivas, sin expiración artificial, sin renovaciones periódicas ni activación/desactivación manual rutinaria; aprovisionamiento administrativo inicial, instalación protegida (`C:\Program Files\AndroidRemote\`), política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), gestión automática de entrada elevada, broker acotado separado del receptor en Medium IL, revocación y desactivación de emergencia. Fuera de alcance: UAC Secure Desktop, pantalla de bloqueo e inicio de sesión.

## 4. Hoja de ruta futura adicional (NO implementada)
- **Fase E — Instalador oficial de Windows**, **Teclado Inteligente Adaptativo** (investigación de HeliBoard / AOSP LatinIME / FlorisBoard, sin APIs propietarias de Gboard), **USB** y **Bluetooth**.
