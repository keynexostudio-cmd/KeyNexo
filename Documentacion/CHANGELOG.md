# Registro de Cambios — AndroidRemote

## Fase D.2.5.2 (Consolidación Estable `stable-d2.5.1` — 2026-11-25)
- **Revisión técnica final de seguridad completada** (sin defectos bloqueantes): verificado reemplazo atómico de sesión del mismo dispositivo autenticado por TLS + ECDSA + nonce fresco, fencing en `ProcessCommandAsync` e `InputRecoveryCoordinator`, aislamiento de limpieza diferida, timeout de inactividad de `18 s` vs. latido de `8 s` y codificación UTF-8 en español/inglés.
- **Respaldo estable anterior creado y verificado:** `Respaldo\Stable-pre-D.2.5.1\` (Android D.2.6.4 + Windows D.2.6.2 + lanzador + documentación, 19 archivos verificados por SHA-256, 0 secretos).
- **Promoción estable verificada a `Actual\`:** Android D.2.5.1 (`D915EE15...`) y entorno completo Windows D.2.5.1 (9/9 archivos, DLL `155FDAF0...`), sin interrumpir el receptor activo que corría desde `Pruebas\Windows\`.
- **Consolidación Git local:** Rama `feature/d2.5-auto-reconnect` integrada en `main` sin reescritura destructiva y etiquetada como `stable-d2.5.1` (preservando `stable-d2.7` en `b70961f`, cero remotos).
- **Validación física registrada:** 14/15 Correcto, 0 Fallido, 1 No disponible (segundo dispositivo Android). **138/138** pruebas automatizadas aprobadas.

## Fase D.2.5.1 (Validada físicamente 14/15, 0 fallos, 1 no disponible)
- Reparación selectiva de 127 líneas con mojibake UTF-8 en `values-es/strings.xml` + `ResourceEncodingValidationTest` (2/2).
- `TcpRemoteServer.cs`: `DefaultInactivityTimeout` reducido a `18 s` y reemplazo atómico de sesión semiabierta únicamente para el mismo `ClientDeviceId` recién autenticado por TLS + ECDSA P-256, manteniendo `SERVER_BUSY|ACTIVE_CLIENT` para otros dispositivos autorizados y `AUTH_FAIL|UNAUTHORIZED` para no autorizados (`R22`–`R27`, 35/35 en `Receiver.Tests`).
- `AutoReconnectPolicy.kt` y `ConnectionViewModel.kt`: `SERVER_BUSY` temporal nunca detiene permanentemente la reconexión automática (reintentos lentos acotados `5s–30s`).

## Fase D.2.5 (Reconexión automática segura)
- Separación `disconnect(isUserInitiated)`, supervisor único de reconexión con backoff exponencial acotado (`2s–30s`), `NetworkCallback` de Wi-Fi, redescubrimiento UDP autenticado, archivo histórico verificado (719/719 y 9/9) e inicialización de Git local (`stable-d2.7`).

## Fase D.2.7 / D.2.6.4 / D.2.6.2
- Modos duales de arrastre persistente en Android (D.2.6.4, 20/20 físicas) y modernización visual WinForms sin artefactos (D.2.6.2, 6/6 físicas).
