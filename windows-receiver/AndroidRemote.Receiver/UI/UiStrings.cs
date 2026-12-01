using System.Globalization;

namespace AndroidRemote.Receiver.UI;

public enum UiLanguage
{
    Spanish,
    English
}

public static class UiStrings
{
    public static UiLanguage GetDefaultLanguage()
    {
        return CultureInfo.CurrentUICulture.TwoLetterISOLanguageName.Equals("en", StringComparison.OrdinalIgnoreCase)
            ? UiLanguage.English
            : UiLanguage.Spanish;
    }

    public static string WindowTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "AndroidRemote — Receptor Windows"
        : "AndroidRemote — Windows Receiver";

    public static string Subtitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Control remoto Wi-Fi accesible para ratón y teclado"
        : "Accessible Wi-Fi remote mouse and keyboard receiver";

    public static string LanguageToggleText(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "EN"
        : "ES";

    public static string StatusSectionTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Estado del receptor"
        : "Receiver status";

    public static string ActionsSectionTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Controles rápidos"
        : "Quick controls";

    public static string DiagnosticsSectionTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Registro de diagnóstico reciente"
        : "Recent diagnostics log";

    public static string LabelReceiverState(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Servidor:"
        : "Server:";

    public static string LabelConnectionState(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Conexión:"
        : "Connection:";

    public static string LabelPorts(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Puertos:"
        : "Ports:";

    public static string LabelLocalIps(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "IP local del PC:"
        : "PC local IP:";

    public static string LabelDeviceIp(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "IP del dispositivo:"
        : "Device IP:";

    public static string LabelDeviceName(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Dispositivo:"
        : "Device:";

    public static string LabelDuration(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Duración:"
        : "Duration:";

    public static string StateRunning(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "En ejecución"
        : "Running";

    public static string StateStopped(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Detenido"
        : "Stopped";

    public static string ConnectionConnected(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Conectado"
        : "Connected";

    public static string ConnectionWaiting(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Esperando conexión"
        : "Waiting for connection";

    public static string ConnectionInactive(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Sin servicio"
        : "Inactive";

    public static string ButtonStart(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Iniciar servidor"
        : "Start server";

    public static string ButtonStop(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Detener servidor"
        : "Stop server";

    public static string ButtonDisconnect(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Desconectar dispositivo"
        : "Disconnect device";

    public static string ButtonMinimizeTray(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Minimizar a bandeja"
        : "Minimize to tray";

    public static string TrayMenuSettings(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Configuración"
        : "Settings";

    public static string TrayMenuExit(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Salir"
        : "Exit";

    public static string SecuritySectionTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Seguridad y vinculación (TLS)"
        : "Security & pairing (TLS)";

    public static string ButtonPairNewDevice(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Vincular nuevo dispositivo"
        : "Pair new device";

    public static string ButtonNewCode(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Nuevo código"
        : "New code";

    public static string ButtonCancelPairing(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Cancelar"
        : "Cancel";

    public static string ButtonAuthorize(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Autorizar"
        : "Authorize";

    public static string ButtonReject(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Rechazar"
        : "Reject";

    public static string ButtonRevoke(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Revocar"
        : "Revoke";

    public static string PairingHintInactive(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "La vinculación está desactivada por defecto. Pulsa 'Vincular nuevo dispositivo' para generar un código temporal de 3 dígitos."
        : "Pairing is disabled by default. Click 'Pair new device' to generate a temporary 3-digit code.";

    public static string PairingCountdown(UiLanguage lang, int seconds, int attemptsRem) => lang == UiLanguage.Spanish
        ? $"Código válido por {seconds} s  •  Intentos restantes: {attemptsRem}"
        : $"Code valid for {seconds} s  •  Attempts remaining: {attemptsRem}";

    public static string PairingApprovalPrompt(UiLanguage lang, string deviceName) => lang == UiLanguage.Spanish
        ? $"Solicitud verificada de \"{deviceName}\". ¿Autorizar este teléfono?"
        : $"Verified request from \"{deviceName}\". Authorize this phone?";

    public static string PairingCommittedMsg(UiLanguage lang, string deviceName) => lang == UiLanguage.Spanish
        ? $"Dispositivo \"{deviceName}\" autorizado correctamente."
        : $"Device \"{deviceName}\" authorized successfully.";

    public static string PairingExpiredMsg(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "El código de vinculación expiró."
        : "The pairing code expired.";

    public static string PairingExhaustedMsg(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Código invalidado por límite de intentos fallidos."
        : "Code invalidated after maximum failed attempts.";

    public static string AuthorizedDevicesTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Dispositivos autorizados:"
        : "Authorized devices:";

    public static string NoAuthorizedDevices(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Ningún dispositivo autorizado todavía."
        : "No authorized devices yet.";

    public static string RevokeConfirmTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Revocar autorización"
        : "Revoke authorization";

    public static string RevokeConfirmBody(UiLanguage lang, string deviceName) => lang == UiLanguage.Spanish
        ? $"¿Revocar la autorización de \"{deviceName}\"? Si está conectado se cerrará su sesión y deberá vincularse de nuevo."
        : $"Revoke authorization for \"{deviceName}\"? Any active session will be closed and pairing will be required again.";

    public static string FooterNote(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Al cerrar (X) o minimizar, el receptor sigue activo en la bandeja del sistema. Un clic izquierdo en el icono de la bandeja abre el menú."
        : "Closing (X) or minimizing keeps the receiver running in the system tray. A single left-click on the tray icon opens the menu.";

    public static string TrayTooltip(UiLanguage lang, bool isRunning, bool isConnected, string? connectedIp)
    {
        string text;
        if (!isRunning)
        {
            text = lang == UiLanguage.Spanish
                ? "AndroidRemote — Detenido"
                : "AndroidRemote — Stopped";
        }
        else if (isConnected && !string.IsNullOrWhiteSpace(connectedIp))
        {
            text = lang == UiLanguage.Spanish
                ? $"AndroidRemote — Conectado ({connectedIp})"
                : $"AndroidRemote — Connected ({connectedIp})";
        }
        else
        {
            text = lang == UiLanguage.Spanish
                ? "AndroidRemote — Esperando conexión"
                : "AndroidRemote — Waiting for connection";
        }

        // WinForms NotifyIcon.Text is strictly limited to 63 characters.
        return text.Length > 63 ? text[..63] : text;
    }

    public static string ElevatedSectionTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Control de aplicaciones elevadas"
        : "Elevated application control";

    public static string ElevatedStatusLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Autorización:"
        : "Authorization:";

    public static string ElevatedBackendLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Motor de entrada:"
        : "Input backend:";

    public static string ElevatedDurationLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Duración:"
        : "Duration:";

    public static string ElevatedRemainingLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Tiempo restante:"
        : "Remaining time:";

    public static string ElevatedStatusDisabled(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Desactivado (predeterminado)"
        : "Disabled (default)";

    public static string ElevatedStatusActive(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Activo temporalmente"
        : "Temporarily active";

    public static string ElevatedBackendStandard(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Estándar (Medium)"
        : "Standard (Medium)";

    public static string ElevatedBackendBroker(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Broker elevado (High)"
        : "Elevated broker (High)";

    public static string ButtonActivateElevated(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Activar control elevado"
        : "Activate elevated control";

    public static string ButtonDeactivateElevated(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Desactivar"
        : "Deactivate";

    public static string ElevatedLimitationsNote(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Solo controla aplicaciones elevadas en el escritorio normal. Por seguridad de Windows no controla diálogos UAC (Secure Desktop) ni la pantalla de bloqueo. La activación en producción requiere instalación protegida en Program Files (Fase D.3)."
        : "Only controls elevated apps on the normal desktop. By Windows security design it cannot control UAC Secure Desktop dialogs or the lock screen. Production activation requires protected installation in Program Files (Phase D.3).";

    public static string ElevatedBlockedNotice(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Activación deshabilitada en esta fase: requiere instalación protegida en Program Files (Fase D.3)."
        : "Activation disabled in this phase: requires protected installation in Program Files (Phase D.3).";

    // Phase D.2.4 — Sidebar navigation & pages
    public static string NavGeneral(UiLanguage lang) => lang == UiLanguage.Spanish ? "General" : "General";
    public static string NavSecurity(UiLanguage lang) => lang == UiLanguage.Spanish ? "Seguridad" : "Security";
    public static string NavPermissions(UiLanguage lang) => lang == UiLanguage.Spanish ? "Permisos" : "Permissions";
    public static string NavSettings(UiLanguage lang) => lang == UiLanguage.Spanish ? "Ajustes" : "Settings";
    public static string NavDiagnostics(UiLanguage lang) => lang == UiLanguage.Spanish ? "Diagnóstico" : "Diagnostics";

    public static string PairingPendingAlertBadge(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "● Solicitud de vinculación pendiente"
        : "● Pending pairing request";

    public static string SecurityTlsStatusLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Transporte seguro:"
        : "Secure transport:";

    public static string SecurityTlsActiveValue(UiLanguage lang, string? fpShort) => lang == UiLanguage.Spanish
        ? $"TLS 1.2/1.3 activo (SPKI {fpShort ?? "—"})"
        : $"TLS 1.2/1.3 active (SPKI {fpShort ?? "—"})";

    public static string SettingsLanguageTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Idioma de la interfaz"
        : "Interface language";

    public static string SettingsLanguageDesc(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "El cambio se aplica inmediatamente a la ventana y al menú de la bandeja del sistema."
        : "Changes apply immediately to this window and the system tray menu.";

    public static string SettingsStartupTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Inicio con Windows (Opcional)"
        : "Windows startup (Optional)";

    public static string SettingsStartWithWindows(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Iniciar AndroidRemote Receiver al iniciar sesión en Windows"
        : "Start AndroidRemote Receiver when I sign in to Windows";

    public static string SettingsStartMinimized(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Iniciar minimizado en la bandeja del sistema"
        : "Start minimized in the system tray";

    public static string SettingsStartupHint(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Usa el registro estándar del usuario actual (HKCU\\...\\Run), sin derechos de administrador y totalmente controlable desde aquí o el Administrador de tareas."
        : "Uses the standard current-user Windows Startup entry (HKCU\\...\\Run), requiring no administrator rights and fully controllable here or in Task Manager.";

    public static string DiagSummaryTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Resumen en tiempo real"
        : "Real-time runtime summary";

    public static string DiagTcpLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Servidor TCP:" : "TCP server:";
    public static string DiagUdpLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Descubrimiento UDP:" : "UDP discovery:";
    public static string DiagTlsLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Conexión TLS:" : "TLS connection:";
    public static string DiagRecoveryLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Recuperación de entrada:" : "Input recovery:";

    public static string DiagRecoveryValue(UiLanguage lang, int pendingMouse, int pendingKey, int recovered) =>
        lang == UiLanguage.Spanish
            ? (pendingMouse + pendingKey == 0
                ? $"Sin pendientes (recuperadas: {recovered})"
                : $"Pendientes: {pendingMouse} ratón, {pendingKey} teclado (recuperadas: {recovered})")
            : (pendingMouse + pendingKey == 0
                ? $"No pending releases (recovered: {recovered})"
                : $"Pending: {pendingMouse} mouse, {pendingKey} keyboard (recovered: {recovered})");

    // Phase D.2.6 — Fluent modernization, Themes, Permissions 6-mode selector & Visual States
    public static string SettingsAppearanceTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Apariencia y tema"
        : "Appearance & theme";

    public static string SettingsAppearanceDesc(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Elige el tema visual de la ventana. Se aplica al instante sin interrumpir la conexión."
        : "Choose the visual theme of the window. Applies immediately without interrupting your connection.";

    public static string ThemeDark(UiLanguage lang) => lang == UiLanguage.Spanish ? "Oscuro" : "Dark";
    public static string ThemeLight(UiLanguage lang) => lang == UiLanguage.Spanish ? "Claro" : "Light";
    public static string ThemeSystem(UiLanguage lang) => lang == UiLanguage.Spanish ? "Sistema" : "System";

    public static string ElevatedModeLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Modo de autorización:"
        : "Authorization mode:";

    public static string ElevatedMode15m(UiLanguage lang) => lang == UiLanguage.Spanish ? "15 minutos" : "15 minutes";
    public static string ElevatedMode30m(UiLanguage lang) => lang == UiLanguage.Spanish ? "30 minutos" : "30 minutes";
    public static string ElevatedMode60m(UiLanguage lang) => lang == UiLanguage.Spanish ? "60 minutos" : "60 minutes";
    public static string ElevatedMode120m(UiLanguage lang) => lang == UiLanguage.Spanish ? "120 minutos" : "120 minutes";
    public static string ElevatedModeSession(UiLanguage lang) => lang == UiLanguage.Spanish ? "Hasta cerrar el receptor" : "Until the receiver closes";
    public static string ElevatedModePermanent(UiLanguage lang) => lang == UiLanguage.Spanish ? "Siempre activo" : "Always active";

    public static string ElevatedStartupPrefLabel(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Activar control elevado al iniciar el receptor (disponible en Fase D.3)"
        : "Activate elevated control when the receiver starts (available in Phase D.3)";

    public static string ElevatedModeUnavailableNotice(UiLanguage lang, string modeKey)
    {
        if (modeKey == "permanent")
        {
            return lang == UiLanguage.Spanish
                ? "El modo «Siempre activo» requiere aprobación explícita de administrador e instalación protegida en Program Files (Fase D.3). Actualmente no está disponible en producción."
                : "The \"Always active\" mode requires explicit administrator approval and protected installation in Program Files (Phase D.3). Currently unavailable in production.";
        }
        if (modeKey == "session")
        {
            return lang == UiLanguage.Spanish
                ? "El modo «Hasta cerrar el receptor» requiere el broker elevado protegido de la Fase D.3. Actualmente no está disponible en producción."
                : "The \"Until the receiver closes\" mode requires the protected elevated broker from Phase D.3. Currently unavailable in production.";
        }
        return ElevatedBlockedNotice(lang);
    }

    public static string ElevatedStatePillRestricted(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Restringido (Fase D.3)"
        : "Unavailable (Phase D.3)";

    public static string ElevatedStatePillActive(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Control elevado activo"
        : "Elevated control active";

    public static string ElevatedStatePillExpiring(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Autorización por expirar"
        : "Authorization expiring";

    public static string ElevatedStatePillRecovering(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Recuperación en curso"
        : "Recovery in progress";

    public static string ElevatedStatePillStandard(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Entrada estándar"
        : "Standard input";

    public static string ElevatedStatePillDisabled(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Desactivado"
        : "Disabled";

    // Phase D.2.6.2 — Build Identity on Diagnostics page
    public static string DiagBuildIdentityTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Identidad de compilación"
        : "Build identity";

    public static string DiagAppVersionLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Versión:" : "Version:";
    public static string DiagPhaseLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Fase:" : "Phase:";
    public static string DiagBuildIdLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Compilación:" : "Build ID:";
    public static string DiagBuildDateLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Fecha:" : "Build date:";
    public static string DiagExePathLabel(UiLanguage lang) => lang == UiLanguage.Spanish ? "Ejecutable:" : "Executable:";

    // Phase D.5.1.1 — Windows Internet Priority Policy (Checkpoint D)
    public static string SettingsUsbRouteTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Prioridad de internet con cable USB (Opcional)"
        : "USB Internet route priority (Optional)";

    public static string SettingsUsbRouteDesc(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Prefiere tu Wi-Fi/Ethernet del hogar para internet y deja el anclaje USB como respaldo secundario, manteniendo el control de AndroidRemote por USB. Solo modifica métricas IPv4 tras tu aprobación UAC; nunca toca VPN ni Firewall."
        : "Prefers your home Wi-Fi/Ethernet for Internet while keeping USB tethering as secondary fallback and AndroidRemote control over USB. Adjusts only IPv4 metrics after UAC approval; never touches VPN or Firewall.";

    public static string SettingsUsbRouteApplyBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Preferir Wi-Fi del hogar (USB como respaldo)"
        : "Prefer home Wi-Fi (USB as backup)";

    public static string SettingsUsbRouteRestoreBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Restaurar métricas anteriores"
        : "Restore previous metrics";

    // Phase D.5.1.2.2 — Advanced Windows Control (UAC / Secure Desktop status)
    public static string SettingsAdvancedControlTitle(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Control avanzado de Windows (UAC / Escritorio seguro)"
        : "Advanced Windows control (UAC / Secure desktop)";

    public static string SettingsAdvancedControlDesc(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Muestra la capacidad real del receptor actual. El Escritorio Seguro de UAC (Winlogon) requiere un servicio instalado bajo SYSTEM en Program Files o un dispositivo HID nativo (Bluetooth HID / futuro ESP32-S3). Nunca aprueba UAC automáticamente."
        : "Shows the actual capability of this receiver. Windows UAC Secure Desktop (Winlogon) requires an installed SYSTEM service in Program Files or a native HID device (Bluetooth HID / future ESP32-S3). Never auto-approves UAC.";

    public static string SettingsAdvancedControlRefreshBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Actualizar estado"
        : "Refresh status";

    // Phase D.5.2.3 Stage A & B — ESP32-S3 Serial Discovery & Experimental HID Mouse Movement
    public static string DiagEsp32Title(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Puente USB HID ESP32-S3 (diagnóstico y movimiento experimental)"
        : "ESP32-S3 USB HID bridge (diagnostic & experimental movement)";

    public static string DiagEsp32Desc(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Predeterminado: movimiento Estándar de Windows. Opcionalmente puedes activar movimiento de cursor por ESP32-S3 HID (los botones, scroll, teclado y modificadores Ctrl/Shift/Alt/Win se mantienen en Estándar). Si el puerto falla, vuelve automáticamente a Estándar."
        : "Default: Standard Windows mouse movement. Optionally enable ESP32-S3 HID cursor movement (buttons, scroll, keyboard and latched Ctrl/Shift/Alt/Win remain on Standard). Falls back immediately to Standard on serial failure.";

    public static string DiagEsp32IdleStatus(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Diagnóstico inactivo — pulsa el botón para descubrir puertos CH343 (VID 1A86 / PID 55D3)."
        : "Diagnostic idle — click the button to discover CH343 ports (VID 1A86 / PID 55D3).";

    public static string DiagEsp32ProbeBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Diagnosticar ESP32-S3 (solo lectura)"
        : "Probe ESP32-S3 (read-only)";

    public static string DiagEsp32Probing(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Sondeando puertos CH343 activos (PING / STATUS)..."
        : "Probing active CH343 ports (PING / STATUS)...";

    public static string DiagEsp32EnableMoveBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Activar movimiento HID ESP32-S3"
        : "Enable ESP32-S3 HID movement";

    public static string DiagEsp32ReturnStandardBtn(UiLanguage lang) => lang == UiLanguage.Spanish
        ? "Volver a Estándar"
        : "Return to Standard";

    public static string DiagEsp32MoveModeLabel(UiLanguage lang, string stateText) => lang == UiLanguage.Spanish
        ? $"Modo de movimiento: {stateText}"
        : $"Movement mode: {stateText}";
}
