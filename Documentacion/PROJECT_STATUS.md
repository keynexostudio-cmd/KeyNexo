# Estado del Proyecto — AndroidRemote

*Última consolidación: Fase D.2.7 (2026-11-25)*

## Versiones estables actuales (`Actual\`)
- **Android (Estable, validada físicamente 20/20):** Fase D.2.6.4 — `Actual\Android\AndroidRemote.apk`
  - Tamaño: `15,566,075` bytes
  - SHA-256: `4EC4FEA4883C42B1197972F740A579C5CFE2874D1FE97B1145333B01978401D3`
  - Certificado de firma (APK Signature Scheme v2): `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D` (idéntico a Fase D.2.3)
  - Pruebas automatizadas: **7/7 pruebas unitarias determinísticas de gestos aprobadas**
  - Pruebas físicas: **20/20 aprobadas**, 0 fallidas, 0 no disponibles, 0 no probadas
- **Windows (Estable, validada físicamente 6/6):** Fase D.2.6.2 (`v1.2.6.2`) — `Actual\Windows\AndroidRemote.Receiver.exe`
  - `AndroidRemote.Receiver.dll` SHA-256: `3A27B1F7DF484E0D3BF6DEF6A23121C119129211A76042AE20F23266CE723DC6`
  - `AndroidRemote.Receiver.exe` SHA-256: `31EFD013ECAA32E10C823E27F33BC1F2237D26B6005264A92FBE1173637FAE2E`
  - Entorno completo (9/9 archivos) promovido y verificado bit a bit.
  - Pruebas automatizadas: **103/103 aprobadas** (incluidas 20/20 pruebas gráficas).
  - Lanzador permanente: `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat` (rutas relativas, privilegios estándar, soporte automático para `.dotnet` local).

## Respaldo verificado de versiones estables anteriores (`Respaldo\`)
- **Android Fase D.2.3:** `Respaldo\Android\AndroidRemote.apk` (`515AC8DE960AE0E4E56AD2DACD0AF59B4CE59781ACEF3D705CA821D6164285ED`) + `Respaldo\Source-Android-pre-D.2.6.4\`
- **Windows Fase D.2.4:** `Respaldo\Windows-D.2.4\` (9/9 archivos verificados) + `Respaldo\Source-D.2.4\`
- Manifiestos verificados: `Respaldo\SHA256-MANIFEST.txt` y `Respaldo\SHA256-MANIFEST-D.2.7.txt` (35 archivos, 0 credenciales/claves privadas copiadas).

## Estado por categoría (Implementado vs. Validado vs. Documentado vs. Pendiente)
- **Implementado y validado físicamente:**
  - Modos duales de activación de arrastre persistente en trackpad (*Doble toque sostenido* `150–600 ms` y *Toque sostenido* `250–1500 ms` con clic inmediato de `0 ms` de espera intencional tras `ACTION_UP`), preferencias independientes, migración retrocompatible y restauración a `380 ms`.
  - Ratón relativo, botones persistentes, bloqueo de arrastre, protección de reposicionamiento, scroll 10%–150% con flechas, teclado Unicode español, auto-repetición BACKSPACE/DELETE, botones Atrás/Adelante, háptica, temas y localización ES/EN.
  - Interfaz Windows modernizada sin artefactos (renderizado aislado en `Bitmap` privado), bandeja con clic izquierdo único, protección de instancia única e identidad de compilación en Diagnóstico.
  - TLS 1.2/1.3 obligatorio, J-PAKE de 3 dígitos, ECDSA P-256 en AndroidKeyStore, SPKI pinning, exclusividad de cliente, revocación, recuperación segura de entrada (`InputRecoveryCoordinator`) e indicador no intrusivo `INPUT_STATUS_V1`.
- **Nota de alcance de validación:** La validación física funcional (20/20 Android, 6/6 Windows) confirma el correcto comportamiento operativo, pero **no constituye una auditoría completa de seguridad**. Siguen pendientes las pruebas de seguridad con un segundo dispositivo Android físico y la revisión formal del broker elevado antes de Fase D.3.
- **Documentado y pendiente de implementación (requiere aprobación explícita):**
  - **Fase D.2.5:** Reconexión automática robusta en Android.
  - **Fase D.3:** Control elevado automático con política persistente protegida por administrador (sin temporizadores, sin cuentas regresivas ni renovaciones periódicas).
  - **Teclado inteligente adaptativo:** Investigación previa de HeliBoard / AOSP LatinIME / FlorisBoard y motor independiente sin reemplazar Gboard.
  - **Limpieza histórica:** Pendiente de aprobación explícita del usuario sobre el inventario auditado en Fase D.2.7 (ningún archivo histórico eliminado).
