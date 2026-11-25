# Instrucciones de Compilación — AndroidRemote

*Autorizado en Fase D.2.7 — No reconstruir artefactos aprobados solo para consolidarlos.*

## 1. Aplicación Android (`app/`)
### Requisitos
- JDK compatible con Gradle 8.9 (instalado en el sistema).
- Android SDK configurado en `D:\Downloads\AndroidRemote\local.properties`.
- Almacén de firma debug preservado en su ubicación original protegida (`%USERPROFILE%\.android\debug.keystore` — nunca copiar en respaldos ordinarios).

### Comandos de prueba y compilación
Desde `D:\Downloads\AndroidRemote\`:
```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```
- **Pruebas unitarias:** Ejecuta la suite determinística (incluyendo `TrackpadTapGestureControllerTest`, 7/7 pruebas).
- **Salida generada:** `D:\Downloads\AndroidRemote\app\build\outputs\apk\debug\app-debug.apk`.
- **Flujo de publicación:** Copiar la candidata compilada a `Pruebas\Android\AndroidRemote.apk`, verificar su SHA-256 y certificado de firma, completar validación física y solo tras aprobación explícita promover a `Actual\Android\AndroidRemote.apk`.

## 2. Receptor Windows (`windows-receiver/`)
### Requisitos
- SDK `.NET 10` portátil ubicado en `D:\Downloads\AndroidRemote\.dotnet\`.

### Comandos de compilación y pruebas
Desde `D:\Downloads\AndroidRemote\windows-receiver\`:
```powershell
$env:DOTNET_ROOT = "D:\Downloads\AndroidRemote\.dotnet"
$env:DOTNET_MULTILEVEL_LOOKUP = "0"
..\.dotnet\dotnet.exe build AndroidRemote.Receiver.sln -c Release
```
Para ejecutar las suites de pruebas automatizadas:
```powershell
..\.dotnet\dotnet.exe run --project AndroidRemote.Receiver.Tests -c Release
..\.dotnet\dotnet.exe run --project AndroidRemote.InputBroker.Tests -c Release
..\.dotnet\dotnet.exe run --project AndroidRemote.PhaseD23.Tests -c Release
..\.dotnet\dotnet.exe run --project AndroidRemote.UiTests -c Release
```
- **Salida generada:** `windows-receiver\AndroidRemote.Receiver\bin\Release\net10.0-windows\`.
- **Flujo de publicación:** Copiar el entorno completo (`.exe`, `.dll`, `.pdb`, `.deps.json`, `.runtimeconfig.json` y `BouncyCastle.Cryptography.dll`) a `Pruebas\Windows\`, verificar hashes SHA-256 y validación física, y solo tras aprobación explícita promover a `Actual\Windows\`.
- **Política de directorios:** No crear carpetas permanentes nuevas dentro de `staging\` para futuras compilaciones; utilizar siempre `Pruebas\` para candidatas y `Actual\` para la versión estable.
