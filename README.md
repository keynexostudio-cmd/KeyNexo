# KeyNexo+ — Savage Studio

**Tu computador, a tu alcance.** / **Your computer, within reach.**

Desarrollado por **Fredy Soto** bajo **Savage Studio** · **Versión estable `1.0.1`**  
**Gratis para siempre** — sin muros de pago, sin funciones bloqueadas y sin anuncios intrusivos.

📥 **[Descargar KeyNexo+ v1.0.1 en GitHub Releases / Download from GitHub Releases](https://github.com/keynexostudio-cmd/KeyNexo/releases/latest)**

---

## Capturas reales / Real Application Screenshots

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/keynexo_capture_combined_top.png" alt="KeyNexo+ teclado principal y trackpad" width="240" /><br />
      <sub><strong>ES:</strong> Teclado inteligente superior y trackpad con botones de mouse y barra accesible.<br /><strong>EN:</strong> Main keyboard on top with precision trackpad, mouse buttons and accessible toolbar.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/keynexo_capture_combined_trackpad.png" alt="KeyNexo+ vista alternativa trackpad arriba y teclado abajo" width="240" /><br />
      <sub><strong>ES:</strong> Vista alternativa (trackpad arriba, teclado abajo) para uso ergonómico con una sola mano.<br /><strong>EN:</strong> Alternative combined layout (trackpad on top, keyboard below) for one-handed reach.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/keynexo_capture_mouse_settings.png" alt="KeyNexo+ ajustes de mouse y accesibilidad" width="240" /><br />
      <sub><strong>ES:</strong> Ajustes de mouse y accesibilidad: bloqueo de arrastre e inercia configurable.<br /><strong>EN:</strong> Mouse & accessibility settings: drag-lock activation delay and configurable cursor inertia.</sub>
    </td>
  </tr>
  <tr>
    <td align="center" colspan="3">
      <table>
        <tr>
          <td align="center" width="50%">
            <img src="docs/screenshots/keynexo_capture_connections_top.png" alt="KeyNexo+ conexión ESP32-S3 USB HID directo" width="240" /><br />
            <sub><strong>ES:</strong> Conexiones: ESP32-S3 USB HID directo (sin receptor Windows), Wi-Fi y USB.<br /><strong>EN:</strong> Connections: Direct ESP32-S3 USB HID (no Windows receiver), Wi-Fi and USB.</sub>
          </td>
          <td align="center" width="50%">
            <img src="docs/screenshots/keynexo_capture_connections_lower.png" alt="KeyNexo+ conexiones Wi-Fi, Anclaje USB y Bluetooth HID" width="240" /><br />
            <sub><strong>ES:</strong> Configuración de Wi-Fi, Anclaje USB (Receptor Windows) y Bluetooth HID nativo.<br /><strong>EN:</strong> Wi-Fi, USB Tethering (Windows Receiver) and native Bluetooth HID settings.</sub>
          </td>
        </tr>
      </table>
    </td>
  </tr>
</table>

---

## Español

### ¿Qué es KeyNexo+?
**KeyNexo+** convierte tu teléfono Android en un teclado inteligente, trackpad de precisión y controlador de dictado por voz para Windows, diseñado con especial atención a la **accesibilidad para personas con movilidad reducida**, la productividad diaria con una sola mano y flujos creativos como diseño y modelado 3D.

### Características principales (v1.0.1)
- **Modo zurdo (accesibilidad — Nuevo en v1.0.1):** Activable desde **Ajustes → Mouse → Modo zurdo** (desactivado por defecto en modo diestro, persistente entre reinicios). Mueve la franja vertical de scroll al borde izquierdo del trackpad e intercambia las funciones de clic de los botones izquierdo y derecho (el botón visual izquierdo envía clic derecho y el botón visual derecho envía clic izquierdo), **manteniendo intactas las etiquetas y posiciones originales de los botones** y el botón central sin cambios.
- **Teclado inteligente offline y corrección manual:** Diccionario unificado ampliado (34,696 palabras en español, 18,053 en inglés y 1,483 nombres/apellidos de Latinoamérica y EE.UU.). Corrección ortográfica **estrictamente manual** con hasta 3 sugerencias legibles, detección fonética y de teclas vecinas QWERTY (incluyendo errores en la primera letra).
- **Navegación de cursor estilo Gboard en la barra espaciadora:** Toque corto inserta espacio; arrastre horizontal mueve el cursor con parada inmediata en el centro y repetición controlada en los bordes izquierdo y derecho.
- **Trackpad y controles de mouse accesibles:** Sensibilidad ajustable, inercia configurable, botones izquierdo/central/derecho con **bloqueo de arrastre** para operar sin mantener pulsado y rueda/flechas dedicadas.
- **Dictado por voz accesible:** Reconocimiento por voz con cancelación silenciosa y botón de micrófono configurable tras *Cambiar ventana*.
- **Personalización accesible:** Modificadores persistentes (`Ctrl`, `Shift`, `Alt`, `Win`), distribución reversible (teclado arriba o trackpad arriba), tamaños y temas claro/oscuro/alto contraste.

### Métodos de conexión soportados
| Método | ¿Requiere receptor Windows? | Descripción y notas clave |
| --- | --- | --- |
| **ESP32-S3 — USB HID directo** | **No** | Opera con hardware compatible verificado (placa ESP32-S3 doble USB-C con puente CH343 `VID 0x1A86 / PID 0x55D3`) sin instalar software en Windows. Compatible con pantallas seguras UAC. |
| **Bluetooth HID nativo** | **No** | Emparejamiento directo por Bluetooth como teclado/mouse HID sin receptor en Windows (sujeto a compatibilidad del dispositivo). |
| **Wi-Fi (red local)** | **Sí** (`KeyNexo+ Windows Receiver`) | Conexión local cifrada con TLS y emparejamiento de 3 dígitos mediante el receptor de Windows. |
| **Anclaje USB (USB Tethering)** | **Sí** (`KeyNexo+ Windows Receiver`) | Conexión por cable USB utilizando el receptor de Windows. |

### Requisitos del sistema
- **Android:** Android 8.0 (API 26) o superior; soporte USB Host (OTG) para el modo ESP32-S3 USB HID directo.
- **Windows (solo para Wi-Fi y Anclaje USB):** Windows 10/11 x64. El instalador `KeyNexo-Windows-Setup-v1.0.0.exe` es **autocontenido** (incluye el runtime `.NET 10` necesario y no requiere descargas adicionales).

### Descarga e instalación desde GitHub Releases
Descarga los instaladores oficiales y el archivo `SHA256SUMS.txt` desde **[GitHub Releases](https://github.com/keynexostudio-cmd/KeyNexo/releases/latest)**:

1. **Android (`KeyNexo-Android-v1.0.1.apk`):**
   - Descarga el APK oficial firmado desde Releases.
   - Habilita temporalmente la instalación desde orígenes desconocidos para tu navegador o gestor de archivos.
   - Instala o actualiza **KeyNexo+** directamente sobre v1.0.0 (sin necesidad de desinstalar; conserva tus preferencias y aceptación del EULA).
2. **Windows — Opcional, solo para Wi-Fi / Anclaje USB (`KeyNexo-Windows-Setup-v1.0.0.exe` — compatible sin cambios con v1.0.1):**
   - Ejecuta `KeyNexo-Windows-Setup-v1.0.0.exe`.
   - Elige idioma (Español o Inglés), acepta el EULA y completa el asistente (no requiere reiniciar Windows).
   - Permite los puertos locales TCP `45678` y UDP `45679` en el Firewall de Windows si se solicita y empareja con el código de 3 dígitos.

### Limitaciones conocidas
- **Vibración/jitter del cursor en Bluetooth HID:** El movimiento del cursor mediante Bluetooth HID puede presentar ligera vibración (*jitter*) según la pila Bluetooth de Android/Windows. Para máxima suavidad se recomienda **ESP32-S3 USB HID directo** o **Wi-Fi / Anclaje USB**.
- **Escritorio seguro UAC de Windows (modos con receptor):** En Wi-Fi y Anclaje USB, Windows bloquea la inyección de entrada desde aplicaciones de usuario estándar sobre ventanas elevadas UAC. Para controlar pantallas UAC sin software en Windows, utiliza **ESP32-S3 USB HID directo**.
- **Programación inicial del ESP32-S3 desde Android:** El aprovisionamiento/flasheo automático del firmware ESP32-S3 desde Android **aún no está disponible** en la versión `1.0.0`. El código fuente del firmware validado se encuentra en `Experimental/ESP32-S3/AndroidRemote-D5.2.1-HID`.

### Licencia (EULA), código fuente, soporte y créditos
- **Modelo de distribución y código fuente (Todos los derechos reservados):** KeyNexo+ es **gratuito para usuarios finales**, pero **NO es software de código abierto (open-source)**. El repositorio es públicamente visible únicamente con fines de consulta, evaluación, transparencia y revisión de seguridad. Todo el código fuente original y la marca están protegidos por **Todos los derechos reservados** — consulta [`LICENSE`](LICENSE).
- **Acuerdo de Licencia de Usuario Final (EULA — obligatorio antes de usar/instalar):** [`docs/legal/EULA-ES.txt`](docs/legal/EULA-ES.txt) (Español) · [`docs/legal/EULA-EN.txt`](docs/legal/EULA-EN.txt) (English)
- **Avisos de componentes de terceros:** [`LICENSES-THIRD-PARTY.md`](LICENSES-THIRD-PARTY.md)
- **Nota técnica para compilación local (JDK 17):** Android Gradle Plugin `8.5.2` requiere **JDK 17**. Configura `JAVA_HOME` apuntando a tu instalación local de JDK 17 o define `org.gradle.java.home` en tu archivo de usuario `~/.gradle/gradle.properties` (fuera del repositorio).
- **Soporte y solicitudes de autorización:** **keynexostudio@gmail.com**
- **Créditos:** Desarrollado por **Fredy Soto** — **Savage Studio**.

---

## English

### What is KeyNexo+?
**KeyNexo+** turns your Android phone into an intelligent keyboard, precision trackpad, and voice-dictation controller for Windows, built with a focus on **accessibility for people with reduced mobility**, one-handed daily productivity, and creative workflows such as 3D design and modeling.

### Key Features (v1.0.1)
- **Left-Handed Mode (Accessibility — New in v1.0.1):** Enable under **Settings → Mouse → Left-Handed Mode** (default OFF / right-handed, saved persistently). Moves the vertical scrolling strip to the left edge of the trackpad and swaps the click functions of the visual left and right mouse buttons (visual left button sends right click; visual right button sends left click) while **keeping original button labels and positions unchanged** and leaving the middle button unchanged.
- **Offline Smart Keyboard & Manual Spelling Suggestions:** Expanded unified dictionary (34,696 Spanish words, 18,053 English words, and 1,483 LATAM/US names). **Strictly manual** spelling corrections with up to 3 readable suggestions, phonetic matching, and 2D QWERTY neighbor detection (including first-letter typos).
- **Gboard-like Spacebar Cursor Navigation:** Short tap types a space; horizontal drag glides the cursor with immediate center stop and controlled left/right edge repeat.
- **Accessible Trackpad & Mouse Controls:** Adjustable sensitivity, configurable inertia, left/middle/right mouse buttons with **drag-lock**, and dedicated scroll/arrow controls.
- **Accessible Voice Dictation:** Voice recognition with silent intentional cancellation and configurable microphone button after *Switch Window*.
- **Accessible Customization:** Persistent keyboard modifiers (`Ctrl`, `Shift`, `Alt`, `Win`), reversible layout (keyboard on top or trackpad on top), sizing, and light/dark/high-contrast themes.

### Supported Connection Methods
| Method | Requires Windows Receiver? | Description & Key Notes |
| --- | --- | --- |
| **Direct ESP32-S3 USB HID** | **No** | Operates with verified compatible hardware (dual USB-C ESP32-S3 board with CH343 bridge `VID 0x1A86 / PID 0x55D3`) with no Windows software required. Works on Windows UAC screens. |
| **Native Bluetooth HID** | **No** | Direct Bluetooth HID keyboard & mouse pairing without installing a Windows receiver (subject to device compatibility). |
| **Wi-Fi (Local Network)** | **Yes** (`KeyNexo+ Windows Receiver`) | Local TLS-encrypted connection with 3-digit pairing via the Windows receiver. |
| **USB Tethering** | **Yes** (`KeyNexo+ Windows Receiver`) | Wired USB tethering connection via the Windows receiver. |

### System Requirements
- **Android:** Android 8.0 (API 26) or higher; USB Host (OTG) support for Direct ESP32-S3 USB HID mode.
- **Windows (Wi-Fi & USB Tethering only):** Windows 10/11 x64. `KeyNexo-Windows-Setup-v1.0.0.exe` is **self-contained** (bundles the required `.NET 10` runtime with no separate downloads).

### Download & Installation via GitHub Releases
Download official installers and `SHA256SUMS.txt` from **[GitHub Releases](https://github.com/keynexostudio-cmd/KeyNexo/releases/latest)**:

1. **Android (`KeyNexo-Android-v1.0.1.apk`):**
   - Download the signed release APK from Releases.
   - Allow installing unknown apps for your browser or file manager on Android.
   - Install or update **KeyNexo+** directly over v1.0.0 (no uninstall required; preserves preferences and EULA acceptance).
2. **Windows — Optional, Wi-Fi / USB Tethering only (`KeyNexo-Windows-Setup-v1.0.0.exe` — fully compatible with v1.0.1 without changes):**
   - Run `KeyNexo-Windows-Setup-v1.0.0.exe`.
   - Select your language (Spanish or English), accept the EULA, and complete installation (no Windows restart required).
   - Allow local TCP `45678` and UDP `45679` in Windows Firewall if prompted, then pair using the 3-digit code.

### Known Limitations
- **Bluetooth HID Cursor Jitter:** Mouse cursor movement over Bluetooth HID may exhibit jitter depending on Android/Windows Bluetooth stack compatibility. For ultra-smooth precision, use **Direct ESP32-S3 USB HID** or **Wi-Fi / USB Tethering**.
- **Windows UAC Secure Desktop (Receiver Modes):** Over Wi-Fi and USB Tethering, Windows restricts standard user-mode input injection into elevated UAC prompts. Use **Direct ESP32-S3 USB HID** for receiver-free UAC interaction.
- **ESP32-S3 Provisioning from Android:** Automatic first-time ESP32-S3 firmware flashing from Android is **not available yet** in v1.0.0. The validated firmware source is located in `Experimental/ESP32-S3/AndroidRemote-D5.2.1-HID`.

### Source-Code Copyright, EULA, Third-Party Notices, Support & Credits
- **Distribution & Source-Code Model (All Rights Reserved — Not Open Source):** KeyNexo+ is **free of charge for end users**, but it is **NOT open-source software**. This repository is publicly visible solely for viewing, evaluation, transparency, and security review. Original source code and branding are **Copyright (c) 2026 Fredy Soto — Savage Studio. All rights reserved** — see [`LICENSE`](LICENSE).
- **Mandatory End User License Agreement (EULA):** [`docs/legal/EULA-ES.txt`](docs/legal/EULA-ES.txt) (Español) · [`docs/legal/EULA-EN.txt`](docs/legal/EULA-EN.txt) (English)
- **Third-Party Open-Source Notices:** [`LICENSES-THIRD-PARTY.md`](LICENSES-THIRD-PARTY.md), `app/src/main/assets/dict/LICENSE-FrequencyWords.txt`, `app/src/main/assets/dict/NOTICE-UnifiedVocabulary.txt`, and `app/src/main/assets/dict/LICENSE-EducationalDictionary.txt`.
- **Building from Source (JDK 17):** Android Gradle Plugin `8.5.2` requires **JDK 17**. Set `JAVA_HOME` to a local JDK 17 installation or configure `org.gradle.java.home` in your user-level `~/.gradle/gradle.properties` (outside the repository).
- **Official Support & Authorization Requests:** **keynexostudio@gmail.com**
- **Credits:** Created by **Fredy Soto** — **Savage Studio**.
