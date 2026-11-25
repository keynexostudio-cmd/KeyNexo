# Arquitectura — AndroidRemote

## Organización Permanente del Proyecto
```text
AndroidRemote\
├── Actual\                     # Versión estable aprobada y validada físicamente
│   ├── Android\AndroidRemote.apk        (Fase D.2.6.4)
│   └── Windows\AndroidRemote.Receiver.exe + entorno completo (Fase D.2.6.2)
├── Pruebas\                    # Reservado exclusivamente para futuras candidatas
│   ├── Android\
│   └── Windows\
├── Respaldo\                   # Material verificado de reversión y manifiestos SHA-256
├── Documentacion\              # Documentación autoritativa del proyecto
├── Iniciar-AndroidRemote.bat   # Lanzador permanente (solo Actual\Windows, privilegios estándar)
├── app\                        # Proyecto fuente Android (Kotlin / Jetpack Compose / Gradle)
└── windows-receiver\           # Solución fuente Windows (.NET 10 / WinForms)
```

## Componentes del Sistema
1. **Aplicación Android (`app/`):** Cliente Kotlin/Jetpack Compose con servicio en primer plano (`RemoteConnectionService`), almacén cifrado (`TrustedReceiverStore` + `AndroidKeyStore`), descubrimiento UDP (`LanPcDiscovery`), transporte TCP sobre TLS 1.2/1.3 (`WifiTcpTransport`) y controlador determinístico de gestos (`TrackpadTapGestureController`, Fase D.2.6.4):
   - **Modo A (`DOUBLE_TAP_HOLD`):** Doble toque sostenido (`260 ms` en segundo toque) con ventana de protección configurable (`150–600 ms`, predeterminado `380 ms`).
   - **Modo B (`SINGLE_TOUCH_HOLD`):** Clic inmediato con `0 ms` de espera intencional tras `ACTION_UP`, doble clic nativo de Windows y arrastre persistente por toque estacionario (`250–1500 ms`, predeterminado `380 ms`), con guarda de colisión de `520 ms`, cancelación por movimiento (`> 8 dp`) y política segura de toques de duración intermedia.
   - *Limitación conocida de protección de gestos:* En Modo B, la latencia física real depende del digitalizador táctil y del enlace Wi-Fi; en Modo A, el clic simple siempre espera la duración configurada en el intervalo de protección para distinguir un doble toque sostenido sin disparar un clic previo.
2. **Receptor Windows (`windows-receiver/AndroidRemote.Receiver`):** Aplicación WinForms `.NET 10` con **privilegios estándar (Medium IL)**. Gestiona TLS 1.2/1.3, J-PAKE (3 dígitos), ECDSA P-256, SPKI pinning, exclusividad de sesión, validación de entrada, protección anti-replay, recuperación de entrada (`InputRecoveryCoordinator`), renderizado aislado en `Bitmap` privado (Fase D.2.6.2), instancia única y bandeja del sistema.
3. **Núcleo de Entrada (`windows-receiver/AndroidRemote.InputCore`):** Abstracción Win32 (`SendInput`), recuperación acotada de botones/teclas retenidas y protocolo IPC.
4. **Broker Elevado (`windows-receiver/AndroidRemote.InputBroker` — aislado, NO activado hasta Fase D.3):** Proceso acotado sin listeners de red, comunicado por Named Pipe local con ACL de denegación a `NetworkSid` (`S-1-5-2`), autenticación mutua HMAC efímera y verificación de identidad de proceso cliente.

## Arquitectura de Seguridad (Inalterable)
- Cifrado TLS 1.2/1.3 obligatorio, emparejamiento inicial J-PAKE de 3 dígitos con aprobación explícita en Windows, SPKI pinning, identidad en AndroidKeyStore, autenticación reto-respuesta ECDSA, revocación de dispositivos, exclusividad de cliente, aislamiento de sesión y comportamiento *fail-closed*.
- Separación estricta entre receptor de red (siempre Medium IL) y futuro broker elevado (Fase D.3).
- Ninguna preferencia gráfica (`receiver-ui-prefs.json`) puede otorgar ni activar privilegios elevados.

## Diseño Aprobado para Futura Fase D.3 (Control Elevado Automático — NO Implementado)
- **Eliminado definitivamente:** selectores de duración (`15/30/60/120 min`), cuentas regresivas, expiración artificial, renovaciones periódicas y activación/desactivación manual rutinaria.
- **Requisitos obligatorios:** aprovisionamiento administrativo explícito inicial, instalación protegida en `C:\Program Files\AndroidRemote\`, política persistente protegida por administrador (`%ProgramData%\AndroidRemote\elevated-policy.json`), gestión automática de entrada elevada, arranque y recuperación segura del broker, autenticación mutua IPC, autorización independiente por dispositivo, aislamiento estricto de procesos y sesiones, revocación, desactivación administrativa de emergencia y comportamiento *fail-closed*.
- **Límites documentados de Windows:** El broker no expondrá ejecución arbitraria de comandos, operaciones de archivo sin restricción ni servicios de red. No se debilitará UAC ni se intentará controlar el escritorio seguro (UAC Secure Desktop), la pantalla de bloqueo ni la pantalla de inicio de sesión de Windows por métodos no soportados.
