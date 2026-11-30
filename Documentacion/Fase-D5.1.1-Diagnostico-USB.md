# AndroidRemote — Fase D.5.1.1 (Checkpoint A): Diagnóstico de Causa Raíz del Fallo de Descubrimiento USB

## 1. Síntoma confirmado físicamente

- **Hardware validado:** Xiaomi Poco F5 (Android 15 / HyperOS, `Compartir internet vía USB` activo -> `rndis0`, ejemplo observado `10.223.195.56`) + Windows 11 + cable USB-C de datos estándar.
- **Resultado observado en D.5.0:**
  - `Buscar PC por USB` falla mostrando `Ningún receptor Windows respondió en la subred USB.`
  - La conexión **manual por IP** sobre TCP `45678` funciona completamente (ratón, teclado y dictado por voz).

## 2. Causas raíz verificadas en el código fuente

### Causa raíz #1 (PRINCIPAL — 100 % determinista): Incompatibilidad de protocolo UDP en `UsbPcDiscovery.kt` frente a `UdpDiscoveryResponder.cs`

Al auditar `app/src/main/java/com/androidremote/data/transport/UsbPcDiscovery.kt` frente a `windows-receiver/AndroidRemote.Receiver/Networking/UdpDiscoveryResponder.cs` y `LanPcDiscovery.kt`, se detectaron **tres incompatibilidades exactas**:

1. **Prefijo de solicitud incompatible:**
   - `UdpDiscoveryResponder.cs` (líneas 15 y 52) exige: `message.StartsWith("ANDROID_REMOTE_DISCOVER", StringComparison.OrdinalIgnoreCase)`.
   - `LanPcDiscovery.kt` (línea 301) envía: `"ANDROID_REMOTE_DISCOVER|1.0"`.
   - `UsbPcDiscovery.kt` (línea 149) enviaba: `"ANDROIDREMOTE_DISCOVER_V1"` (**sin guion bajo entre `ANDROID` y `REMOTE`**).
   - **Efecto:** Windows recibía el datagrama y lo descartaba silenciosamente en la línea 52 (`continue;`).
2. **Prefijo de respuesta incompatible:**
   - `UdpDiscoveryResponder.cs` (líneas 16 y 60–61) responde con `"ANDROID_REMOTE_OFFER|{machineName}|{tcpPort}|{matchingLocalIp}|{receiverId}|TLS1"`.
   - `UsbPcDiscovery.kt` (línea 159) solo aceptaba `"ANDROIDREMOTE_OFFER_V1"` o `"ANDROIDREMOTE_OFFER_V2"`.
   - **Efecto:** Incluso si Windows hubiese respondido, Android habría descartado toda oferta válida.
3. **Desfase de índices de campos en el paquete `OFFER`:**
   - En el protocolo real de `UdpDiscoveryResponder.cs`:
     - `parts[0]` = `"ANDROID_REMOTE_OFFER"`
     - `parts[1]` = `machineName`
     - `parts[2]` = `tcpPort`
     - `parts[3]` = `matchingLocalIp`
     - `parts[4]` = `receiverId` (opcional)
     - `parts[5]` = `"TLS1"` (opcional)
   - `UsbPcDiscovery.kt` (línea 162) leía `parts[3]` como `receiverId` e ignoraba `parts[4]`.

### Causa raíz #2 (SECUNDARIA — resiliencia frente a broadcast en RNDIS / Firewall de Windows):
- En Windows 11, el adaptador RNDIS creado al activar `Compartir internet vía USB` suele clasificarse inicialmente como perfil **Público**; algunos entornos filtran broadcast dirigido (`x.x.x.255`) mientras permiten unicast UDP o TCP.
- `UsbPcDiscovery.kt` solo enviaba broadcast dirigido y no intentaba unicast a la última IP USB válida en caché ni un sondeo unicast acotado a la subred `/24` USB como respaldo controlado.

### Causa raíz #3 (Ciclo de vida y reconexión USB — para Checkpoint C):
- `ConnectionViewModel.connectUsbInternal()` invocaba directamente `usb.connect(...)` sin iniciar `RemoteConnectionService` en primer plano (`ACTION_CONNECT_USB`), y `RemoteConnectionService.onDestroy()` no desconectaba `usbTransport`.
- No existía un monitor de disponibilidad de interfaz USB para reconexión automática al enchufar el cable, activar anclaje USB o reiniciar el receptor Windows.

## 3. Verificación del lado Windows (`UdpDiscoveryResponder.cs` y `TcpRemoteServer.cs`)

- `UdpDiscoveryResponder.cs` ya enlaza sobre `IPAddress.Any` (`0.0.0.0:45679`) con `ReuseAddress = true` y `EnableBroadcast = true`, y selecciona `FindBestMatchingLocalIp(result.RemoteEndPoint.Address)` comparando subred IPv4 por interfaz activa.
- Por tanto, el receptor Windows **ya es compatible con paquetes UDP en la subred RNDIS** en cuanto Android envía el protocolo correcto (`ANDROID_REMOTE_DISCOVER|1.0`) y parsea correctamente `ANDROID_REMOTE_OFFER|...`.

## 4. Plan de corrección mínimo y verificable

- **Checkpoint B:** Corregir el protocolo en `UsbPcDiscovery.kt` para alinear con `UdpDiscoveryResponder.cs` (`ANDROID_REMOTE_DISCOVER|1.0` y `ANDROID_REMOTE_OFFER|...`), añadiendo descubrimiento por capas estrictamente acotado a la interfaz USB (1. Broadcast dirigido USB, 2. Unicast a IP USB en caché si está en la misma subred, 3. Sondeo unicast UDP acotado a subred USB `/24` solo si broadcast/caché no responden, 4. Respaldo manual IP).
- **Checkpoint C:** Añadir `ACTION_CONNECT_USB` a `RemoteConnectionService` y un monitor de disponibilidad + reconexión automática con backoff exponencial, cancelación segura y sin pérdida de estado al desconectar manualmente.
- **Checkpoint D:** Política opcional, explícita y reversible en el receptor Windows para priorizar la ruta de internet Wi-Fi/Ethernet del hogar y mantener el anclaje USB como respaldo secundario, manteniendo el tráfico de control de AndroidRemote sobre USB.
- **Checkpoint E:** Inicio automático opcional del receptor Windows al iniciar sesión (`HKCU\...\Run`, sin privilegios de administrador, instancia única, bandeja del sistema).
- **Checkpoint F:** Integración final, pruebas automatizadas Android + Windows, compilación de artefactos experimentales D.5.1.1 y verificación de integridad de `Actual\`.
