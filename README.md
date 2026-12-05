# KeyNexo+ — Savage Studio

**Tu computador, a tu alcance.** / **Your computer, within reach.**

Desarrollado por **Fredy Soto** bajo **Savage Studio**.  
**Gratis para siempre** — sin muros de pago, sin funciones bloqueadas y sin anuncios intrusivos.

---

## Español

### ¿Qué es KeyNexo+?
**KeyNexo+** convierte tu teléfono Android en un teclado inteligente, trackpad de precisión y controlador de dictado por voz para Windows, diseñado con especial atención a la **accesibilidad para personas con movilidad reducida**, la productividad diaria con una sola mano y flujos creativos como diseño y modelado 3D.

### Métodos de conexión soportados
| Método | ¿Requiere receptor Windows? | Notas clave |
| --- | --- | --- |
| **USB HID directo vía ESP32-S3 (CH343)** | **No** | El PC reconoce el ESP32-S3 como teclado y mouse USB HID estándar. Funciona incluso en pantallas seguras UAC de Windows. |
| **Bluetooth HID nativo** | **No** | Emparejamiento directo por Bluetooth como teclado/mouse HID (sujeto a compatibilidad del dispositivo Android/Windows). |
| **Wi-Fi (red local)** | **Sí** (`KeyNexo+ Windows Receiver`) | Conexión cifrada TLS local con descubrimiento automático y emparejamiento de 3 dígitos. |
| **Anclaje USB (USB Tethering)** | **Sí** (`KeyNexo+ Windows Receiver`) | Alternativa por cable usando el receptor de Windows. |

> **Nota sobre ESP32-S3:** La programación inicial automática del ESP32-S3 desde Android **aún no está implementada** en la versión `1.0.0`. El código fuente del firmware validado se encuentra en `Experimental/ESP32-S3/AndroidRemote-D5.2.1-HID` para placas ESP32-S3 doble USB-C con puente CH343 (`VID 0x1A86 / PID 0x55D3`). No se garantiza compatibilidad con otros modelos no probados.

> **Limitación conocida con UAC en modos con receptor Windows:** En Wi-Fi y Anclaje USB, las ventanas elevadas o el escritorio seguro UAC de Windows restringen la inyección de entrada desde aplicaciones de usuario estándar. Para interactuar con pantallas UAC sin software adicional en Windows, utiliza el modo **USB HID directo con ESP32-S3**.

### Características destacadas (v1.0.0)
- Teclado español/inglés offline con diccionario unificado ampliado (34,696 palabras en español, 18,053 en inglés y 1,483 nombres/apellidos de Latinoamérica y EE.UU.).
- Corrección ortográfica **estrictamente manual** con hasta 3 sugerencias legibles, detección fonética y de teclas vecinas QWERTY (incluyendo errores en la primera letra).
- Navegación de cursor en la barra espaciadora estilo Gboard (toque corto = espacio, arrastre horizontal = cursor, bordes izquierdo/derecho continuos con detención inmediata).
- Dictado por voz accesible con cancelación silenciosa y botón de micrófono ubicado tras **Cambiar ventana**.
- Modificadores persistentes (`Ctrl`, `Shift`, `Alt`, `Win`), botones de mouse con bloqueo para arrastre accesible y temas claro/oscuro/alto contraste.

### Requisitos
- **Android:** Android 8.0 (API 26) o superior; soporte USB Host (OTG) para modo ESP32-S3.
- **Windows (solo para Wi-Fi / USB Tethering):** Windows 10/11 x64.

### Soporte y sugerencias
- Correo oficial: **keynexostudio@gmail.com**

---

## English

### What is KeyNexo+?
**KeyNexo+** turns your Android phone into an intelligent keyboard, precision trackpad, and voice-dictation controller for Windows, built with a focus on **accessibility for people with reduced mobility**, one-handed daily productivity, and creative workflows such as 3D design and modeling.

### Supported Connection Methods
- **Direct ESP32-S3 USB HID (No Windows receiver required):** Windows sees a standard USB HID keyboard & mouse, including on Windows UAC secure desktop screens.
- **Native Bluetooth HID (No Windows receiver required):** Direct Bluetooth HID peripheral mode where supported.
- **Local Wi-Fi / USB Tethering (Requires KeyNexo+ Windows Receiver):** Local TLS-encrypted connection with 3-digit pairing. Note that Windows UAC elevated prompts restrict standard user-mode input injection when using the Windows receiver.

### Support & Feedback
- Official email: **keynexostudio@gmail.com**

### Third-Party Licenses & End User License Agreement (EULA)
- End User License Agreement: [`docs/legal/EULA-ES.txt`](docs/legal/EULA-ES.txt) (Español) | [`docs/legal/EULA-EN.txt`](docs/legal/EULA-EN.txt) (English)
- Third-party open-source notices: `app/src/main/assets/dict/LICENSE-FrequencyWords.txt`, `app/src/main/assets/dict/NOTICE-UnifiedVocabulary.txt`, and `Releases/KeyNexo-v1.0.0/LICENSES-THIRD-PARTY.md`.
