# AndroidRemote — Auditoría de Estructura, Limpieza Segura y Resumen de Arquitectura (Fase D.4.6.2)

## 1. Arquitectura Actual (Rama Experimental `feature/d3.4-bluetooth-hid`)

    [Android App (Kotlin + Jetpack Compose)]
       ├── UI: MainActivity, WorkspaceToolbar, TrackpadSurface, RemoteKeyboardPanel
       │       ├── Franja superior fija: [Sugerencia 1] [Sugerencia 2] [Sugerencia 3] [Micrófono]
       │       ├── Barra espaciadora con navegación horizontal de cursor (D.4.6.2)
       │       └── PointerSettingsScreen (Conexión, Mouse, Teclado, Apariencia)
       ├── Dominio Teclado:
       │       ├── KeyboardPredictionCoordinator + RemoteTypingContextTracker
       │       ├── OfflineBilingualPredictionEngine (48k palabras + bigramas ES/EN)
       │       ├── TouchProximityScorer + AdaptiveTouchOffsetModel (D.4.5)
       │       ├── LocalPersonalDictionary + HybridVocabularyLearner + EducationalDictionaryRepository
       │       └── SpacebarCaretGestureController (D.4.6.2)
       ├── Dominio Voz (D.4.6 / D.4.6.1 / D.4.6.2):
       │       ├── AndroidSpeechRecognizerController (API 33+ checkRecognitionSupport + segmented session)
       │       ├── VoiceDictationStateMachine + VoicePunctuationNormalizer
       │       ├── VoiceSegmentCommitCoordinator + VoiceDictationInserter + VoiceDictationDiagnostics
       └── Transportes:
               ├── WifiTcpTransport (TLS 1.2/1.3 + SPKI + ECDSA P-256 -> TEXT_B64 / KEY / MOVE / BTN)
               └── BluetoothHidTransport (HID_DEVICE nativo sin app Windows -> HidKeyboardLayoutMapper + HidInputStateManager)

    [Windows Receiver Estable (Actual\Windows\AndroidRemote.Receiver.exe)]
       ├── TcpRemoteServer (autenticación TLS + TEXT_B64 UTF-8 + KEY virtuales + ratón/scroll)
       └── AndroidRemote.InputCore / InputBroker (SendInput Win32)

## 2. Separación Producción vs. Experimental

- **Producción estable (INTACTA)**: `main` / `stable-d2.8.1 @ 9e57cc7`, `Actual\Android\AndroidRemote.apk`, `Actual\Windows\AndroidRemote.Receiver.exe`, `Iniciar-AndroidRemote.bat`.
- **Desarrollo experimental**: rama `feature/d3.4-bluetooth-hid`, APKs versionados en `Pruebas\Android\`, etiquetas de rollback `exp-*`.

## 3. Manifiesto de Limpieza Segura (Checkpoint A)

Eliminados únicamente directorios intermedios generados por compilación C# (`obj/` y `bin/` de pruebas unitarias), 100% regenerables mediante `dotnet build`, sin código fuente, sin ejecutables de producción/experimentales y sin datos del usuario:

| Directorio eliminado | Archivos | Tamaño | Justificación |
| --- | --- | --- | --- |
| `windows-receiver\AndroidRemote.Receiver\obj` | 35 | 0.94 MB | Intermedios MSBuild regenerables |
| `windows-receiver\AndroidRemote.InputCore\obj` | 29 | 0.36 MB | Intermedios MSBuild regenerables |
| `windows-receiver\AndroidRemote.InputBroker\obj` | 21 | 0.30 MB | Intermedios MSBuild regenerables |
| `Pruebas\Windows\HidMotionDiagnostics-D3.4.6\AndroidRemote.HidMotionDiagnostics\obj` | 19 | 0.38 MB | Intermedios MSBuild regenerables |
| `Pruebas\Windows\HidMotionDiagnostics-D3.4.6\AndroidRemote.HidMotionDiagnostics.Tests\obj` | 21 | 0.29 MB | Intermedios de pruebas regenerables |
| `Pruebas\Windows\HidMotionDiagnostics-D3.4.6\AndroidRemote.HidMotionDiagnostics.Tests\bin` | 10 | 0.48 MB | Binarios de pruebas unitarias regenerables |
| **Total limpiado** | **135** | **2.75 MB** | 100% regenerable, cero impacto en compilación ni ejecución |

## 4. Elementos Marcados `KEEP` / `REVIEW` (Preservados Intactos)

- `Actual\`, `Pruebas\Android\*.apk`, `Experimental\`, `Documentacion\`, `app\`, `windows-receiver\` (código fuente), `.git\`: **KEEP**.
- `AndroidRemote-RawInput-Diag-*.txt` (6 archivos): **REVIEW / KEEP** (logs diagnósticos del usuario).
- `backups\` (98.11 MB), `Respaldo\` (136.85 MB), `staging\` (93.85 MB), `diag-c5-2-c8\` (0.81 MB): **REVIEW / ARCHIVE** (requieren aprobación explícita del usuario antes de cualquier eliminación).
- `.dotnet\` (803.79 MB): **KEEP / REVIEW** (toolchain local .NET 10 para compilación offline del receptor Windows).
- `.gradle\` (14.97 MB) y `app\build\` (114.61 MB): **KEEP** (caché activa de compilación Gradle offline).
