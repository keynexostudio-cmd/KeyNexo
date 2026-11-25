# Registro de Cambios — AndroidRemote

## Fase D.2.8 (Candidata Android en Pruebas — Rama `feature/d2.8-function-keys` — 2026-11-25)
- **Fila dinámica de 10→12 teclas de función (`F1–F12`) sin alterar altura del teclado ni área del trackpad:**
  - Eliminada la fila desplegable adicional (`AnimatedVisibility { FunctionKeysRow }`) que aumentaba la altura del teclado.
  - Al activar `FN`, la fila numérica (`1..0`) se transforma en sitio en las 12 teclas secuenciales `F1..F12` en la misma altura (`36 / 41 / 44 dp`) y ancho disponible (`spacing = 2 dp`), con regiones táctiles estrictamente acotadas (`pointerInput` sin expansión superpuesta de 48 dp) y etiquetas legibles para `F10`, `F11` y `F12`. `Q`, `W` y puntuación intactas.
- **Modelo de 3 estados locales de `FN` (`FunctionKeysController.kt`):** `OFF`, `ONE_SHOT` (toque corto; vuelve a `OFF` tras 1 tecla de función o letra no relacionada; compatible con `CTRL/ALT/SHIFT/WIN` sin consumo prematuro) y `LOCKED` (toque sostenido `450 ms`, indicador visual `FN•`, ejecuciones consecutivas hasta desbloqueo explícito o reinicio de ciclo de vida/sesión).
- **Acceso directo por toque sostenido en fila numérica (`1–0 → F1–F10`):** Toque corto emite el número al soltar (`0 ms` de retardo artificial); toque sostenido (`500–2500 ms`, paso `50 ms`, predeterminado `1.00 s`) emite `F1–F10` una sola vez suprimiendo el número original y cualquier duplicado al soltar (p. ej. `ALT + mantener 4` → solo `ALT+F4`).
- **Preferencias de teclado (`Teclas de función` / `Function keys`):** Activación por toque sostenido (predet. activada), Tiempo de activación (`0.50–2.50 s`, botón `Restaurar 1.00 s`), Mostrar funciones sobre los números (predet. activada) y Permitir bloqueo de FN (predet. activada), persistidas independientemente.
- **Mantenimiento menor de reconexión (`AutoReconnectPolicy.kt`):** Acotado estrictamente el retardo máximo tras aplicar jitter a `<= 30,000 ms` tanto en reconexión transitoria como en `SERVER_BUSY` temporal.
- **Pruebas automatizadas Android:** **39/39 aprobadas** (incluidas 10 nuevas en `FunctionKeysControllerTest` y límites min/neutro/máx de jitter en `AutoReconnectPolicyTest`). Cero cambios en Windows.

## Fase D.2.5.2 (Consolidación Estable `stable-d2.5.1` — 2026-11-25)
- Revisión técnica final de seguridad, respaldo `Respaldo\Stable-pre-D.2.5.1\`, promoción a `Actual\` y etiqueta Git `stable-d2.5.1` (14/15 físicas Correcto, 1 No disponible, 138/138 automatizadas).
