# Estado del Proyecto — AndroidRemote

*Actualizado: Fase D.2.5.1 (candidatas Android + Windows en pruebas) (2026-11-25)*

## Versiones estables actuales (`Actual\` — Intactas)
- **Android (Estable, validada físicamente 20/20):** Fase D.2.6.4 — `Actual\Android\AndroidRemote.apk`
  - SHA-256: `4EC4FEA4883C42B1197972F740A579C5CFE2874D1FE97B1145333B01978401D3`
- **Windows (Estable, validada físicamente 6/6):** Fase D.2.6.2 (`v1.2.6.2`) — `Actual\Windows\AndroidRemote.Receiver.exe`
  - `AndroidRemote.Receiver.dll` SHA-256: `3A27B1F7DF484E0D3BF6DEF6A23121C119129211A76042AE20F23266CE723DC6`
  - Lanzador permanente: `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`

## Candidatas actuales en pruebas (`Pruebas\` — Fase D.2.5.1, Pendientes de Validación Física)
- **Android (Fase D.2.5.1):** `Pruebas\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes
  - SHA-256: `D915EE155893EEEAE1CB407393E79A09062240D635A1715A7D36A0C7436924BA`
  - Pruebas unitarias JVM determinísticas: **29/29 aprobadas** (`AutoReconnectPolicyTest` 20/20 + `TrackpadTapGestureControllerTest` 7/7 + `ResourceEncodingValidationTest` 2/2).
- **Windows (Fase D.2.5.1):** `Pruebas\Windows\AndroidRemote.Receiver.exe` (entorno completo 9/9 archivos)
  - `AndroidRemote.Receiver.dll` SHA-256: `155FDAF07F9CC9185865DDD83B34810DA410A6E431EA5254A891747BA54A1A8F`
  - `AndroidRemote.Receiver.exe` SHA-256: `86C597188AD7EEB5D4E6B3DCDE50307CB3D5E2A8F3DA3CC8BAA650F79108D45C`
  - Pruebas automatizadas Windows: **109/109 aprobadas** (`Receiver.Tests` 35/35 + `InputBroker.Tests` 44/44 + `PhaseD23.Tests` 10/10 + `UiTests` 20/20).

## Control de versiones local (Git) y Archivo Histórico
- **Línea base estable:** commit `b70961f`, etiqueta `stable-d2.7` en rama `main` (sin remotos).
- **Rama de desarrollo activa:** `feature/d2.5-auto-reconnect`.
- **Archivo histórico verificado (sin borrar originales):** `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719) y `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip` (9/9).
