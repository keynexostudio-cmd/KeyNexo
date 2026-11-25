# Estado del Proyecto — AndroidRemote

*Consolidado: Fase D.2.8.2 — Versión Estable `stable-d2.8.1` (2026-11-25)*

## Versión estable actual (`Actual\` — Aprobada y Consolidada)
- **Android (Estable, Fase D.2.8.1 / `stable-d2.8.1`):** `D:\Downloads\AndroidRemote\Actual\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes | Paquete: `com.androidremote` | `versionCode = 1` | `versionName = 0.1.0`
  - SHA-256: `B79701CB96454BC7737497526E79217C0298234F517962EDDAE83C4D92FB099A`
  - Certificado APK Signature Scheme v2: `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D`
- **Windows (Estable, Fase D.2.5.1 — Sin cambios, soporte nativo completo F1–F12):** `D:\Downloads\AndroidRemote\Actual\Windows\AndroidRemote.Receiver.exe` (9/9 archivos)
  - `AndroidRemote.Receiver.exe`: `86C597188AD7EEB5D4E6B3DCDE50307CB3D5E2A8F3DA3CC8BAA650F79108D45C`
  - `AndroidRemote.Receiver.dll`: `155FDAF07F9CC9185865DDD83B34810DA410A6E431EA5254A891747BA54A1A8F`
  - `AndroidRemote.InputCore.dll`: `D8CA19796149C77DA8E9612DF88A3788DCEF5E3137723DCF76F76D47B410DFC4`
  - Lanzador permanente: `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`

## Resultados de validación oficial (Fase D.2.8 + D.2.8.1)
- **Validación física confirmada por el usuario (dispositivo y escenarios probados):** **17/17 Aprobadas**, **0 Fallidas**, **0 No disponibles**, **0 No probadas**, sin defectos ni observaciones adicionales.
  - *Nota de alcance:* La aprobación física corresponde al dispositivo y escenarios validados por el usuario; no implica que se haya probado cada posible modelo o pantalla Android del mercado.
- **Validación automatizada Android (JVM JUnit sobre el binario exacto aprobado):** **45/45 Aprobadas** (`0` fallos, `0` errores, `0` omitidas; pruebas JVM, no instrumentadas de Compose).
- **Validación automatizada Windows (entorno sin cambios):** **109/109 Aprobadas**.

## Control de versiones local (Git) y Respaldos
- **Rama principal (`main`):** consolidada por fast-forward, etiqueta estable **`stable-d2.8.1`** (cero remotos).
- **Etiquetas y puntos de control preservados:** `stable-d2.5.1` (`7484702`), `stable-d2.7` (`b70961f`), rama `feature/d2.8-function-keys` (`d4556d2`, `efd1f11`).
- **Respaldo estable anterior verificado:** `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.8.1\` (19 archivos verificados por SHA-256: Android D.2.5.1 + Windows D.2.5.1 + lanzador + documentación + referencia Git).
- **Respaldo de candidata D.2.8 preservado:** `D:\Downloads\AndroidRemote\Respaldo\Candidates\D.2.8\AndroidRemote.apk` (`118AF739...`).
- **Limpieza histórica:** Pendiente de autorización explícita (cero archivos eliminados).

## Requisitos previos pendientes antes de activar Fase D.3
- Pruebas físicas de seguridad con un **segundo dispositivo Android** (exclusividad `SERVER_BUSY`, rechazo de acceso no autorizado y revocación en vivo) y revisión formal del broker elevado. **Fase D.3 aún no implementada.**
