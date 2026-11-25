# Instrucciones de Compilación — AndroidRemote

*Actualizado en Fase D.2.8.2 (`stable-d2.8.1`) — No reconstruir artefactos aprobados solo para consolidarlos.*

## 1. Aplicación Android (`app/`)
- **Requisitos:** JDK compatible con Gradle 8.9, Android SDK en `D:\Downloads\AndroidRemote\local.properties` y keystore debug en su ubicación protegida original (`%USERPROFILE%\.android\debug.keystore`).
- **Comando de pruebas y compilación:**

    .\gradlew.bat testDebugUnitTest assembleDebug

- **Pruebas unitarias JVM incluidas (45/45 en `stable-d2.8.1`):** `AutoReconnectPolicyTest` (20), `FunctionKeysControllerTest` (10), `TrackpadTapGestureControllerTest` (7), `NavigationButtonsPositionTest` (6) y `ResourceEncodingValidationTest` (2).
- **Salida generada:** `app\build\outputs\apk\debug\app-debug.apk`.
- **Flujo de publicación:** Copiar a `Pruebas\Android\AndroidRemote.apk`, verificar SHA-256 y certificado APK v2, validar físicamente y solo tras aprobación explícita promover a `Actual\Android\AndroidRemote.apk` sin recompilar.

## 2. Receptor Windows (`windows-receiver/`)
- **Requisitos:** SDK `.NET 10` local en `D:\Downloads\AndroidRemote\.dotnet\`.
- **Compilación Release y pruebas (109/109 en `stable-d2.5.1` / `stable-d2.8.1`):**

    $env:DOTNET_ROOT = "D:\Downloads\AndroidRemote\.dotnet"
    $env:DOTNET_MULTILEVEL_LOOKUP = "0"
    ..\.dotnet\dotnet.exe build AndroidRemote.Receiver.sln -c Release
    ..\.dotnet\dotnet.exe run --project AndroidRemote.Receiver.Tests -c Release
    ..\.dotnet\dotnet.exe run --project AndroidRemote.InputBroker.Tests -c Release
    ..\.dotnet\dotnet.exe run --project AndroidRemote.PhaseD23.Tests -c Release
    ..\.dotnet\dotnet.exe run --project AndroidRemote.UiTests -c Release

- **Flujo de publicación:** Copiar los 9 archivos completos del entorno hacia `Pruebas\Windows\`, validar físicamente y solo tras aprobación explícita promover a `Actual\Windows\`. No crear nuevas subcarpetas permanentes en `staging\`.
