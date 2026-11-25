# Estado del Proyecto — AndroidRemote

*Actualizado: Fase D.2.5 (candidata en pruebas) + Organización Histórica y Git Local (2026-11-25)*

## Versiones estables actuales (`Actual\` — Intactas)
- **Android (Estable, validada físicamente 20/20):** Fase D.2.6.4 — `Actual\Android\AndroidRemote.apk`
  - SHA-256: `4EC4FEA4883C42B1197972F740A579C5CFE2874D1FE97B1145333B01978401D3`
- **Windows (Estable, validada físicamente 6/6):** Fase D.2.6.2 (`v1.2.6.2`) — `Actual\Windows\AndroidRemote.Receiver.exe`
  - `AndroidRemote.Receiver.dll` SHA-256: `3A27B1F7DF484E0D3BF6DEF6A23121C119129211A76042AE20F23266CE723DC6`
  - Lanzador permanente: `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`

## Candidata actual en pruebas (`Pruebas\` — Pendiente de validación física)
- **Android (Candidata Fase D.2.5 — Reconexión automática segura):** `Pruebas\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes
  - SHA-256: `928FE7F285F066DE1581F3DE098B6A992703B01989031DCBBE2F1FBA615D860A`
  - Certificado APK Signature Scheme v2: `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D` (idéntico a `Actual\Android\`)
  - Pruebas unitarias JVM determinísticas: **26/26 aprobadas** (19 nuevas de reconexión/seguridad + 7 de gestos del trackpad).
  - Windows: **sin modificaciones** (la causa raíz se confirmó exclusivamente en Android).

## Control de versiones local (Git) y Archivo Histórico
- **Repositorio Git local:** `D:\Downloads\AndroidRemote\.git` (sin remotos, identidad local `AndroidRemote <androidremote@localhost>`).
- **Línea base estable:** commit `b70961f`, etiqueta `stable-d2.7` en rama `main`.
- **Rama de desarrollo activa:** `feature/d2.5-auto-reconnect`.
- **Archivo histórico verificado (restauración 100% comprobada, sin borrar originales):**
  - `Respaldo\Historial-Codigo-Fuente\backups-completo-D.2.7.zip` (719/719 archivos, SHA-256 `4FFBBB2FFC1972F30C26AE09F45EB2DB87DCEA90200FDD87B10AEE75495FA271`).
  - `Respaldo\Diagnostico-Historico\diag-c5-2-c8.zip` (9/9 archivos, SHA-256 `1D6D36244EBEC371ACE86A5671DACE38F6D6B9451813C7554520E51E8649065E`).
