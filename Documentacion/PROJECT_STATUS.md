# Estado del Proyecto — AndroidRemote

*Actualizado: Fase D.2.8.1 candidata combinada Android en pruebas (`feature/d2.8-function-keys`) (2026-11-25)*

## Versión estable aprobada (`Actual\` — Intacta, etiqueta `stable-d2.5.1`)
- **Android (Estable, Fase D.2.5.1):** `D:\Downloads\AndroidRemote\Actual\Android\AndroidRemote.apk`
  - SHA-256: `D915EE155893EEEAE1CB407393E79A09062240D635A1715A7D36A0C7436924BA`
- **Windows (Estable, Fase D.2.5.1):** `D:\Downloads\AndroidRemote\Actual\Windows\AndroidRemote.Receiver.exe` (9/9 archivos)
  - `AndroidRemote.Receiver.dll` SHA-256: `155FDAF07F9CC9185865DDD83B34810DA410A6E431EA5254A891747BA54A1A8F`

## Candidata combinada actual en pruebas (`Pruebas\` — Fase D.2.8 + D.2.8.1, Pendiente de Validación Física)
- **Android (Fase D.2.8.1):** `D:\Downloads\AndroidRemote\Pruebas\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes
  - SHA-256: `B79701CB96454BC7737497526E79217C0298234F517962EDDAE83C4D92FB099A`
  - Certificado APK Signature Scheme v2: `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D`
  - Pruebas unitarias JVM determinísticas: **45/45 aprobadas** (`AutoReconnectPolicyTest` 20/20 + `FunctionKeysControllerTest` 10/10 + `TrackpadTapGestureControllerTest` 7/7 + `NavigationButtonsPositionTest` 6/6 + `ResourceEncodingValidationTest` 2/2).
- **Respaldo de candidata D.2.8 (no validada físicamente):** `D:\Downloads\AndroidRemote\Respaldo\Candidates\D.2.8\AndroidRemote.apk` (`118AF7397306F33D3180BDD3F6A5EA33310D92D66F3AE9F8653FEE406BFE7510`, commit `d4556d2`).
- **Windows:** Sin modificaciones ni recompilación.

## Control de versiones local (Git)
- **Rama estable (`main`):** commit `7484702`, etiqueta `stable-d2.5.1` (preservando `stable-d2.7` en `b70961f`, cero remotos).
- **Rama de desarrollo activa:** `feature/d2.8-function-keys` (commit `d4556d2` preservado + nuevo commit D.2.8.1, sin fusionar).
