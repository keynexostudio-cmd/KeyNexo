# AndroidRemote — Fase D.5.1.2.2: Control del Escritorio Seguro UAC de Windows 11
## Estudio de Factibilidad Multitransporte y Arquitectura Segura

---

## 1. Diagnóstico del fallo actual en UAC (Checkpoint A)

El usuario confirmó físicamente que AndroidRemote pierde el control de entrada en el instante en que Windows 11 muestra el cuadro de consentimiento UAC (`Sí / No`), **incluso ejecutando `AndroidRemote.Receiver.exe` como Administrador**.

### Causas raíz verificadas en el código fuente y en el modelo de seguridad de Windows 11

1. **Separación entre ventanas elevadas (`WinSta0\Default`) y Escritorio Seguro UAC (`WinSta0\Winlogon`):**
   - Ejecutar el receptor como Administrador otorga un token de **Integridad Alta (`High Integrity`, `S-1-16-12288`)** dentro del escritorio `WinSta0\Default`. Esto permite que `SendInput` funcione en aplicaciones elevadas normales (Administrador de tareas, `regedit`, PowerShell elevado), pero **NO** en el Escritorio Seguro UAC.
   - Al mostrarse un aviso UAC (`consent.exe`), Windows conmuta el escritorio de entrada activo de `WinSta0\Default` a **`WinSta0\Winlogon`**.
   - Por diseño de seguridad de Microsoft:
     1. `SendInput` solo inyecta eventos en el escritorio asociado al hilo que lo invoca (`Default`).
     2. Un proceso Administrador común (Integridad Alta) **no tiene permisos DACL** para abrir `WinSta0\Winlogon` con `OpenInputDesktop` / `SetThreadDesktop`; dichos permisos están reservados a `NT AUTHORITY\SYSTEM` y `Winlogon`.
2. **Estado real de la infraestructura D.2.2 / D.3 existente en AndroidRemote:**
   - `AndroidRemote.InputBroker` ya implementa un servidor Named Pipe endurecido (`FirstPipeInstance`, `Deny NetworkSid`, HMAC-SHA256, verificación PID/imagen/SID/sesión, lista blanca estricta sin shell, validación de `C:\Program Files\AndroidRemote` con ACLs y sin reparse points).
   - Sin embargo:
     - `AndroidRemote.InputBroker\Program.cs` falla cerrado deliberadamente (`return 4`) y **no es aún un Servicio de Windows (`NT AUTHORITY\SYSTEM`)**.
     - `BrokerPipeServer.cs` (línea 114) rechaza explícitamente cualquier escritorio distinto de `Default`.
     - `ReceiverHostService.cs` (líneas 176–195) mantiene bloqueada la activación elevada hasta contar con instalación protegida en `Program Files`.

---

## 2. Arquitectura verificada en la industria (AnyDesk, RustDesk y Microsoft)

- **AnyDesk y RustDesk (modo instalado como servicio):**
  - El receptor/UI del usuario se ejecuta en la sesión interactiva sin privilegios permanentes.
  - Un **Servicio de Windows instalado** se ejecuta en **Sesión 0** bajo `NT AUTHORITY\SYSTEM`.
  - Para interactuar con la sesión interactiva activa (`WTSGetActiveConsoleSessionId`), el servicio lanza un componente auxiliar acotado en dicha sesión (`WTSQueryUserToken` / `DuplicateTokenEx` + `CreateProcessAsUser`) o mantiene un hilo dedicado **sin ventanas** con token `SYSTEM` que invoca `OpenInputDesktop` + `SetThreadDesktop` antes de `SendInput`, logrando inyectar entrada legítima tanto en `WinSta0\Default` como en `WinSta0\Winlogon` (UAC) sin desactivar ni eludir UAC.
  - *Nota de licencia:* RustDesk utiliza licencia AGPLv3; AndroidRemote **no copia** código de RustDesk y utiliza únicamente diseño limpio propio sobre APIs documentadas Win32.
- **UIAccess (`<requestedExecutionLevel uiAccess="true" />`):**
  - Requiere obligatoriamente: (1) firma Authenticode con certificado de confianza en el almacén raíz, (2) ubicación protegida (`C:\Program Files\...` o `C:\Windows\System32`). Un ejecutable portable sin firma **no puede** obtener `uiAccess=true`.
  - Aunque `uiAccess=true` resuelve UIPI para ventanas elevadas en `Default`, **NO concede acceso al Escritorio Seguro UAC** bajo la política estándar segura de Windows 11 (`EnableUIADesktopToggle = 0`).

---

## 3. Rutas HID nativas (sin receptor Windows)

A diferencia de `SendInput` (inyección en espacio de usuario afectada por UIPI y cambio de escritorio), los dispositivos HID nativos inyectan reportes a través de los controladores HID del kernel (`hidusb.sys` / `bthhid` → `kbdhid.sys` / `mouhid.sys` → hilo Raw Input `RIT` de `win32k`), **por debajo** del cambio entre `Default` y `Winlogon`:

1. **Bluetooth HID de AndroidRemote (ya implementado en D.4.6.4 / D.5.1.2.1):**
   - Windows trata el teléfono emparejado como teclado/ratón físico Bluetooth HID.
   - Se espera control funcional en el Escritorio Seguro UAC sin receptor Windows (pendiente de prueba física segura pulsando primero **No / Cancelar**).
2. **Puente Hardware ESP32-S3 USB HID (Fase D.5.2 futura):**
   - Se enumera como teclado y ratón USB HID físico real mediante `hidusb.sys`.
   - Máxima compatibilidad esperada: Escritorio Seguro UAC, pantalla de bloqueo, inicio de sesión e incluso BIOS/BitLocker, sin servicio Windows ni root en Android.
3. **Android con root USB HID Gadget (futuro opcional):**
   - Misma ruta `hidusb.sys` en Windows, pero incompatible con Poco F5 stock sin root.

---

## 4. Arquitectura multitransporte compartida

- **Wi-Fi TCP y USB Tethering TCP** comparten el mismo pipeline (`TcpRemoteServer` → `BrokerFallbackInputAdapter` → `InputRecoveryCoordinator`).
- El transporte entrante **nunca** decide ni eleva privilegios en Windows; toda autorización pertenece exclusivamente al componente de seguridad local en Windows.
- **Bluetooth HID** y **ESP32-S3** operan de forma nativa sin receptor Windows.

---

## 5. Prueba de concepto segura en D.5.1.2.2

Sin instalar automáticamente ningún servicio ni debilitar políticas UAC:
- Se implementó `WindowsDesktopContextHelper.cs` en `AndroidRemote.InputCore\Input\` (clasificación `Default` / `Winlogon` / `Screen-saver`, evaluación honesta de capacidades según privilegio real y helper `TryExecuteOnActiveInputDesktop` para el futuro servicio instalado en `Program Files`).
- Se añadió la tarjeta compacta **"Control avanzado de Windows"** en la página de Configuración del receptor experimental mostrando el estado real (`Control estándar`, `Aplicaciones elevadas disponibles`, `Escritorio seguro compatible` o `Escritorio seguro no disponible`) y explicación clara al usuario.
- Se verificó con pruebas unitarias automatizadas y regresión completa Android + Windows.
