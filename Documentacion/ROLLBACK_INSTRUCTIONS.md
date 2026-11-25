# Instrucciones de Reversión (Rollback) — AndroidRemote

*Actualizado en Fase D.2.5.2 — Preserva cambios no confirmados, datos de app y dispositivos de confianza*

## 1. Reversión rápida a la versión estable anterior (`stable-d2.7`: Android D.2.6.4 + Windows D.2.6.2)
Respaldo verificado (19 archivos con manifiesto SHA-256):
`D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.5.1\`

### Android (volver de D.2.5.1 a D.2.6.4)
- **APK verificado:** `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.5.1\Android\AndroidRemote.apk`
  - SHA-256 esperado: `4EC4FEA4883C42B1197972F740A579C5CFE2874D1FE97B1145333B01978401D3`
- Copiar hacia `Actual\Android\AndroidRemote.apk` e instalar manualmente en el teléfono (mismo certificado de firma APK v2; conserva emparejamiento, ajustes y AndroidKeyStore).

### Windows (volver de D.2.5.1 a D.2.6.2)
- **Advertencia de seguridad operativa:** Asegúrese de contar con un método de entrada alternativo (ratón/teclado físico o asistencia) antes de cerrar el receptor Windows.
- **Entorno completo verificado (9/9 archivos):** `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.5.1\Windows\`
  - `AndroidRemote.Receiver.dll` SHA-256: `3A27B1F7DF484E0D3BF6DEF6A23121C119129211A76042AE20F23266CE723DC6`
- Procedimiento:
  1. Cerrar limpiamente el receptor desde la bandeja del sistema (*Salir*).
  2. Copiar los 9 archivos de `Respaldo\Stable-pre-D.2.5.1\Windows\*` hacia `Actual\Windows\`.
  3. Verificar hashes contra `Respaldo\Stable-pre-D.2.5.1\SHA256-MANIFEST.txt`.
  4. Iniciar con `D:\Downloads\AndroidRemote\Iniciar-AndroidRemote.bat`.

### Reversión segura de código fuente en Git local (sin perder cambios locales)
Nunca usar `git reset --hard` ni `git clean -fd`. Para inspeccionar o crear una rama desde la etiqueta anterior preservando cualquier cambio local:

    git stash push -u -m "respaldo-local-antes-rollback"
    git checkout -b rollback/stable-d2.7 stable-d2.7

## 2. Reversión histórica adicional (Android D.2.3 + Windows D.2.4)
- Disponible en `Respaldo\Android\AndroidRemote.apk` (`515AC8DE...`) y `Respaldo\Windows-D.2.4\` (9/9 archivos), verificados en `Respaldo\SHA256-MANIFEST-D.2.7.txt`.
- Ningún procedimiento de reversión modifica dispositivos autorizados en `%LocalAppData%\AndroidRemote\` ni claves de AndroidKeyStore.
