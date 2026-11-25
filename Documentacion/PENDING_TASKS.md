# Tareas Pendientes — AndroidRemote

*Actualizado en Fase D.2.5.2 — Etiqueta `stable-d2.5.1` (2026-11-25)*

## 1. Pendiente de autorización explícita del usuario (Limpieza histórica)
Ningún archivo histórico ha sido eliminado. Queda a la espera de autorización explícita:
- `D:\Downloads\AndroidRemote\staging\` (10 carpetas, `93.85 MiB`) — artefactos antiguos de compilación.
- `D:\Downloads\AndroidRemote\windows-receiver\iniciar-receptor.bat` (`271 B`) — lanzador Debug obsoleto (archivado).
- `D:\Downloads\AndroidRemote\backups\` (38 carpetas, `98.11 MiB`) — archivado y verificado `719/719` en `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip`.
- `D:\Downloads\AndroidRemote\diag-c5-2-c8\` (9 archivos, `0.81 MiB`) — archivado y verificado `9/9` en `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip`.

## 2. Validación física de seguridad pendiente (Obligatoria antes de activar Fase D.3 en producción)
- Prueba física real con un **segundo dispositivo Android** (Prueba 15 — no disponible en D.2.5.1): exclusividad `SERVER_BUSY`, rechazo de dispositivo no autorizado y revocación en vivo.
- Revisión formal de seguridad del broker elevado antes de cualquier activación en producción.
- Ajuste menor de mantenimiento para futura compilación Android: acotar estrictamente el techo máximo de `nextDelayMs` a `30,000 ms` tras aplicar jitter (`+10%` actualmente permite hasta `33,000 ms`).

## 3. Próxima fase de desarrollo — Fase D.3: Control Elevado Automático (NO implementada)
- **Eliminado definitivamente:** temporizadores de autorización, cuentas regresivas, expiración artificial, renovaciones periódicas y activación/desactivación manual rutinaria.
- **Requisitos obligatorios:** aprovisionamiento administrativo inicial explícito, instalación protegida (`C:\Program Files\AndroidRemote\`), política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), persistencia tras reinicios del receptor y de Windows, gestión automática de entrada elevada, arranque y recuperación segura del broker, autenticación mutua IPC, autorización independiente por dispositivo, revocación, desactivación administrativa de emergencia y comportamiento *fail-closed*.
- **Límites inalterables:** receptor de red en Medium IL, broker estrictamente acotado a entrada autorizada (sin servicios de red, sin ejecución arbitraria de comandos ni acceso irrestricto a archivos), sin debilitar UAC ni controlar UAC Secure Desktop, pantalla de bloqueo o pantalla de inicio de sesión.

## 4. Hoja de ruta futura adicional (NO implementada)
- **Fase E — Instalador oficial de Windows:** Despliegue autocontenido `.NET 10`, inicio opcional con Windows, acceso directo opcional en escritorio, operación en bandeja, preservación de dispositivos autorizados/ajustes y actualizaciones/desinstalación seguras.
- **Teclado Inteligente Adaptativo:** Investigación previa de **HeliBoard**, **AOSP LatinIME** y **FlorisBoard**; motor propio dentro de AndroidRemote (precisión táctil → toques entre teclas → objetivos adaptativos → aprendizaje → diccionarios ES/EN → predicción → autocorrección → contexto → dictado por voz → gestos), sin depender de APIs propietarias de Gboard.
