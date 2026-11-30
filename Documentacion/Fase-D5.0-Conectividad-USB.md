# AndroidRemote — Fase D.5.0: Evaluación de Factibilidad y Arquitectura USB

## 1. Matriz de Decisión de Opciones USB (Xiaomi Poco F5 / Android 15 -> Windows 11)

| Criterio | Opción A: USB Tethering (RNDIS/NCM) + TLS/TCP Existente | Opción B: ADB (`adb reverse`) | Opción C: USB HID Gadget Nativo (`ConfigFS`) | Opción D: Android Open Accessory (AOA 2.0) |
| --- | --- | --- | --- | --- |
| Requiere Root | **No** | No | **Sí (root / kernel / permisos privilegiados)** | No |
| Requiere receptor Windows | Sí (reutiliza `Actual\Windows\AndroidRemote.Receiver.exe` **sin cambios**) | Sí + `platform-tools` (`adb.exe`) | No | Sí (demonio + driver WinUSB dedicado) |
| Drivers adicionales Windows 11 | **No** (RNDIS / CDC-NCM nativos en Windows 11) | Sí (driver ADB / OEM) | No | Sí (WinUSB / libusb) |
| Requiere Depuración USB | **No** | **Sí** (Opciones de desarrollador + autorización RSA) | No | No |
| Compatibilidad API pública Android | **100%** (`NetworkInterface`, `DatagramSocket`, `SSLSocket`, `Settings`) | Externa | **No disponible en SDK público** | Compleja (`UsbAccessory` + host custom) |
| Poco F5 (Android 15) + Windows 11 | **Compatible** (usuario activa *Conexión mediante USB* en Ajustes) | Compatible (solo dev) | Bloqueado sin root | Alta fricción |
| Soporte Unicode / Voz larga / Ratón | **100%** (`TEXT_B64` UTF-8 + `MOVE`/`BTN`/`SCROLL` a baja latencia) | 100% | Limitado a HID scancodes | Custom |
| Seguridad | **TLS 1.2/1.3 + SPKI pinning + J-PAKE + ECDSA P-256** | Túnel loopback | Sin cifrado de app | Custom |
| Apto para Google Play | **Sí** | **No** | **No** | Parcial (requiere driver externo) |

## 2. Decisión de Arquitectura Seleccionada

**Opción A — Interfaz de red USB (USB Tethering RNDIS/NCM) sobre `ConnectionChannel.USB_WINDOWS_RECEIVER` reutilizando el protocolo autenticado TLS/TCP y el receptor Windows estable.**

- `TcpRemoteServer.cs:364` ya enlaza `TcpListener(IPAddress.Any, 45678)` y `UdpDiscoveryResponder.cs:40` ya enlaza `IPEndPoint(IPAddress.Any, 45679)`.
- **No se requiere modificar ni recompilar `Actual\Windows\AndroidRemote.Receiver.exe`.**
- Descubrimiento aislado estrictamente a la interfaz USB (`rndis*`, `usb*`, `ncm*`, `ecm*`) enlazando el socket UDP a la IPv4 local de la interfaz USB y enviando broadcast únicamente a la subred USB (nunca escanea Wi-Fi ni redes externas).
- Limitación documentada de Android sin root: una app normal no puede activar USB Tethering silenciosamente (`TETHER_PRIVILEGED`); AndroidRemote detecta la interfaz automáticamente y ofrece un botón directo a los Ajustes de Anclaje USB de Android.

## 3. Backlog Preservado de Fases Futuras (No Implementadas en D.5.0)

- **D.4.6.4.1**: suavidad de movimiento manual del puntero Bluetooth HID, selección con `Ctrl+Click` / `Shift+Click` en Explorador de Windows, y pérdida ocasional residual de letras en dictado Bluetooth.
- **D.4.6.5**: dictado incremental en tiempo real estilo Gboard.
- **D.4.6.6**: curva no lineal reforzada en bordes de barra espaciadora para navegación de cursor.
- **D.4.7**: diccionario offline español/inglés enriquecido y predicción contextual más coherente.
- **D.4.8**: investigación de transporte opcional Bluetooth Classic RFCOMM.
- **D.5.2**: reorganización compacta exclusiva de la pantalla de Ajustes (sin tocar la interfaz principal).
- **D.6.0**: preparación para publicación gratuita en Google Play y donaciones opcionales.
