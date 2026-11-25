# Registro de Cambios — AndroidRemote

## Fase D.2.5.1 (Candidatas Android + Windows en Pruebas — Rama `feature/d2.5-auto-reconnect` — 2026-11-25)
- **Corrección de codificación UTF-8 / mojibake en español (`values-es/strings.xml`):**
  - Reparadas selectivamente las **127 líneas** con doble codificación UTF-8 heredadas desde antes de `stable-d2.7` (`Conexión`, `aquí`, `automática`, `Último`, `está`, `•`, etc.) sin alterar las 223 líneas ya válidas en UTF-8.
  - Añadida validación automatizada `ResourceEncodingValidationTest` (2/2 aprobadas) para español e inglés.
- **Recuperación segura de sesión obsoleta (`SERVER_BUSY` tras recuperación de Wi-Fi):**
  - **Windows (`TcpRemoteServer.cs`):**
    - Reducido `DefaultInactivityTimeout` de `35 s` a **`18 s`** (>2× el latido de `8 s` de Android) para detectar y limpiar sockets semiabiertos más rápido tras cortes abruptos de Wi-Fi.
    - Reemplazo atómico de sesión obsoleta **exclusivamente para el mismo `ClientDeviceId` recién autenticado mediante TLS + firma ECDSA P-256 sobre nonce fresco de 32 bytes**, liberando botones/teclas retenidas (`EndSession`) y revocando broker elevado antes de iniciar la nueva sesión, con aislamiento estricto frente a limpiezas diferidas. Un dispositivo autorizado diferente sigue recibiendo `SERVER_BUSY|ACTIVE_CLIENT` y jamás desplaza al cliente activo; dispositivos no autorizados reciben `AUTH_FAIL|UNAUTHORIZED`.
    - Añadidas 6 pruebas reales sobre TLS+ECDSA (`R22`–`R27` en `AndroidRemote.Receiver.Tests`, **35/35 aprobadas**; **109/109 pruebas Windows aprobadas**).
  - **Android (`AutoReconnectPolicy.kt` y `ConnectionViewModel.kt`):**
    - `SERVER_BUSY` temporal nunca detiene permanentemente la reconexión automática: aplica reintentos lentos acotados (`5 s → 10 s → 20 s → 30 s` con jitter `±10%`, sin desplazar al cliente activo) y reactiva el supervisor si ocurre fuera del bucle.
    - **29/29 pruebas unitarias JVM de Android aprobadas**.

## Fase D.2.5 (Candidata inicial en `feature/d2.5-auto-reconnect`)
- Archivo histórico verificado (719/719 y 9/9), repositorio Git local (`stable-d2.7`), separación `disconnect(isUserInitiated)`, supervisor único de reconexión con backoff `2s–30s`, `NetworkCallback` de Wi-Fi y redescubrimiento UDP autenticado.

## Fase D.2.7 (Consolidación Estable — Etiqueta `stable-d2.7`)
- Promoción verificada de Android D.2.6.4 y Windows D.2.6.2 a `Actual\`, verificación criptográfica de firma APK v2 y auditoría histórica sin borrados.
