# Arquitectura — AndroidRemote

*Actualizado en Fase D.2.5.2 — Etiqueta `stable-d2.5.1`*

## Organización Permanente y Control de Versiones
- `Actual\`: Versión estable consolidada (`Android` D.2.5.1 y `Windows` D.2.5.1, 9/9 archivos).
- `Pruebas\`: Reservado para candidatas futuras (conserva actualmente el receptor en ejecución del usuario hasta reinicio manual seguro).
- `Respaldo\`:
  - `Stable-pre-D.2.5.1\` (Android D.2.6.4 + Windows D.2.6.2 + manifiesto SHA-256).
  - `Windows-D.2.4\` y `Android\AndroidRemote.apk` (D.2.3).
  - `Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719) y `Diagnostico-Historico\diag-c5-2-c8.zip` (9/9).
- `Documentacion\`: Documentación autoritativa (7 archivos).
- `.git\`: Repositorio Git exclusivamente local (`main` en `stable-d2.5.1`, preservando `stable-d2.7` en `b70961f`, cero remotos).

## Reconexión Automática Segura y Reemplazo Atómico de Sesión Obsoleta (`stable-d2.5.1`)
- **Windows (`TcpRemoteServer.cs`):**
  - Timeout de inactividad de **`18 s`** frente al latido Android de **`8 s`** (margen de 2 latidos + 2 s de planificación; limpia sockets semiabiertos tras pérdida abrupta de Wi-Fi).
  - Reemplazo atómico bajo `_authOwnershipLock` **exclusivamente tras TLS 1.2/1.3 + autorización vigente + verificación ECDSA P-256 sobre nonce fresco de 32 bytes** y coincidencia exacta de `ClientDeviceId`.
  - Fencing en dos capas: `TcpRemoteServer.ProcessCommandAsync` (`!session.IsClosing && ReferenceEquals(_activeSession, session)`) e `InputRecoveryCoordinator` (`sessionId == _activeSessionId`). La limpieza diferida en `finally` no puede alterar una sesión más nueva.
  - Otro dispositivo autorizado distinto recibe `SERVER_BUSY|ACTIVE_CLIENT` sin desplazar al propietario activo; dispositivos no autorizados o revocados reciben `AUTH_FAIL|UNAUTHORIZED`.
- **Android (`AutoReconnectPolicy.kt` + `ConnectionViewModel.kt` + `RemoteConnectionService.kt`):**
  - `disconnect(isUserInitiated)` distingue cierre del sistema (`onDestroy`, `false`) de desconexión manual del usuario (`true`).
  - Backoff acotado `2s → 4s → 8s → 15s → 30s` (fallos transitorios) y `5s → 10s → 20s → 30s` (`SERVER_BUSY` temporal), suspensión sin Wi-Fi mediante `ConnectivityManager.NetworkCallback`, redescubrimiento UDP no confiable (IP actualizada solo tras SPKI + ECDSA) y validación UTF-8 automatizada (`ResourceEncodingValidationTest`).
  - *Nota técnica documentada (no bloqueante):* El jitter `+10%` en el escalón de `30 s` puede producir hasta `33 s` en el peor caso; se ajustará el tope estricto a `30,000 ms` en la próxima compilación de mantenimiento.

## Hoja de Ruta Futura (Documentada — NO Implementada)
- **Fase D.3 — Control Elevado Automático:** Sin temporizadores, sin cuentas regresivas, sin expiración artificial, sin renovaciones periódicas ni activación/desactivación manual rutinaria; aprovisionamiento administrativo inicial explícito, política persistente protegida por administrador en `%ProgramData%\AndroidRemote\elevated-policy.json`, instalación protegida en `C:\Program Files\AndroidRemote\`, gestión automática de entrada elevada, broker acotado separado del receptor de red (Medium IL), autenticación mutua IPC, revocación y desactivación de emergencia. Fuera de alcance: UAC Secure Desktop, pantalla de bloqueo y pantalla de inicio de sesión.
- **Fase E — Instalador oficial de Windows** y **Teclado Inteligente Adaptativo** (investigación previa de HeliBoard / AOSP LatinIME / FlorisBoard, sin depender de APIs propietarias de Gboard).
