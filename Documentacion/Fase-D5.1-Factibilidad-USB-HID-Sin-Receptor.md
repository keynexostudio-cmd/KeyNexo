# AndroidRemote — Fase D.5.1: Factibilidad de Teclado y Ratón USB HID Directo Sin Receptor de Windows

## 1. Resumen y decisión de factibilidad

**Decisión técnica (Resultado B — No factible en software puro sin root):**

En un **Xiaomi Poco F5 con Android 15 / HyperOS stock (sin root, con bootloader bloqueado y kernel de fábrica)** conectado a **Windows 11 mediante un cable USB-C de datos estándar**, **NO es técnicamente factible** que una aplicación Android normal (sin privilegios de sistema ni root) emule un dispositivo **USB HID nativo (teclado y ratón)** sin instalar ni ejecutar un receptor o controlador auxiliar en Windows.

Por respeto estricto al principio de honestidad técnica de la Fase D.5.1:

- **No** se ha implementado un modo "USB HID" simulado ni engañoso.
- **No** se ha compilado un nuevo APK de Fase D.5.1 (se mantiene intacto `Pruebas\Android\AndroidRemote-D5.0-UsbExperimental.apk`).
- **No** se han modificado los archivos de producción en `Actual\` ni se ha realizado merge a `main`.
- Se preservan intactos el transporte **USB de red (D.5.0)**, **Bluetooth HID (D.4.6.4)** y **Wi-Fi**.

---

## 2. Distinción técnica: red USB (D.5.0) vs. USB HID nativo (D.5.1)

| Característica | D.5.0 — Red USB (RNDIS / NCM) | D.5.1 — USB HID nativo deseado |
| :--- | :--- | :--- |
| Clase USB expuesta a Windows | Adaptador de red USB (RNDIS / CDC-NCM) | Dispositivo de interfaz humana (`bInterfaceClass = 0x03`, teclado + ratón) |
| Software requerido en Windows | Requiere `AndroidRemote.Receiver.exe` | **Ninguno** (controladores nativos `hidusb.sys`, `kbdhid.sys`, `mouhid.sys`) |
| Dependencia de red / IP / firewall | Sí (subred USB, puerto UDP/TCP, firewall) | No (reportes HID binarios directos por endpoint USB) |
| Viable en Android 15 stock sin root | **Sí** (validado físicamente en Poco F5) | **No** (bloqueado por SDK, permisos y SELinux) |
| Funciona en BIOS / pantalla de inicio | No | Sí (si fuera HID de hardware real) |

---

## 3. Arquitectura USB en modo dispositivo de Android y restricciones

### 3.1. Ausencia de API pública para USB HID Gadget en Android SDK
- El SDK público de Android (`android.hardware.usb.UsbManager`) únicamente expone:
  - **USB Host Mode**: el teléfono actúa como host controlando periféricos USB externos conectados por OTG.
  - **USB Accessory Mode (AOA 1.0 / 2.0)**: protocolo propietario de Android que requiere software/driver específico en el host (no es HID nativo en Windows 11).
- Android **no proporciona ninguna API pública** para registrar descriptores USB HID personalizados ni para cambiar dinámicamente las funciones del controlador USB Device Controller (UDC) desde una aplicación de usuario.
- Esto contrasta con Bluetooth, donde Android sí expone la API pública `android.bluetooth.BluetoothHidDevice` (utilizada por AndroidRemote en D.4.6.4).

### 3.2. Restricciones de permisos (`MANAGE_USB`)
- El permiso `android.permission.MANAGE_USB` tiene nivel de protección `signature|privileged`.
- Ninguna aplicación de terceros ni instalada por el usuario puede obtener este permiso en un dispositivo stock.
- Incluso las aplicaciones de sistema firmadas por el fabricante solo pueden alternar entre funciones USB preconfiguradas por el OEM (`mtp`, `ptp`, `midi`, `adb`, `rndis`, `ncm`, `uvc`), no inyectar descriptores HID arbitrarios.

### 3.3. Linux USB Gadget, ConfigFS (`/config/usb_gadget/`) y `/dev/hidg*`
- Para que un dispositivo Android actúe como teclado y ratón USB HID nativo, el kernel Linux debe habilitar el módulo/función `f_hid` (`CONFIG_USB_CONFIGFS_F_HID`) dentro de **ConfigFS** (`/config/usb_gadget/g1/`).
- Configurar un gadget HID exige:
  1. Escribir descriptores de dispositivo, configuración y reportes HID en `/config/usb_gadget/.../functions/hid.usb0` y `hid.usb1`.
  2. Enlazar las funciones a la configuración activa y escribir el nombre del UDC en `/config/usb_gadget/.../UDC`.
  3. Abrir y escribir reportes HID crudos en `/dev/hidg0` (teclado) y `/dev/hidg1` (ratón).
- En **Android 15 stock** con **SELinux en modo Enforcing**:
  - El dominio `untrusted_app` tiene bloqueado por política SELinux cualquier acceso de lectura/escritura a `/config/usb_gadget/`, `/sys/class/android_usb` y `/dev/hidg*`.
  - Además, los nodos `/dev/hidg*` no existen por defecto sin que un proceso root configure ConfigFS y aplique parches de política SELinux en tiempo de ejecución (`magiskpolicy` / `ksud sepolicy patch`).

### 3.4. Compatibilidad específica con Xiaomi Poco F5 (HyperOS / Android 15)
- **Confirmado**: Un Poco F5 stock con bootloader bloqueado ejecuta SELinux en `Enforcing`, carece de acceso `su`/root y no concede `MANAGE_USB` a aplicaciones de usuario.
- **No verificable sin root/shell privilegiado**: Si el kernel stock de Xiaomi para Poco F5 tiene compilado `CONFIG_USB_CONFIGFS_F_HID=y` en `/proc/config.gz`. No obstante, **incluso si estuviera compilado**, resulta completamente inaccesible para una aplicación sin root.

---

## 4. Evaluación de proyectos open-source existentes

| Proyecto | Licencia | Mecanismo USB | ¿Sin software en Windows? | ¿Requiere Root / Kernel / SELinux? | Conclusión para Poco F5 stock |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `tejado/android-usb-gadget` | GPLv3 | ConfigFS USB Gadget | Sí | **Sí (Root obligatorio)** | Inviable sin root |
| `Arian04/android-hid-client` | GPLv3 | ConfigFS `f_hid` + `/dev/hidg0`, `/dev/hidg1` | Sí | **Sí (Root + parche SELinux + kernel `f_hid`)** | Inviable sin root |
| `pelya/android-keyboard-gadget` | Apache-2.0 / legado | `/dev/hidg0` / parche kernel `f_hid` | Sí | **Sí (Root + soporte kernel `f_hid`)** | Inviable sin root |
| `RemiPelloux/android-hid-kb` | MIT | Script shell ConfigFS `f_hid` | Sí | **Sí (Root obligatorio)** | Inviable sin root |

**Conclusión de la auditoría OSS:** No existe ningún proyecto open-source ni aplicación de Google Play que logre emulación USB HID directa por cable USB-C sin root en Android 14/15 stock.

---

## 5. Alternativas genuinas sin receptor de Windows y tecnologías descartadas

### 5.1. Tecnologías descartadas para el objetivo "sin receptor de Windows"
- **AOA 2.0 (Android Open Accessory)**: Aunque AOA 2.0 definía un perfil HID experimental para Linux/accesorios embebidos, **Windows 11 no incluye un controlador nativo que convierta un teléfono en modo AOA 2.0 en teclado/ratón HID**; requeriría un driver WinUSB/libusb y un servicio en Windows (equivalente a un receptor).
- **ADB (`adb reverse` / `adb forward`)**: Requiere Opciones de Desarrollador, Depuración USB, autorización RSA, `adb.exe` y el receptor de Windows.
- **Anclaje USB (RNDIS/NCM — D.5.0)**: Funciona sin root y con muy baja latencia, pero requiere `AndroidRemote.Receiver.exe` en Windows.

### 5.2. Alternativas reales SIN receptor de Windows (sin root en Poco F5)

1. **Puente hardware externo USB-Serie a USB-HID (cableado, sin root, sin software en Windows 11)**
   - **Opción A — Chip CH9329 + adaptador USB-UART** (~5–10 USD):
     - El Poco F5 usa la API pública **Android USB Host (OTG)** (`UsbManager`) para enviar comandos serie al adaptador UART conectado al CH9329.
     - El otro extremo (CH9329) se conecta al puerto USB de Windows 11 y se enumera como un **teclado y ratón USB HID de hardware 100% nativo**, sin instalar nada en Windows y sin root en Android.
   - **Opción B — Microcontrolador programable (ESP32-S3 o RP2040 con puente UART/USB dual)**:
     - Misma arquitectura: Android controla el microcontrolador vía USB Host OTG (API pública sin root) y el microcontrolador se presenta a Windows 11 como dispositivo compuesto USB HID nativo.
   - *Compensación*: Requiere un pequeño dongle/puente físico externo (~5–15 USD) en lugar de un cable USB-C simple directo.

2. **Bluetooth HID nativo (ya implementado en AndroidRemote D.4.6.4)**
   - Utiliza la API pública `BluetoothHidDevice` sin root y sin receptor de Windows.
   - *Compensación*: Es inalámbrico (Bluetooth), no cableado por USB.

---

## 6. Camino práctico recomendado (Siguiente paso)

Dado que el cable USB directo sin receptor está bloqueado a nivel del sistema operativo Android 15 stock, el usuario tiene dos caminos prácticos claros y honestos según su prioridad:

1. **Opción 1 — Fase D.5.1.x (Mejora práctica del modo USB de red D.5.0, usando solo el cable USB-C actual)**
   - Corregir el fallo de autodescubrimiento UDP sobre la interfaz `rndis0` para evitar tener que introducir la IP manualmente.
   - Documentar u ofrecer un script explícito, opcional y reversible en Windows para ajustar la métrica de la interfaz RNDIS y evitar que el anclaje USB reemplace el tráfico de internet del PC.
   - Mantiene la máxima fiabilidad de texto español largo, dictado por voz y ratón fluido (ya validado físicamente en D.5.0), con la única condición de ejecutar `AndroidRemote.Receiver.exe`.

2. **Opción 2 — Fase D.5.2 (Soporte nativo de puente hardware USB HID: CH9329 / ESP32-S3 / RP2040)**
   - Si el requisito absoluto es **cero software en Windows 11 + conexión física por cable + cero root en Poco F5**, implementar un transporte `UsbHardwareHidBridgeTransport` sobre la API pública Android USB Host (`UsbManager`) compatible con el protocolo estándar CH9329 (o firmware propio en ESP32-S3/RP2040).
   - Permite plug-and-play real en cualquier PC Windows/Linux/macOS e incluso en BIOS/pantallas de inicio de sesión.

---

## 7. Referencia de línea base

- **Rama experimental**: `feature/d3.4-bluetooth-hid`
- **Checkpoint anterior**: `48470b2` (`exp-d5.0-checkpoint-e`)
- **APK experimental vigente (D.5.0)**: `Pruebas\Android\AndroidRemote-D5.0-UsbExperimental.apk`
- **Producción estable intacta**: `main` (`stable-d2.8.1 @ 9e57cc7`) y carpeta `Actual\` sin cambios.
