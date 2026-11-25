# Arquitectura — AndroidRemote

*Actualizado en Fase D.2.8.1 (candidata combinada en `feature/d2.8-function-keys`)*

## Columna de Scroll y Posición Configurable de Atrás/Adelante (Fase D.2.8.1 — Solo Android)
- **Enum y persistencia (`RemoteConfig.kt` + `ConnectionViewModel.kt`):**
  - `NavigationButtonsPosition { TOP, BOTTOM }` almacenado en `pointer_navigation_buttons_position` (predeterminado `TOP`, fallback seguro a `TOP` si falta o es inválido).
- **Disposición sin cambios geométricos (`TrackpadSurface.kt`):**
  - Columna de `42 dp` de ancho con `Arrangement.spacedBy(5.dp)`:
    - `TOP`: `Atrás (38 dp)` → `Adelante (38 dp)` → `Subir (34 dp)` → `Franja scroll (weight 1f)` → `Bajar (34 dp)`.
    - `BOTTOM`: `Subir (34 dp)` → `Franja scroll (weight 1f)` → `Bajar (34 dp)` → `Atrás (38 dp)` → `Adelante (38 dp)`.
  - Presupuesto fijo idéntico en ambos modos (`38 + 38 + 34 + 34 + 4×5 = 164 dp`), preservando sin variación el ancho del trackpad, el alto de la franja de scroll y todas las demás áreas.
- **Cancelación segura de gestos:** `effectiveScrollCancelKey = Pair(scrollArrowCancelKey, navigationButtonsPosition)` invalida gestos activos de scroll, repeticiones de flechas y toques en botones de navegación al cambiar la posición, sin soltar botones de ratón persistentes ni desconectar la sesión. Comandos preservados: `Atrás = ALT+LEFT`, `Adelante = ALT+RIGHT`.

## Capa F1–F12 (Fase D.2.8) y Reconexión (Fase D.2.5.1)
- Toda la arquitectura de `FunctionKeysController` (fila dinámica 10→12, `OFF/ONE_SHOT/LOCKED`, toque sostenido `1–0 → F1–F10`) y `AutoReconnectPolicy` (tope estricto `<= 30,000 ms` tras jitter, timeout Windows `18 s`, latido Android `8 s`) permanece intacta.
