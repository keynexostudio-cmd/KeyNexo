# Arquitectura — AndroidRemote

## Organización Permanente y Control de Versiones
- `Actual\`: Versión estable aprobada (`Android` D.2.6.4, `Windows` D.2.6.2).
- `Pruebas\`: Candidata actual en validación (`Android` D.2.5 en `Pruebas\Android\AndroidRemote.apk`).
- `Respaldo\`: Versiones estables anteriores (Android D.2.3, Windows D.2.4), archivos históricos verificados (`Historial-Codigo-Fuente\` y `Diagnostico-Historico\`) y manifiestos SHA-256.
- `Documentacion\`: Documentación autoritativa (7 archivos).
- `.git\`: Repositorio Git exclusivamente local (`main` con etiqueta `stable-d2.7`; desarrollo en `feature/d2.5-auto-reconnect`; cero remotos).

## Arquitectura de Reconexión Automática Segura (Fase D.2.5 — Candidata en Pruebas)
- **Separación de intención de desconexión:** `RemoteTransport.disconnect(isUserInitiated)` distingue la desconexión manual del usuario (`isUserInitiated = true`, suprime reconexión automática hasta pulsar *Conectar*) del cierre del servicio por el sistema (`onDestroy`, `isUserInitiated = false`) o el cierre ordenado/inesperado del receptor Windows (`BYE` / EOF / timeout).
- **Supervisor único con generación monotónica (`AutoReconnectCoordinator` + `ConnectionViewModel`):**
  - Backoff exponencial acotado (`2s, 4s, 8s, 15s, 30s`) con jitter acotado (`±10%`); continúa indefinidamente para fallos transitorios mientras la intención siga activa y reinicia a `2s` al autenticar con éxito.
  - Suspensión automática sin Wi-Fi mediante `ConnectivityManager.NetworkCallback` (`Esperando conexión Wi-Fi…`) y reanudación inmediata al recuperarse la conectividad local.
  - Redescubrimiento UDP por `receiverId` tratado como **no confiable**: nunca actualiza la IP guardada ni establece confianza hasta completar TLS 1.2/1.3 con SPKI pinning exacto y autenticación reto-respuesta ECDSA P-256.
  - **Fail-closed en seguridad:** `CERT_PIN_MISMATCH`, `IDENTITY_MISMATCH`, `DEVICE_REVOKED`, `INVALID_AUTH` y `MISSING_TRUST` detienen inmediatamente la reconexión sin reemplazar confianza ni iniciar emparejamiento silencioso.
  - **Exclusividad (`SERVER_BUSY`):** Nunca desplaza al cliente activo; política acotada de máximo 3 reintentos lentos (`10s / 20s / 30s`) y pausa con estado `PC OCUPADO`.
  - **Recuperación limpia de entrada:** Al desconectar o reconectar se invalidan las sesiones previas (`activeSessionId`), se sellan lotes pendientes de movimiento/scroll, se detiene la inercia y se limpian botones bloqueados/modificadores locales sin restaurar arrastres previos.

## Límites de Seguridad y Hoja de Ruta Futura (Sin cambios)
- TLS 1.2/1.3, J-PAKE 3 dígitos, ECDSA P-256, SPKI pinning, AndroidKeyStore y receptor Windows en Medium IL permanecen intactos.
- Fase D.3 (Control elevado automático sin temporizadores ni renovaciones, con política persistente protegida por administrador), Fase E (Instalador Windows) y Teclado Inteligente Adaptativo permanecen documentados y sin implementar.
