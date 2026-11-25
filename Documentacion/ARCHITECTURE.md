# Arquitectura — AndroidRemote

*Consolidado en Fase D.2.8.2 — Versión Estable `stable-d2.8.1`*

## Componentes Estables (`Actual\`)
1. **Android (`Actual\Android\AndroidRemote.apk` — `stable-d2.8.1`):**
   - **Teclas de función (`FunctionKeysController.kt` + `RemoteKeyboardPanel.kt`):**
     - Fila dinámica 10→12 (`1..0` ↔ `F1..F12` en una sola fila horizontal, misma altura `36/41/44 dp`, regiones táctiles estrictamente no superpuestas).
     - Estados locales `FN`: `OFF`, `ONE_SHOT` (toque corto) y `LOCKED` (toque sostenido `450 ms`, opcional mediante `allowFnLock`), cancelados en desconexión, reemplazo de sesión, pausa/detención, desmontaje y cambio de modo.
     - Acceso directo por toque sostenido `1–0 → F1–F10` (`500–2500 ms`, paso `50 ms`, defecto `1000 ms`), etiquetas secundarias opcionales, compatibilidad total con `CTRL/ALT/SHIFT/WIN` sin consumir `ONE_SHOT` prematuramente.
   - **Botones de navegación en columna de scroll (`TrackpadSurface.kt` + `RemoteConfig.kt`):**
     - `NavigationButtonsPosition { TOP, BOTTOM }` (`pointer_navigation_buttons_position`, defecto `TOP`), geometría idéntica (`42 dp` ancho, `164 dp` altura fija + `weight(1f)` franja de scroll), comandos `ALT+LEFT` / `ALT+RIGHT` preservados y cancelación limpia de gestos/repeticiones de scroll mediante `effectiveScrollCancelKey` sin soltar botones bloqueados.
   - **Reconexión segura (`AutoReconnectPolicy.kt` + `ConnectionViewModel.kt`):**
     - Backoff acotado con tope estricto `<= 30,000 ms` tras jitter (`±10%`) para fallos transitorios y `SERVER_BUSY` temporal, `NetworkCallback` Wi-Fi, redescubrimiento UDP no confiable y separación `disconnect(isUserInitiated)`.
2. **Windows (`Actual\Windows\AndroidRemote.Receiver.exe` — `stable-d2.5.1`, sin cambios):**
   - TLS 1.2/1.3, J-PAKE 3 dígitos, ECDSA P-256, SPKI pinning, exclusividad de cliente, reemplazo atómico de sesión obsoleta solo para el mismo dispositivo autenticado, timeout de inactividad `18 s`, `InputRecoveryCoordinator`, soporte nativo `VK_F1` (`0x70`)–`VK_F12` (`0x7B`) y renderizado WinForms en `Bitmap` privado.

## Arquitectura Futura Aprobada (Documentada — NO Implementada)
- **Fase D.3 — Control Elevado Automático:** Sin temporizadores artificiales, sin cuentas regresivas, sin renovaciones periódicas ni activación/desactivación manual rutinaria; autorización administrativa inicial explícita en Windows cuando sea necesaria, persistencia segura tras reinicios del receptor y de Windows, experiencia equivalente a teclado/ratón físico, autenticación y revocación de dispositivos, desactivación administrativa de emergencia, `InputBroker` acotado con instalación y política protegidas, IPC seguro con autenticación mutua y comportamiento *fail-closed*, sin debilitar UAC ni cubrir UAC Secure Desktop, pantalla de bloqueo o inicio de sesión.
- **Hoja de ruta adicional:** Teclado inteligente adaptativo (aprendizaje individual de desviaciones, objetivos táctiles adaptativos, diccionarios ES/EN, predicción, autocorrección configurable, dictado por voz; investigación previa HeliBoard/AOSP LatinIME/FlorisBoard), conectividad USB y Bluetooth, instalador oficial de Windows con inicio automático opcional y distribución gratuita futura de la app Android.
