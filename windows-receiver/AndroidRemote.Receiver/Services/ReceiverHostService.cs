using System.Text.Json;
using AndroidRemote.InputCore.Input;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Networking;

namespace AndroidRemote.Receiver.Services;

public sealed record ElevatedControlSnapshot(
    bool IsAuthorized,
    ActiveInputBackend CurrentBackend,
    int PreferredDurationMinutes,
    int RemainingSeconds,
    bool IsProtectedInstallReady,
    string? StatusDetailCode);

public sealed record InputRecoveryDiagnosticSnapshot(
    int PendingMouseReleases,
    int PendingKeyReleases,
    int TotalRecoveredReleases,
    bool IsRecoveryWorkerRunning);

public sealed record ReceiverUiPreferences(
    int PreferredElevatedDurationMinutes = 60,
    string? LanguageCode = null,
    string LastSelectedPage = "General",
    int? WindowWidth = null,
    int? WindowHeight = null,
    int? WindowX = null,
    int? WindowY = null,
    string ThemeMode = "dark",
    string PreferredElevatedMode = "60m");

public sealed record ReceiverStatusSnapshot(
    bool IsRunning,
    bool IsClientConnected,
    int TcpPort,
    int UdpDiscoveryPort,
    string? ConnectedIp,
    string? ConnectedDeviceName,
    DateTimeOffset? ConnectedSinceUtc,
    string? LastError,
    IReadOnlyList<string> LocalIps,
    string? SecurityFingerprintShort,
    PairingStatusSnapshot PairingStatus,
    IReadOnlyList<AuthorizedDeviceRecord> AuthorizedDevices,
    ElevatedControlSnapshot ElevatedControl,
    InputRecoveryDiagnosticSnapshot InputRecovery);

/// <summary>
/// Manages the asynchronous lifecycle of TcpRemoteServer (TLS + J-PAKE + ECDSA auth) and
/// UdpDiscoveryResponder independently from the WinForms UI thread.
/// </summary>
public sealed class ReceiverHostService : IDisposable
{
    private readonly SemaphoreSlim _lifecycleLock = new(1, 1);
    private readonly int _tcpPort;
    private readonly int _udpDiscoveryPort;
    private readonly ReceiverLogBuffer _logs;
    private readonly string _receiverId;
    private readonly ReceiverCertificateStore _certificateStore;
    private readonly AuthorizedDeviceStore _authorizedDeviceStore;
    private readonly PairingSessionManager _pairingManager;
    private readonly WindowsInternetPriorityManager _internetPriorityManager;
    private readonly WindowsStartupManager _startupManager;
    private readonly Esp32MouseMovementBackend _esp32MovementBackend;

    private CancellationTokenSource? _cts;
    private TcpRemoteServer? _tcpServer;
    private UdpDiscoveryResponder? _udpResponder;
    private Task? _tcpTask;
    private Task? _udpTask;
    private bool _isRunning;
    private string? _lastError;
    private bool _disposed;
    private readonly string _uiPrefsPath;
    private readonly object _uiPrefsLock = new();
    private ReceiverUiPreferences _uiPrefs = new();
    private string? _lastElevatedDetailCode;

