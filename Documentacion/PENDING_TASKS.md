# Tareas Pendientes — AndroidRemote

*Actualizado: Fase D.2.5 candidata en pruebas (2026-11-25)*

## 1. Pendiente de validación física y aprobación explícita (inmediato)
- **Validación física de Fase D.2.5 (Reconexión automática segura):** Probar `Pruebas\Android\AndroidRemote.apk` (SHA-256 `928FE7F285F066DE1581F3DE098B6A992703B01989031DCBBE2F1FBA615D860A`), incluyendo dejar AndroidRemote abierto, cerrar completamente el receptor Windows, reabrirlo y confirmar reconexión automática sin tocar el teléfono.
- **Promoción y fusión Git (solo tras validación física aprobada):** Promover `Pruebas\Android\AndroidRemote.apk` a `Actual\Android\` y fusionar `feature/d2.5-auto-reconnect` en `main`.
- **Autorización explícita de limpieza histórica (cero archivos eliminados hasta confirmar):**
  - `D:\Downloads\AndroidRemote\staging\` (10 carpetas, `93.85 MiB`) — `SAFE TO REMOVE`.
  - `D:\Downloads\AndroidRemote\windows-receiver\iniciar-receptor.bat` (`271 B`) — `SAFE TO REMOVE` (ya archivado en `backups-completo-D.2.7.zip`).
  - `D:\Downloads\AndroidRemote\backups\` (38 carpetas, `98.11 MiB`) — `SAFE TO REMOVE` tras archivo verificado (`719/719` en `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip`).
  - `D:\Downloads\AndroidRemote\diag-c5-2-c8\` (9 archivos, `0.81 MiB`) — `SAFE TO REMOVE` tras archivo verificado (`9/9` en `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip`).

## 2. Validaciones de seguridad pendientes (previas a Fase D.3)
- Pruebas físicas reales de seguridad con un segundo dispositivo Android (exclusividad `SERVER_BUSY`, rechazo de no autorizados y revocación).
- Revisión formal de seguridad del broker elevado antes de cualquier activación en producción.

## 3. Futura Fase D.3 — Control elevado automático (NO implementada)
- Sin selectores de duración, sin cuentas regresivas, sin expiración artificial, sin renovaciones periódicas ni activación/desactivación manual rutinaria.
- Aprovisionamiento administrativo inicial explícito, instalación protegida (`C:\Program Files\AndroidRemote\`), política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), gestión automática de entrada elevada, arranque y recuperación segura del broker, autenticación mutua IPC, autorización independiente por dispositivo, revocación, desactivación administrativa de emergencia y comportamiento *fail-closed*.
- Límites preservados: receptor en Medium IL, broker acotado sin servicios de red ni ejecución arbitraria de comandos, sin debilitar UAC ni controlar UAC Secure Desktop, pantalla de bloqueo o inicio de sesión.

## 4. Futura Fase E — Instalador oficial de Windows (NO implementado)
- Despliegue autocontenido `.NET 10`, inicio opcional con Windows, acceso directo opcional en escritorio, operación en bandeja, preservación de dispositivos autorizados/ajustes y actualizaciones/desinstalación seguras.

## 5. Futuro Teclado Inteligente Adaptativo (NO implementado)
- Prioridad aprobada: (1) precisión táctil y detección de tecla prevista, (2) toques entre teclas adyacentes, (3) objetivos táctiles invisibles adaptativos, (4) aprendizaje individual de desviaciones, (5) diccionarios ES/EN, (6) predicción de palabras, (7) autocorrección configurable, (8) sugerencias contextuales, (9) dictado por voz, (10) escritura gestual.
- Investigación previa obligatoria: **HeliBoard**, **AOSP LatinIME** y **FlorisBoard**. Mantener el teclado personalizado de AndroidRemote sin depender de APIs propietarias de Gboard.
