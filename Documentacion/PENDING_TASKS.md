# Tareas Pendientes — AndroidRemote

*Actualizado en Fase D.2.7 (2026-11-25)*

## 1. Pendiente de aprobación explícita del usuario (inmediato)
- **Limpieza de carpetas históricas y lanzador obsoleto** (auditado en Fase D.2.7; **cero archivos eliminados** hasta recibir aprobación):
  - `staging\` (10 carpetas, `93.85 MiB`) → `SAFE TO REMOVE` (solo artefactos de compilación reproducibles, 0 código fuente).
  - `windows-receiver\iniciar-receptor.bat` (`271` bytes) → `SAFE TO REMOVE` (lanzador obsoleto hacia `bin\Debug\`).
  - `backups\` (38 carpetas, `98.11 MiB`) → `ARCHIVE` (sin `.git`; contienen revisiones históricas únicas de código fuente que deben archivarse con manifiesto SHA-256 antes de eliminar la carpeta original).
  - `diag-c5-2-c8\` (9 archivos, `0.81 MiB`) → `ARCHIVE` (evidencia diagnóstica única de la etapa C5.2-C8).

## 2. Próxima fase de desarrollo — Fase D.2.5 (Reconexión automática en Android — NO implementada)
AndroidRemote debe reconectarse automáticamente al equipo previamente autorizado tras:
- Cierre y reapertura del receptor Windows.
- Reinicio de Windows.
- Interrupción temporal de Wi-Fi y recuperación de red.
- Reinicio de la aplicación Android.
- Cambios de dirección IP en la red local.

Requisitos obligatorios de Fase D.2.5:
- Preservar la identidad autenticada del receptor (`receiverId`) y el SPKI certificate pinning.
- Respetar la desconexión explícita iniciada por el usuario (`disconnect(isUserInitiated)`).
- Nunca reconectar a dispositivos revocados o no autorizados ni eludir la exclusividad de cliente.
- Utilizar intervalos de reintento acotados (backoff exponencial) y redescubrimiento autenticado del receptor.
- Evitar la repetición de comandos de entrada obsoletos o estados de botones retenidos tras reconectar.

## 3. Validaciones de seguridad pendientes (previas a Fase D.3)
- Pruebas físicas de seguridad con un segundo dispositivo Android (exclusividad de cliente, rechazo de dispositivo no autorizado y revocación).
- Revisión completa de seguridad de la arquitectura del broker elevado antes de cualquier activación en producción.

## 4. Futura Fase D.3 — Control elevado automático (NO implementada)
- Experiencia comparable a un teclado y ratón físicos, sin interrupciones artificiales.
- **Eliminado:** selectores de duración, cuentas regresivas, expiración artificial, renovaciones periódicas y activación/desactivación manual rutinaria.
- **Incluido:** aprovisionamiento administrativo inicial, instalación protegida (`C:\Program Files\AndroidRemote\`), política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), gestión automática de entrada elevada, arranque y recuperación segura del broker, autenticación mutua IPC, autorización independiente por dispositivo, aislamiento estricto de procesos/sesiones, revocación, desactivación administrativa de emergencia y comportamiento *fail-closed*.
- Respetar estrictamente los límites de UAC Secure Desktop, pantalla de bloqueo e inicio de sesión de Windows.

## 5. Hoja de ruta futura — Teclado inteligente adaptativo (NO implementado)
Integrar un motor de teclado inteligente independiente dentro de AndroidRemote sin reemplazar su interfaz personalizada ni depender de APIs propietarias inaccesibles de Gboard.

Orden de prioridad aprobado:
1. Precisión táctil y detección de la tecla prevista.
2. Reconocimiento de toques entre teclas adyacentes.
3. Objetivos táctiles invisibles adaptativos.
4. Aprendizaje individual de desviaciones táctiles.
5. Diccionarios en español e inglés.
6. Predicción de palabras.
7. Autocorrección configurable.
8. Sugerencias sensibles al contexto.
9. Dictado por voz.
10. Escritura gestual (*gesture typing*).

Investigación previa obligatoria: evaluar **HeliBoard**, **AOSP LatinIME** y **FlorisBoard** (licencias, compatibilidad Kotlin/Compose, dependencias, funcionamiento offline, privacidad y rendimiento).

## 6. Mejoras futuras adicionales
- Instalador oficial de Windows (Fase E): opciones *Iniciar con Windows* e *Iniciar minimizado en la bandeja*.
- Conectividad adicional: USB (receptor Windows / HID) y Bluetooth.
- Mejoras continuas de accesibilidad para movilidad manual reducida.
