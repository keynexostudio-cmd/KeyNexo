# AndroidRemote — Fase D.5.1.2 (Checkpoint A): Diagnóstico de Causa Raíz de Modificadores Ctrl y Shift

## 1. Problema reportado

Al activar **Ctrl** o **Shift** en AndroidRemote y combinarlos con clics de ratón (toque en el trackpad o botón izquierdo dedicado) para seleccionar múltiples archivos no contiguos (`Ctrl + clic`) o rangos (`Shift + clic`) en el Explorador de Windows, Windows recibía clics simples sin modificador.

## 2. Causas raíz verificadas en el código fuente

### Causa raíz #1 — Estado de modificadores aislado en la UI de Android (`RemoteKeyboardPanel.kt`)
- `ctrlArmed`, `altArmed`, `winArmed` y `shiftState` (`OFF` / `ONE_SHOT` / `LOCKED`) vivían exclusivamente como estado local de Compose dentro de `RemoteKeyboardPanel.kt`.
- Al activar `Ctrl` o `Shift`, **no se enviaba ningún evento `KEY_DOWN` al transporte**. El estado solo se leía cuando posteriormente se pulsaba una tecla del teclado (`dispatchVirtualKey` / `dispatchCharacter`), emitiendo un atajo atómico `KEY|<tecla>|<máscara>`.
- En consecuencia, al pulsar el trackpad o el botón izquierdo del ratón con `Ctrl` o `Shift` activos en pantalla, Windows desconocía por completo que el modificador estuviera pulsado.

### Causa raíz #2 — Ausencia de comando de estado de modificadores mantenidos en el protocolo TCP y receptor Windows
- `RemoteTransport.kt` carecía de un método `setHeldModifiers(modifierMask: Int)`.
- `TcpRemoteServer.cs` solo admitía `KEY|<keyCode>|<modMask>` (que `WindowsKeyboardInjector.TryBuildVirtualKeySteps` traduce siempre como secuencia atómica `Mod DOWN -> Key DOWN -> Key UP -> Mod UP`), sin comando `MOD|<mask>` para mantener `VK_CONTROL` o `VK_SHIFT` pulsados a través de múltiples clics de ratón.
- `InputRecoveryCoordinator.cs` rastreaba botones de ratón mantenidos y recuperaciones pendientes de teclas, pero no mantenía un estado persistente de modificadores físicos mantenidos por sesión para liberar automáticamente `KEY_UP` al desconectar.

### Causa raíz #3 — Reportes HID de teclado en Bluetooth (`HidInputStateManager.kt` y `BluetoothHidTransport.kt`)
- `HidInputStateManager.enqueueKeyStrokes()` siempre enviaba el reporte de tecla seguido inmediatamente por `NEUTRAL_KEYBOARD_REPORT` (`0x00`), sin conservar un estado de modificadores mantenidos (`heldModifierMask`) en el Report ID de teclado (`REPORT_ID_KEYBOARD = 2`).
- Tampoco existía un método para emitir un reporte HID de modificador solo (`[hidModByte, 0, 0, 0, 0, 0, 0, 0]`) al activar `Ctrl`/`Shift`, ni para restaurar `heldModifierMask` tras liberar una tecla mientras el modificador sigue activo.

## 3. Plan de corrección mínimo y reversible

- **Checkpoint B (Modelo unificado de estado de modificadores en Android):**
  - Crear `ModifierStateModel.kt` (modelo lógico determinista: `RELEASED`, `HELD`, `LATCHED`, `RESET` al desconectar, soporte simultáneo `Ctrl + Shift`).
  - Añadir `setHeldModifiers(modifierMask: Int)` a `RemoteTransport`, `ActiveTransportRouter` (con liberación automática al cambiar de canal), `WifiTcpTransport` (`MOD|<mask>` en la misma cola FIFO que `MOVE`/`BTN`/`KEY`) y `ConnectionViewModel`.
  - Conectar `RemoteKeyboardPanel.kt` para sincronizar el estado real de `Ctrl` y `Shift` (`ONE_SHOT`) con el transporte sin alterar las interacciones táctiles de una mano ni limpiar modificadores al usar el trackpad/ratón.
- **Checkpoint C (Correcciones específicas de transporte en Windows Receiver y Bluetooth HID):**
  - **Windows Receiver (`TcpRemoteServer.cs`, `BrokerFallbackInputAdapter.cs`, `InputRecoveryCoordinator.cs`, `WindowsKeyboardInjector.cs`):** implementar comando `MOD|<mask>` con cálculo diferencial exacto (`KEY_DOWN` solo para bits nuevos, `KEY_UP` solo para bits liberados), coordinación con `SendVirtualKey` para no duplicar `DOWN`/`UP` ni liberar modificadores mantenidos prematuramente, y liberación automática garantizada en `EndSession` al desconectar.
  - **Bluetooth HID (`HidInputStateManager.kt`, `BluetoothHidTransport.kt`):** implementar `setHeldModifiers(modifierMask)` usando el Report ID de teclado (`REPORT_ID_KEYBOARD`) con bits HID estándar (`Left Ctrl = 0x01`, `Left Shift = 0x02`, `Left Alt = 0x04`, `Left GUI = 0x08`), sin que los reportes de ratón (`REPORT_ID_MOUSE`) limpien los modificadores de teclado, y limpieza segura al desconectar.
- **Checkpoint D (Pruebas completas y artefactos experimentales D.5.1.2):**
  - Ejecutar la matriz completa de pruebas automatizadas Android + Windows y generar `Pruebas\Android\AndroidRemote-D5.1.2-CtrlShiftFix.apk` y `Pruebas\Windows\AndroidRemote-D5.1.2-Receiver\`.
