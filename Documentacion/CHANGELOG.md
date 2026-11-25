# Registro de Cambios — AndroidRemote

## Fase D.2.8.1 (Candidata Combinada Android en Pruebas — Rama `feature/d2.8-function-keys` — 2026-11-25)
- **Posición configurable de los botones Atrás y Adelante (`NavigationButtonsPosition { TOP, BOTTOM }`):**
  - Añadida preferencia independiente `pointer_navigation_buttons_position` (predeterminado `TOP`, respaldo seguro a `TOP` ante valores faltantes o inválidos, integrada en restablecimiento de ajustes del puntero).
  - En Ajustes → Ratón → Scroll: selector localizado **«Posición de los botones Atrás y Adelante»** (*Superior (predeterminado)* / *Inferior*) y en inglés **«Back and Forward button position»** (*Top (default)* / *Bottom*) con aplicación inmediata sin reiniciar ni desconectar.
  - `TrackpadSurface.kt`: reutiliza exactamente los mismos componentes `TrackpadNavigationButton`, `ScrollArrowRepeatButton` y `VerticalScrollStrip` en orden `TOP` (`Atrás → Adelante → Subir → Franja scroll → Bajar`) o `BOTTOM` (`Subir → Franja scroll → Bajar → Atrás → Adelante`) conservando exactamente la misma altura fija (`164 dp`), ancho (`42 dp`) y altura de la franja de scroll (`weight(1f)`).
  - Seguridad de gestos: cambiar la posición cancela inmediatamente gestos activos de scroll, repetición de flechas y toques en botones de navegación mediante `effectiveScrollCancelKey`, sin liberar botones de ratón bloqueados ni interrumpir la sesión.
- **Preservación de candidata D.2.8:** Copia verificada en `Respaldo\Candidates\D.2.8\AndroidRemote.apk` (`118AF739...`).
- **Pruebas automatizadas Android:** **45/45 aprobadas** (incluidas 6 nuevas en `NavigationButtonsPositionTest`). Cero cambios en Windows.

## Fase D.2.8 (Preservada en `Respaldo\Candidates\D.2.8\` y commit `d4556d2`)
- Fila dinámica de 10→12 teclas de función (`F1–F12`), 3 estados locales de `FN` (`OFF / ONE_SHOT / LOCKED`), toque sostenido directo `1–0 → F1–F10`, sección de preferencias *Teclas de función* y acote estricto del retardo máximo de reconexión a `<= 30,000 ms` tras jitter.

## Fase D.2.5.2 (Consolidación Estable `stable-d2.5.1`)
- Revisión técnica final de seguridad, respaldo `Respaldo\Stable-pre-D.2.5.1\`, promoción a `Actual\` y etiqueta Git `stable-d2.5.1`.
