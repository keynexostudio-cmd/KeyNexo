# Registro de Cambios — AndroidRemote

## Fase D.2.5 (Candidata Android en Pruebas — Rama `feature/d2.5-auto-reconnect` — 2026-11-25)
- **Archivo histórico verificado y Git local:**
  - Creados y verificados mediante extracción temporal `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719 archivos, 0 discrepancias) y `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip` (9/9 archivos, 0 discrepancias). Ningún archivo histórico original fue eliminado.
  - Inicializado repositorio Git estrictamente local con `.gitignore`, commit base `b70961f` etiquetado `stable-d2.7` en `main` y rama de desarrollo `feature/d2.5-auto-reconnect`.
- **Corrección de reconexión automática segura (exclusivamente Android; Windows sin cambios):**
  - `RemoteTransport.kt` / `WifiTcpTransport.kt` / `RemoteConnectionService.kt`: Separado `disconnect(isUserInitiated: Boolean)`; `onDestroy()` del servicio ya no marca desconexión manual del usuario. El cierre ordenado (`BYE` / EOF) del receptor Windows se clasifica como fallo transitorio reintentable.
  - `AutoReconnectPolicy.kt` *(nuevo)*: Política determinística de backoff exponencial acotado (`2s → 4s → 8s → 15s → 30s` con jitter `±10%`, sin límite de agotamiento ante indisponibilidad prolongada), clasificación estricta de fallos (transitorios vs. `SERVER_BUSY` acotado a 3 reintentos lentos sin desplazar al cliente activo vs. fallos de seguridad *fail-closed* inmediatos), validación de redescubrimiento UDP no confiable y directiva de limpieza de sesión sin replay de entrada ni botones atascados.
  - `ConnectionViewModel.kt`: Supervisor único de reconexión protegido por generación, `ConnectivityManager.NetworkCallback` para suspender intentos sin Wi-Fi y reanudar al volver la red, y redescubrimiento UDP por `receiverId` actualizando la IP únicamente tras autenticación TLS SPKI + ECDSA completa.
  - `MainActivity.kt` y `strings.xml` (ES/EN): Estados claros y no intrusivos (`Reconectando…`, `Esperando al computador…`, `Esperando conexión Wi-Fi…`, `Desconectado manualmente`).
  - Pruebas unitarias JVM: **26/26 aprobadas** (`AutoReconnectPolicyTest` 19/19 + `TrackpadTapGestureControllerTest` 7/7).

## Fase D.2.7 (Consolidación Estable — Etiqueta `stable-d2.7`)
- Promoción verificada de Android D.2.6.4 y Windows D.2.6.2 a `Actual\`, verificación criptográfica de firma APK v2, verificación de `Respaldo\`, actualización de `Iniciar-AndroidRemote.bat` con detección de `.dotnet` local y auditoría histórica completa sin borrados.

## Fase D.2.6.4 (Estable en `Actual\Android\` — 20/20 físicas, 7/7 unitarias)
- Modos duales de activación de arrastre persistente (*Doble toque sostenido* y *Toque sostenido* con `0 ms` de espera tras `ACTION_UP`), migración retrocompatible y protecciones de precisión/ciclo de vida.

## Fase D.2.6.2 (Estable en `Actual\Windows\` — 6/6 físicas, 103/103 automatizadas)
- Renderizado WinForms aislado en `Bitmap` privado (sin `OptimizedDoubleBuffer`), identidad de compilación en Diagnóstico y consolidación permanente.
