# Arquitectura — AndroidRemote

*Actualizado en Fase D.2.8 (candidata en `feature/d2.8-function-keys`)*

## Capa de Teclas de Función F1–F12 y Doble Activación (Fase D.2.8 — Solo Android)
- **Controlador determinístico (`FunctionKeysController.kt`):**
  - Estados locales `FnLayerState`: `OFF`, `ONE_SHOT`, `LOCKED` (nunca transmitido como modificador Windows; limpiado en desconexión, reemplazo de sesión, pausa/detención, desmontaje y cambio de modo).
  - Transformación in-situ de la fila 1 alfanumérica: `1..0` (10 teclas, `spacing = 3 dp`) ↔ `F1..F12` (12 teclas secuenciales, `spacing = 2 dp`) en exactamente la misma altura (`36 / 41 / 44 dp` según `KeyboardSize`).
  - Acceso directo por toque sostenido (`1–0 → F1–F10`, `500–2500 ms`, paso `50 ms`, predeterminado `1000 ms`) independiente del umbral de bloqueo de `FN` (`450 ms`) y de las preferencias de trackpad/mouse/acentos/repetición.
  - Precisión táctil: `FnLayerKeyButton`, `DirectFunctionKeyButton` y `NumberWithFunctionLongPressKeyButton` utilizan `pointerInput { awaitEachGesture { ... } }` con verificación estricta de límites (`0..width`, `0..height`), cancelación multitáctil e invalidación generacional (`fnGeneration`), evitando la expansión superpuesta de `48 dp` de Material3.
  - *Limitación de accesibilidad documentada:* En pantallas de `360–430 dp`, 12 teclas simultáneas miden aproximadamente `25.8–31.7 dp` de ancho (por debajo de la recomendación general de `48 dp`), compensado mediante regiones táctiles no superpuestas, altura completa de fila y acceso alternativo por toque sostenido en la fila de 10 números (`30.5–37.5 dp`) para `F1–F10`.
  - Independencia respecto al futuro motor de teclado inteligente: las teclas de función se despachan exclusivamente por `KEY|F1..F12|<modifierMask>` y nunca entran al flujo de texto ni al futuro búfer de predicción.
- **Compatibilidad Windows verificada (sin cambios necesarios):** `WindowsKeyboardInjector.TryResolveVirtualKey` y `BrokerIpcProtocol.TryParseCommand` ya soportan `F1` (`0x70`) hasta `F12` (`0x7B`) y todas las combinaciones con `CTRL`, `ALT`, `SHIFT` y `WIN`.
- **Reconexión (`AutoReconnectPolicy.kt`):** Tope estricto `<= 30,000 ms` tras jitter (`±10%`) para fallos transitorios y `SERVER_BUSY` temporal; timeout Windows `18 s` y latido Android `8 s` sin cambios.
