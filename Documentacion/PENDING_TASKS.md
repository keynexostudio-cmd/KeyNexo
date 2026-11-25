# Tareas Pendientes — AndroidRemote

*Actualizado en Fase D.2.8 (candidata en `feature/d2.8-function-keys`) (2026-11-25)*

## 1. Pendiente de validación física y aprobación explícita (inmediato)
- **Validación física de Fase D.2.8 (Android):** Probar `D:\Downloads\AndroidRemote\Pruebas\Android\AndroidRemote.apk` (SHA-256 `118AF7397306F33D3180BDD3F6A5EA33310D92D66F3AE9F8653FEE406BFE7510`) contra el receptor Windows actual (sin necesidad de cerrarlo ni cambiarlo).
- **Promoción y fusión Git (solo tras aprobación física):** Promover a `Actual\Android\` y fusionar `feature/d2.8-function-keys` en `main`.
- **Autorización explícita de limpieza histórica (pendiente, cero archivos eliminados):** `staging\`, `backups\`, `diag-c5-2-c8\` y `windows-receiver\iniciar-receptor.bat` (~192.76 MiB; archivos históricos verificados 719/719 y 9/9 en `Respaldo\`).

## 2. Validación física de seguridad pendiente (obligatoria antes de activar Fase D.3)
- Prueba física real con un **segundo dispositivo Android** (exclusividad `SERVER_BUSY`, rechazo de dispositivo no autorizado y revocación en vivo).
- Revisión formal de seguridad del broker elevado antes de activación en producción.

## 3. Próxima fase mayor — Fase D.3: Control Elevado Automático (NO implementada)
- Sin temporizadores, sin cuentas regresivas, sin expiración artificial, sin renovaciones periódicas ni activación/desactivación manual rutinaria.
- Aprovisionamiento administrativo inicial explícito, instalación protegida (`C:\Program Files\AndroidRemote\`), política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), gestión automática de entrada elevada, arranque y recuperación segura del broker, autenticación mutua IPC, autorización independiente por dispositivo, revocación, desactivación administrativa de emergencia y *fail-closed*.
- Fuera de alcance: UAC Secure Desktop, pantalla de bloqueo e inicio de sesión de Windows.

## 4. Hoja de ruta futura adicional (NO implementada)
- **Fase E — Instalador oficial de Windows** (autocontenido `.NET 10`, inicio opcional con Windows, acceso directo, bandeja, actualizaciones seguras).
- **Teclado Inteligente Adaptativo** (investigación previa de HeliBoard / AOSP LatinIME / FlorisBoard; precisión táctil, toques entre teclas, objetivos adaptativos, aprendizaje individual, diccionarios ES/EN, predicción, autocorrección, contexto, dictado y gestos; sin APIs propietarias de Gboard).
- **Conectividad adicional:** USB y Bluetooth.
