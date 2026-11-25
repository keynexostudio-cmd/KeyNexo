# Instrucciones de Reversión (Rollback) — AndroidRemote

*Actualizado en Fase D.2.8.2 — Preserva datos de app, identidades de confianza y cambios no confirmados*

## 1. Compatibilidad de paquetes, firma y `versionCode`
Las tres versiones Android disponibles comparten exactamente:
- `applicationId = "com.androidremote"`
- `versionCode = 1`, `versionName = "0.1.0"`
- Certificado APK Signature Scheme v2: `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D`

*(Nota: la compatibilidad de instalación en sitio para reversión se verifica por identidad de paquete, firma y `versionCode = 1`; no se ha ejecutado una instalación física de rollback en el teléfono del usuario durante esta fase.)*

## 2. Rutas exactas de reversión Android
- **Versión estable actual (`stable-d2.8.1`):**
  `D:\Downloads\AndroidRemote\Actual\Android\AndroidRemote.apk`
  SHA-256: `B79701CB96454BC7737497526E79217C0298234F517962EDDAE83C4D92FB099A`
- **Volver a la estable anterior (`stable-d2.5.1`):**
  `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.8.1\Android\AndroidRemote.apk`
  SHA-256: `D915EE155893EEEAE1CB407393E79A09062240D635A1715A7D36A0C7436924BA`
- **Volver a la candidata D.2.8 previa (sin posición configurable Atrás/Adelante):**
  `D:\Downloads\AndroidRemote\Respaldo\Candidates\D.2.8\AndroidRemote.apk`
  SHA-256: `118AF7397306F33D3180BDD3F6A5EA33310D92D66F3AE9F8653FEE406BFE7510`
- **Volver a `stable-d2.7` (Android D.2.6.4 + Windows D.2.6.2):**
  `D:\Downloads\AndroidRemote\Respaldo\Stable-pre-D.2.5.1\`

## 3. Reversión segura de código fuente en Git local (sin comandos destructivos)
Nunca usar `git reset --hard` ni `git clean -fd`:

    git stash push -u -m "respaldo-local-antes-rollback"
    git checkout -b rollback/stable-d2.5.1 stable-d2.5.1

## 4. Reversión Windows (si fuera necesaria en el futuro)
Con un método de entrada alternativo disponible, cerrar el receptor desde la bandeja (*Salir*), copiar los 9 archivos desde `Respaldo\Stable-pre-D.2.8.1\Windows\` (o `Respaldo\Stable-pre-D.2.5.1\Windows\`) hacia `Actual\Windows\`, verificar contra `SHA256-MANIFEST.txt` y relanzar con `Iniciar-AndroidRemote.bat`. Ningún rollback borra `%LocalAppData%\AndroidRemote\` ni AndroidKeyStore.
