# Registro de Cambios — AndroidRemote

## Fase D.2.8.2 (Consolidación Estable `stable-d2.8.1` — 2026-11-25)
- **Validación física completada:** **17/17 pruebas físicas aprobadas** (0 fallidas, 0 no disponibles, 0 no probadas) + **45/45 pruebas unitarias JVM Android** sobre el candidato exacto (`B79701CB...`).
- **Respaldo estable anterior verificado:** `Respaldo\Stable-pre-D.2.8.1\` (19 archivos verificados: Android D.2.5.1 + Windows D.2.5.1 + lanzador + documentación). Preservada también `Respaldo\Candidates\D.2.8\AndroidRemote.apk` (`118AF739...`).
- **Promoción verificada a `Actual\Android\AndroidRemote.apk`:** Reemplazo escalonado y verificado bit a bit (`B79701CB...`, `15,566,075` B, mismo certificado APK v2 `A3:2C:38:7E:...`). `Actual\Windows\` sin cambios y receptor activo (`PID 18692`) sin interrupción.
- **Consolidación Git local:** `main` avanzada por fast-forward y etiquetada como **`stable-d2.8.1`**, preservando `stable-d2.5.1` (`7484702`), `stable-d2.7` (`b70961f`) y la rama `feature/d2.8-function-keys` (cero remotos).

## Fase D.2.8.1 (Integrada en `stable-d2.8.1` — Validada físicamente)
- Posición configurable de los botones **Atrás** y **Adelante** (`NavigationButtonsPosition { TOP, BOTTOM }`, clave `pointer_navigation_buttons_position`, predeterminado `TOP`) en Ajustes → Ratón → Scroll, con geometría idéntica (`164 dp` fijos) y cancelación de gestos/repeticiones de scroll al cambiar posición sin soltar botones bloqueados.

## Fase D.2.8 (Integrada en `stable-d2.8.1` — Validada físicamente)
- Fila dinámica de 10→12 teclas de función (`F1–F12`) en una sola fila sin alterar altura del teclado ni área del trackpad.
- Estados locales de `FN`: `OFF`, `ONE_SHOT` y `LOCKED` (umbral independiente `450 ms`), acceso directo por toque sostenido en `1–0 → F1–F10` (`500–2500 ms`, defecto `1000 ms`), etiquetas secundarias configurables, bloqueo `FN` opcional y compatibilidad completa con `CTRL/ALT/SHIFT/WIN`.
- Mantenimiento de reconexión: retardo máximo estrictamente acotado a `<= 30,000 ms` tras jitter (`±10%`).

## Fase D.2.5.2 / D.2.5.1 (`stable-d2.5.1`)
- Reconexión automática segura, reemplazo atómico de sesión obsoleta tras pérdida de Wi-Fi (`18 s` timeout Windows + ECDSA fresco) y corrección selectiva UTF-8 en español.
