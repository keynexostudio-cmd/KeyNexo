# Instrucciones de Reversión (Rollback) — AndroidRemote

*Verificado en Fase D.2.7 (2026-11-25)*

## 1. Reversión de la Aplicación Android (de Fase D.2.6.4 a Fase D.2.3)
- **APK estable anterior verificado:**
  `D:\Downloads\AndroidRemote\Respaldo\Android\AndroidRemote.apk`
  - SHA-256 esperado: `515AC8DE960AE0E4E56AD2DACD0AF59B4CE59781ACEF3D705CA821D6164285ED`
- **Procedimiento:**
  1. Verificar el hash del archivo de respaldo:
     ```powershell
     Get-FileHash -LiteralPath 'D:\Downloads\AndroidRemote\Respaldo\Android\AndroidRemote.apk' -Algorithm SHA256
     ```
  2. Copiar el respaldo hacia `Actual\Android\AndroidRemote.apk` (si se desea revertir la publicación estable):
     ```powershell
     Copy-Item -LiteralPath 'D:\Downloads\AndroidRemote\Respaldo\Android\AndroidRemote.apk' -Destination 'D:\Downloads\AndroidRemote\Actual\Android\AndroidRemote.apk' -Force
     ```
  3. Instalar manualmente `AndroidRemote.apk` en el teléfono Android (ambas versiones comparten el mismo certificado de firma APK Signature Scheme v2).
  4. Para restaurar también el código fuente Android previo a Fase D.2.6.4, restaurar desde `D:\Downloads\AndroidRemote\Respaldo\Source-Android-pre-D.2.6.4\` hacia `D:\Downloads\AndroidRemote\app\src\`.

## 2. Reversión del Receptor Windows (de Fase D.2.6.2 a Fase D.2.4)
- **Entorno estable anterior verificado (9/9 archivos):**
  `D:\Downloads\AndroidRemote\Respaldo\Windows-D.2.4\`
  - `AndroidRemote.Receiver.exe` SHA-256: `46D8F7546D468C104942F0AF8A9FFA25650C6B8BE97D38F20F82490B9BDF30B9`
  - `AndroidRemote.Receiver.dll` SHA-256: `03EC57D993F3BC38F7FF587C8185733737854B5E4E2AF9FC77E924736A0FEDE7`
- **Advertencia de seguridad operativa:** Antes de cerrar el receptor en ejecución, asegúrese de contar con un método de entrada alternativo (ratón/teclado físico o asistencia) para no perder el control de Windows.
- **Procedimiento:**
  1. Cerrar limpiamente el receptor Windows desde el icono de la bandeja del sistema (*Salir*).
  2. Verificar que no quede ningún proceso `AndroidRemote.Receiver.exe` en ejecución.
  3. Copiar los 9 archivos completos desde `Respaldo\Windows-D.2.4\` hacia `Actual\Windows\`:
     ```powershell
     Copy-Item -Path 'D:\Downloads\AndroidRemote\Respaldo\Windows-D.2.4\*' -Destination 'D:\Downloads\AndroidRemote\Actual\Windows\' -Force
     ```
  4. Verificar los hashes contra `Respaldo\SHA256-MANIFEST-D.2.7.txt`.
  5. Iniciar nuevamente mediante `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`.
  6. Para restaurar el código fuente Windows de Fase D.2.4, utilizar `D:\Downloads\AndroidRemote\Respaldo\Source-D.2.4\`.

## 3. Verificación de Integridad del Respaldo
Todos los archivos en `Respaldo\` están registrados en:
- `D:\Downloads\AndroidRemote\Respaldo\SHA256-MANIFEST.txt` (manifiesto original de consolidación)
- `D:\Downloads\AndroidRemote\Respaldo\SHA256-MANIFEST-D.2.7.txt` (manifiesto ampliado de 35 archivos verificado en Fase D.2.7)
