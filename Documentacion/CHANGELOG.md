# Registro de Cambios — AndroidRemote

## Fase D.2.7 (Consolidación de Versión Estable — 2026-11-25)
- **Promoción estable verificada:**
  - Android Fase D.2.6.4 (20/20 pruebas físicas aprobadas, 7/7 pruebas unitarias) promovido a `Actual\Android\AndroidRemote.apk` (SHA-256 `4EC4FEA4883C42B1197972F740A579C5CFE2874D1FE97B1145333B01978401D3`).
  - Windows Fase D.2.6.2 (6/6 pruebas físicas aprobadas, 103/103 pruebas automatizadas) promovido con entorno completo (9/9 archivos) a `Actual\Windows\`.
- **Verificación de firma criptográfica:** Certificado APK Signature Scheme v2 verificado directamente en el bloque de firma de ambos APKs (coincidencia exacta SHA-256 `A3:2C:38:7E:9F:DD:76:0E:50:E6:0D:D7:0B:73:7D:4F:8C:F9:72:4D:18:99:24:39:AA:B8:BB:92:6B:19:4B:8D`).
- **Verificación de respaldos:** Verificación bit a bit de Windows D.2.4 y Android D.2.3 en `Respaldo\`, creación de `Respaldo\SHA256-MANIFEST-D.2.7.txt` (35 archivos, cero secretos/claves privadas).
- **Lanzador permanente:** Actualizado `Iniciar-AndroidRemote.bat` con rutas relativas, detección automática de `.dotnet` local (`.NET 10`), ejecución exclusiva desde `Actual\Windows\` en privilegios estándar y manejo claro de errores.
- **Auditoría histórica sin eliminaciones:** Auditoría individual por SHA-256 de las 38 carpetas de `backups\`, las 10 carpetas de `staging\`, `diag-c5-2-c8\` y el lanzador obsoleto `windows-receiver\iniciar-receptor.bat`. Sin borrado de archivos.
- **Documentación autoritativa:** Añadidos `BUILD_INSTRUCTIONS.md` y `ROLLBACK_INSTRUCTIONS.md`, y actualizados todos los documentos maestros. Sin cambios en el código fuente ni en la arquitectura de seguridad.

## Fase D.2.6.4 (Estable en `Actual\Android\` — Validada físicamente 20/20)
- Selector de radio mutuamente excluyente en Ajustes del ratón (`Activación del arrastre persistente` / `Persistent drag activation`):
  - **Modo A — Doble toque sostenido (`DOUBLE_TAP_HOLD`):** Preserva el flujo clásico (`260 ms` en segundo toque) con *Intervalo de protección* configurable (`150–600 ms`, paso `10 ms`, predeterminado `380 ms`).
  - **Modo B — Toque sostenido (`SINGLE_TOUCH_HOLD`):** Clic inmediato con `0 ms` de espera intencional tras `ACTION_UP`, doble clic nativo de Windows y arrastre persistente por toque estacionario (`250–1500 ms`, paso `10 ms`, predeterminado `380 ms`).
- Migración retrocompatible (instalaciones existentes → Modo A; nuevas → Modo B), persistencia independiente y botón `Restaurar 380 ms`.
- Política segura para toques intermedios (`0–200 ms` clic rápido, `201–min(hold-1, 350 ms)` toque suave, `>350 ms` hasta `hold-1` cancelación segura), cancelación por movimiento (`> 8 dp`), guarda de colisión de doble clic (`520 ms`) y cancelación generacional por ciclo de vida.
- 7/7 pruebas unitarias determinísticas JUnit aprobadas.

## Fase D.2.6.2 (Estable en `Actual\Windows\` — Validada físicamente 6/6)
- Eliminación completa de `ControlStyles.OptimizedDoubleBuffer` en controles personalizados; renderizado aislado en `Bitmap` privado (`Format32bppPArgb`) con GDI+ puro.
- Eliminación de `BackColor = Color.Transparent` en contenedores internos y envoltura multilínea real en `FluentToggleRow`.
- Identidad de compilación en vivo en **Diagnóstico** y consolidación permanente en `Actual`, `Respaldo`, `Pruebas` y `Documentacion`.

## Fases D.2.6 y D.2.6.1 (Rechazadas en validación física)
- Modernización visual Fluent inicial (D.2.6) e intento intermedio de corrección manteniendo `OptimizedDoubleBuffer` (D.2.6.1); ambos rechazados por artefactos visuales y reemplazados por D.2.6.2.

## Fase D.2.4 (Estable anterior — Preservada en `Respaldo\Windows-D.2.4\`)
- Rediseño con barra lateral de 5 páginas, desplazamiento vertical nativo y persistencia segura de preferencias de interfaz.

## Fases D.2.1 – D.2.3 (Android D.2.3 preservado en `Respaldo\Android\`)
- Recuperación segura de entrada, InputBroker aislado por Named Pipes + HMAC + ACL `NetworkSid`, indicador `INPUT_STATUS_V1` y pruebas de carga a 600 cmd/s.

## Etapas C5.2-C21 / C22 / C22.1
- TLS 1.2/1.3, J-PAKE de 3 dígitos, ECDSA P-256, auto-repetición DELETE, rango de scroll 10%–150%, botones Atrás/Adelante y flechas verticales de scroll.