    public ReceiverHostService(
        int tcpPort,
        int udpDiscoveryPort = UdpDiscoveryResponder.DefaultDiscoveryPort,
        string? customStorageDir = null)
    {
        _tcpPort = tcpPort;
        _udpDiscoveryPort = udpDiscoveryPort;
        _logs = new ReceiverLogBuffer(250);
        _receiverId = ReceiverIdentityStore.GetOrCreateReceiverId(_logs.Append);
        _certificateStore = new ReceiverCertificateStore(customStorageDir, _logs.Append);
        _authorizedDeviceStore = new AuthorizedDeviceStore(customStorageDir, _logs.Append);
        _pairingManager = new PairingSessionManager(_logs.Append);
        _internetPriorityManager = new WindowsInternetPriorityManager(customStorageDir, logSink: _logs.Append);
        _startupManager = new WindowsStartupManager(logSink: _logs.Append);
        _esp32MovementBackend = new Esp32MouseMovementBackend(logSink: _logs.Append);

        string prefsBase = string.IsNullOrWhiteSpace(customStorageDir)
            ? Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData) is { Length: > 0 } lad
                    ? lad
                    : AppContext.BaseDirectory,
                "AndroidRemote")
            : customStorageDir!;
        _uiPrefsPath = Path.Combine(prefsBase, "receiver-ui-prefs.json");
        LoadUiPrefs();

        if (!_certificateStore.Initialize())
        {
            _lastError = _certificateStore.LastError;
        }
        else if (_authorizedDeviceStore.IsCorrupted)
        {
            _lastError = _authorizedDeviceStore.LastError;
        }
    }

    public ReceiverLogBuffer Logs => _logs;
    public int TcpPort => _tcpPort;
    public int UdpDiscoveryPort => _udpDiscoveryPort;
    public bool IsRunning => Volatile.Read(ref _isRunning);
    public PairingSessionManager PairingManager => _pairingManager;
    public AuthorizedDeviceStore AuthorizedDevices => _authorizedDeviceStore;
    public ReceiverCertificateStore CertificateStore => _certificateStore;
    public WindowsInternetPriorityManager InternetPriorityManager => _internetPriorityManager;
    public WindowsStartupManager StartupManager => _startupManager;
    public Esp32MouseMovementBackend Esp32MovementBackend => _esp32MovementBackend;

    public PairingStatusSnapshot StartPairing() => _pairingManager.StartNewPairingSession();

    public void CancelPairing() => _pairingManager.CancelPairingSession();

    public bool ApprovePendingPairing() => _pairingManager.ApprovePendingPairing();

    public bool RejectPendingPairing() => _pairingManager.RejectPendingPairing();

    public void SetPairingDurationSeconds(int seconds) => _pairingManager.ConfiguredDurationSeconds = seconds;

    public ReceiverUiPreferences GetUiPreferences()
    {
        lock (_uiPrefsLock) return _uiPrefs;
    }

    public void UpdateUiPreferences(Func<ReceiverUiPreferences, ReceiverUiPreferences> updater)
    {
        ReceiverUiPreferences updated;
        lock (_uiPrefsLock)
        {
            ReceiverUiPreferences candidate = updater(_uiPrefs);
            updated = SanitizeUiPreferences(candidate);
            _uiPrefs = updated;
        }
        SaveUiPrefs(updated);
    }

    public void SetPreferredElevatedDurationMinutes(int minutes)
    {
        int valid = minutes is 15 or 30 or 60 or 120 ? minutes : 60;
        UpdateUiPreferences(p => p with { PreferredElevatedDurationMinutes = valid, PreferredElevatedMode = $"{valid}m" });
    }

    public void SetPreferredElevatedMode(string mode)
    {
        string validMode = mode is "15m" or "30m" or "60m" or "120m" or "session" or "permanent" ? mode : "60m";
        int? mappedMinutes = validMode switch
        {
            "15m" => 15,
            "30m" => 30,
            "60m" => 60,
            "120m" => 120,
            _ => null
        };
        UpdateUiPreferences(p => mappedMinutes.HasValue
            ? p with { PreferredElevatedMode = validMode, PreferredElevatedDurationMinutes = mappedMinutes.Value }
            : p with { PreferredElevatedMode = validMode });
    }

    public void SetThemeMode(string themeCode)
    {
        string valid = themeCode is "dark" or "light" or "system" ? themeCode : "dark";
        UpdateUiPreferences(p => p with { ThemeMode = valid });
    }

    /// <summary>
    /// Valida los requisitos de despliegue protegido antes de habilitar control elevado.
    /// En Fase D.2.3 mantiene desactivada la elevación en producción hasta el despliegue protegido de Fase D.3.
    /// </summary>
    public (bool Accepted, string ReasonCode) RequestActivateElevatedControl()
    {
        string currentExe = Environment.ProcessPath ?? string.Empty;
        DeploymentValidationResult dep = BrokerInstallationValidator.ValidateExecutableDeployment(
            currentExe,
            BrokerInstallationValidator.DefaultProtectedInstallRoot,
            requireAclCheck: true);

        if (!dep.IsValid)
        {
            _lastElevatedDetailCode = "PHASE_D3_PROTECTED_INSTALL_REQUIRED";
            _logs.Append($"[ELEVADO] Activación bloqueada por seguridad ({dep.ReasonCode}): el control elevado requiere instalación protegida en Program Files (Fase D.3).");
            return (false, dep.ReasonCode);
        }

        // Incluso bajo Program Files, la activación en producción permanece deshabilitada hasta Fase D.3
        _lastElevatedDetailCode = "PHASE_D3_ACTIVATION_PENDING";
        _logs.Append("[ELEVADO] Activación en producción reservada para la Fase D.3 tras validación física completa.");
        return (false, "PHASE_D3_ACTIVATION_PENDING");
    }

    public void RevokeElevatedControl()
    {
        _tcpServer?.RevokeElevatedBroker("desactivación manual desde UI");
        _lastElevatedDetailCode = "REVOKED";
    }

    private static ReceiverUiPreferences SanitizeUiPreferences(ReceiverUiPreferences raw)
    {
        int duration = raw.PreferredElevatedDurationMinutes is 15 or 30 or 60 or 120
            ? raw.PreferredElevatedDurationMinutes
            : 60;
        string? lang = raw.LanguageCode is "es" or "en" ? raw.LanguageCode : null;
        string page = raw.LastSelectedPage is "General" or "Security" or "Permissions" or "Settings" or "Diagnostics"
            ? raw.LastSelectedPage
            : "General";
        int? w = raw.WindowWidth is >= 640 and <= 7680 ? raw.WindowWidth : null;
        int? h = raw.WindowHeight is >= 460 and <= 4320 ? raw.WindowHeight : null;
        int? x = raw.WindowX is >= -16000 and <= 16000 ? raw.WindowX : null;
        int? y = raw.WindowY is >= -16000 and <= 16000 ? raw.WindowY : null;
        string theme = raw.ThemeMode is "dark" or "light" or "system" ? raw.ThemeMode : "dark";
        string elevMode = raw.PreferredElevatedMode is "15m" or "30m" or "60m" or "120m" or "session" or "permanent"
            ? raw.PreferredElevatedMode
            : $"{duration}m";
        return new ReceiverUiPreferences(duration, lang, page, w, h, x, y, theme, elevMode);
    }

    private void LoadUiPrefs()
    {
        try
        {
            if (!File.Exists(_uiPrefsPath)) return;
            var prefs = JsonSerializer.Deserialize<ReceiverUiPreferences>(File.ReadAllText(_uiPrefsPath));
            if (prefs is not null)
            {
                lock (_uiPrefsLock) _uiPrefs = SanitizeUiPreferences(prefs);
            }
        }
        catch
        {
        }
    }

    private void SaveUiPrefs(ReceiverUiPreferences prefs)
    {
        try
        {
            string? dir = Path.GetDirectoryName(_uiPrefsPath);
            if (!string.IsNullOrWhiteSpace(dir)) Directory.CreateDirectory(dir);
            string tmp = _uiPrefsPath + ".tmp";
            string json = JsonSerializer.Serialize(prefs, new JsonSerializerOptions { WriteIndented = true });
            File.WriteAllText(tmp, json);
            File.Move(tmp, _uiPrefsPath, overwrite: true);
        }
        catch
        {
        }
    }

    public bool RevokeAuthorizedDevice(string deviceId)
    {
        TcpRemoteServer? server = _tcpServer;
        if (server is not null)
        {
            return server.RevokeDevice(deviceId);
        }
        return _authorizedDeviceStore.RevokeDevice(deviceId);
    }

    public async Task<bool> StartAsync()
    {
        await _lifecycleLock.WaitAsync().ConfigureAwait(false);
        try
        {
            if (_disposed) return false;
            if (_isRunning) return true;

            if (!_certificateStore.IsReady && !_certificateStore.Initialize())
            {
                _lastError = _certificateStore.LastError ?? "No se pudo inicializar el certificado TLS.";
                return false;
            }

            if (_authorizedDeviceStore.IsCorrupted)
            {
                _lastError = _authorizedDeviceStore.LastError ?? "Almacén de dispositivos autorizados dañado.";
                return false;
            }

            _lastError = null;
            var cts = new CancellationTokenSource();
            var tcpServer = new TcpRemoteServer(
                port: _tcpPort,
                certificateStore: _certificateStore,
                authorizedDeviceStore: _authorizedDeviceStore,
                pairingManager: _pairingManager,
                logSink: _logs.Append,
                receiverId: _receiverId,
                esp32MovementRouter: _esp32MovementBackend);
            var udpResponder = new UdpDiscoveryResponder(_tcpPort, _udpDiscoveryPort, _logs.Append, _receiverId);

            _cts = cts;
            _tcpServer = tcpServer;
            _udpResponder = udpResponder;
            Volatile.Write(ref _isRunning, true);

            _tcpTask = Task.Run(async () =>
            {
                try
                {
                    await tcpServer.RunAsync(cts.Token).ConfigureAwait(false);
                }
                catch (OperationCanceledException)
                {
                }
                catch (Exception ex)
                {
                    _lastError = ex.Message;
                    _logs.Append($"[ERROR TCP] {ex.Message}");
                }
                finally
                {
                    Volatile.Write(ref _isRunning, false);
                }
            });

            _udpTask = Task.Run(async () =>
            {
                try
                {
                    await udpResponder.RunAsync(cts.Token).ConfigureAwait(false);
                }
                catch (OperationCanceledException)
                {
                }
                catch (Exception ex)
                {
                    _logs.Append($"[ERROR UDP] {ex.Message}");
                }
            });

            await Task.Delay(120).ConfigureAwait(false);

            if (_tcpTask.IsCompleted && !_tcpServer.IsListening)
            {
                await StopCoreAsync().ConfigureAwait(false);
                return false;
            }

            return true;
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    public async Task StopAsync()
    {
        await _lifecycleLock.WaitAsync().ConfigureAwait(false);
        try
        {
            await StopCoreAsync().ConfigureAwait(false);
        }
        finally
        {
            _lifecycleLock.Release();
        }
    }

    private async Task StopCoreAsync()
    {
        _pairingManager.CancelPairingSession();

        CancellationTokenSource? cts = _cts;
        TcpRemoteServer? tcpServer = _tcpServer;
        Task? tcpTask = _tcpTask;
        Task? udpTask = _udpTask;

        _cts = null;
        _tcpServer = null;
        _udpResponder = null;
        _tcpTask = null;
        _udpTask = null;
        Volatile.Write(ref _isRunning, false);

        if (cts is not null)
        {
            try { cts.Cancel(); } catch { }
        }

        if (tcpServer is not null)
        {
            try { tcpServer.DisconnectActiveClient(); } catch { }
        }

        var tasks = new List<Task>(2);
        if (tcpTask is not null) tasks.Add(tcpTask);
        if (udpTask is not null) tasks.Add(udpTask);

        if (tasks.Count > 0)
        {
            try
            {
                await Task.WhenAny(Task.WhenAll(tasks), Task.Delay(3000)).ConfigureAwait(false);
            }
            catch
            {
            }
        }

        cts?.Dispose();
        _logs.Append("Receptor detenido.");
    }

    public bool DisconnectCurrentClient() => _tcpServer?.DisconnectActiveClient() ?? false;

    public ReceiverStatusSnapshot GetStatusSnapshot()
    {
        TcpRemoteServer? tcpServer = _tcpServer;
        bool running = Volatile.Read(ref _isRunning);
        var client = tcpServer is not null
            ? tcpServer.GetClientSnapshot()
            : (IsConnected: false, IpAddress: (string?)null, DeviceName: (string?)null, ConnectedSinceUtc: (DateTimeOffset?)null);

        string? fpShort = _certificateStore.IsReady && _certificateStore.SpkiSha256Hex.Length >= 12
            ? _certificateStore.SpkiSha256Hex[..12].ToUpperInvariant()
            : null;

        var elevatedRaw = tcpServer is not null
            ? tcpServer.GetElevatedSnapshot()
            : (IsActive: false, RemainingSeconds: 0, Backend: ActiveInputBackend.Standard);
        bool protectedReady = BrokerInstallationValidator.ValidateExecutableDeployment(
            Environment.ProcessPath ?? string.Empty,
            BrokerInstallationValidator.DefaultProtectedInstallRoot,
            requireAclCheck: false).IsValid;

        var elevatedSnapshot = new ElevatedControlSnapshot(
            IsAuthorized: elevatedRaw.IsActive,
            CurrentBackend: elevatedRaw.Backend,
            PreferredDurationMinutes: GetUiPreferences().PreferredElevatedDurationMinutes,
            RemainingSeconds: elevatedRaw.RemainingSeconds,
            IsProtectedInstallReady: protectedReady,
            StatusDetailCode: _lastElevatedDetailCode);

        var rec = tcpServer is not null
            ? tcpServer.InputCoordinator.GetSnapshot()
            : default;
        var recoverySnapshot = new InputRecoveryDiagnosticSnapshot(
            PendingMouseReleases: rec.PendingMouseReleaseCount,
            PendingKeyReleases: rec.PendingKeyReleaseCount,
            TotalRecoveredReleases: rec.TotalRecoveredReleases,
            IsRecoveryWorkerRunning: rec.IsRecoveryWorkerRunning);

        return new ReceiverStatusSnapshot(
            IsRunning: running,
            IsClientConnected: client.IsConnected,
            TcpPort: _tcpPort,
            UdpDiscoveryPort: _udpDiscoveryPort,
            ConnectedIp: client.IpAddress,
            ConnectedDeviceName: client.DeviceName,
            ConnectedSinceUtc: client.ConnectedSinceUtc,
            LastError: _lastError ?? _certificateStore.LastError ?? _authorizedDeviceStore.LastError,
            LocalIps: TcpRemoteServer.GetLocalIpv4Addresses(),
            SecurityFingerprintShort: fpShort,
            PairingStatus: _pairingManager.GetStatusSnapshot(),
            AuthorizedDevices: _authorizedDeviceStore.GetAuthorizedDevices(),
            ElevatedControl: elevatedSnapshot,
            InputRecovery: recoverySnapshot);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try
        {
            StopAsync().GetAwaiter().GetResult();
        }
        catch
        {
        }
        finally
        {
            _esp32MovementBackend.Dispose();
            _certificateStore.Dispose();
            _lifecycleLock.Dispose();
        }
    }
}
