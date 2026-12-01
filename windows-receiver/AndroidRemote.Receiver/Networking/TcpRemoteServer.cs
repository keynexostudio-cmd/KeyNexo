using System.Diagnostics;
using System.Globalization;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using AndroidRemote.InputCore.Input;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Input;
using AndroidRemote.Receiver.Services;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Crypto.Digests;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;

namespace AndroidRemote.Receiver.Networking;

public sealed class TcpRemoteServer
{
    public const int MaxUnauthenticatedHandshakes = 8;
    public const int MaxHandshakeLineBytes = 1024;
    public const int MaxPairingLineBytes = 8192;
    public const int MaxInputCommandLineBytes = 65536;

    private const string ServerBusyResponse = "SERVER_BUSY|ACTIVE_CLIENT";

    private static readonly TimeSpan TlsHandshakeTimeout = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan AuthMessageTimeout = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan PairingMessageTimeout = TimeSpan.FromSeconds(10);
    public static readonly TimeSpan DefaultInactivityTimeout = TimeSpan.FromSeconds(18);
    private static readonly TimeSpan BusyLogThrottleInterval = TimeSpan.FromSeconds(3);
    private readonly TimeSpan _inactivityTimeout;

    private sealed class ActiveSession
    {
        private int _closing;

        public long SessionId { get; }
        public TcpClient Client { get; }
        public string ClientDeviceId { get; }
        public string DeviceName { get; }
        public string RemoteEndPoint { get; }
        public string RemoteIp { get; }
        public DateTimeOffset ConnectedSinceUtc { get; }
        public Task? SessionTask { get; set; }
        public bool SupportsInputStatus { get; set; }
        public RemoteInputStatus LastReportedInputStatus { get; set; } = RemoteInputStatus.NORMAL;

        public ActiveSession(
            long sessionId,
            TcpClient client,
            string clientDeviceId,
            string deviceName,
            string remoteEndPoint,
            string remoteIp)
        {
            SessionId = sessionId;
            Client = client;
            ClientDeviceId = clientDeviceId;
            DeviceName = deviceName;
            RemoteEndPoint = remoteEndPoint;
            RemoteIp = remoteIp;
            ConnectedSinceUtc = DateTimeOffset.UtcNow;
        }

        public bool IsClosing => Volatile.Read(ref _closing) != 0;
        public bool TryMarkClosing() => Interlocked.Exchange(ref _closing, 1) == 0;
    }

    private readonly int _port;
    private readonly ReceiverCertificateStore _certificateStore;
    private readonly AuthorizedDeviceStore _authorizedDeviceStore;
    private readonly PairingSessionManager _pairingManager;
    private readonly Action<string>? _logSink;
    private readonly string _receiverId;
    private readonly bool _enableInputInjection;

    private TcpListener? _listener;
    private bool _isListening;

    // Exclusivo del propietario autenticado activo
    private readonly BrokerFallbackInputAdapter _inputAdapter;
    private readonly InputRecoveryCoordinator _inputCoordinator;
    private readonly bool _ownsInputCoordinator;
    private readonly object _authOwnershipLock = new();
    private ActiveSession? _activeSession;
    private long _nextSessionId;

    // Estado de autorización elevada temporal (desactivado por defecto)
    private readonly object _elevatedLock = new();
    private long _elevatedExpiresAtTicks;
    private bool _elevatedGrantActive;

    // Detección con anti-rebote de restricción de entrada en Windows
    private int _consecutiveInputFailures;
    private long _firstFailureTicks;
    private const int RestrictionFailureThreshold = 5;
    private static readonly long RestrictionMinSpanTicks = (Stopwatch.Frequency * 300L) / 1000L; // 300 ms

    // Puerta anti-inundación sin cola: máx. 8 handshakes TLS/autenticación simultáneos
    private readonly SemaphoreSlim _unauthHandshakeGate = new(MaxUnauthenticatedHandshakes, MaxUnauthenticatedHandshakes);
    private readonly object _throttleLogLock = new();
    private DateTimeOffset _lastThrottleLogUtc = DateTimeOffset.MinValue;
    private int _suppressedThrottleLogs;

    // Metadatos livianos del cliente autenticado activo (nunca actualizados en MOVE)
    private readonly object _statusLock = new();
    private string? _connectedIp;
    private string? _connectedDeviceName;
    private DateTimeOffset? _connectedSinceUtc;

    // Contadores diagnósticos de movimiento y scroll
    private int _diagMoveRecvCount;
    private int _diagSendInputOkCount;
    private int _diagSendInputFailCount;
    private int _diagLastWin32Error;
    private long _diagMaxProcessUs;
    private long _diagMaxSendInputUs;
    private long _diagMaxInterArrivalUs;
    private long _diagLastMoveTimestamp;

    private int _diagScrollRecvCount;
    private int _diagScrollOkCount;
    private int _diagScrollFailCount;
    private int _diagScrollTotalDelta;
    private int _diagScrollLastDelta;
    private int _diagScrollLastWin32Error;
    private int _diagScrollLastLeftHeld;

    public TcpRemoteServer(
        int port,
        ReceiverCertificateStore certificateStore,
        AuthorizedDeviceStore authorizedDeviceStore,
        PairingSessionManager pairingManager,
        Action<string>? logSink = null,
        string? receiverId = null,
        bool enableInputInjection = true,
        IInputInjector? inputInjector = null,
        InputRecoveryCoordinator? inputCoordinator = null,
        TimeSpan? inactivityTimeout = null,
        IEsp32MouseMovementRouter? esp32MovementRouter = null)
    {
        _port = port;
        _certificateStore = certificateStore;
        _authorizedDeviceStore = authorizedDeviceStore;
        _pairingManager = pairingManager;
        _logSink = logSink;
        _receiverId = string.IsNullOrWhiteSpace(receiverId) ? "unknown" : receiverId.Replace('|', '-').Trim();
        _enableInputInjection = enableInputInjection;
        _inactivityTimeout = inactivityTimeout is { TotalMilliseconds: >= 100 }
            ? inactivityTimeout.Value
            : DefaultInactivityTimeout;
        _inputAdapter = new BrokerFallbackInputAdapter(
            inputInjector ?? Win32InputInjector.Instance,
            logSink,
            esp32MovementRouter);
        if (inputCoordinator is not null)
        {
            _inputCoordinator = inputCoordinator;
            _ownsInputCoordinator = false;
        }
        else
        {
            _inputCoordinator = _inputAdapter.StandardCoordinator;
            _ownsInputCoordinator = true;
        }
    }

    public int Port => _port;
    public int BoundPort => (_listener?.LocalEndpoint as IPEndPoint)?.Port ?? _port;
    public bool IsListening => Volatile.Read(ref _isListening);
    public InputRecoveryCoordinator InputCoordinator => _inputCoordinator;
    public ActiveInputBackend CurrentInputBackend => _inputAdapter.ActiveBackend;
    public RemoteInputStatus CurrentInputStatus => ComputeCurrentInputStatus();

    public bool TryAttachAuthorizedBroker(IBrokerInputClient brokerClient, TimeSpan duration)
    {
        if (duration <= TimeSpan.Zero) return false;
        lock (_elevatedLock)
        {
            if (!_inputAdapter.TryAttachBroker(brokerClient))
            {
                return false;
            }
            _elevatedExpiresAtTicks = Stopwatch.GetTimestamp() + (long)(duration.TotalSeconds * Stopwatch.Frequency);
            _elevatedGrantActive = true;
            _consecutiveInputFailures = 0;
            _firstFailureTicks = 0;
            Log($"[ELEVADO] Broker autorizado activado temporalmente ({duration.TotalMinutes:0.#} min).");
            return true;
        }
    }

    public void RevokeElevatedBroker(string reason = "revocación explícita")
    {
        bool wasActive;
        lock (_elevatedLock)
        {
            wasActive = _elevatedGrantActive || _inputAdapter.ActiveBackend == ActiveInputBackend.ElevatedBroker;
            _elevatedGrantActive = false;
            _elevatedExpiresAtTicks = 0;
            _inputAdapter.DetachBrokerCleanly();
        }
        if (wasActive)
        {
            Log($"[ELEVADO] Control elevado desactivado ({reason}). Backend restaurado a Estándar.");
        }
    }

    public (bool IsActive, int RemainingSeconds, ActiveInputBackend Backend) GetElevatedSnapshot()
    {
        CheckElevatedExpiration();
        lock (_elevatedLock)
        {
            if (!_elevatedGrantActive || _inputAdapter.ActiveBackend != ActiveInputBackend.ElevatedBroker)
            {
                return (false, 0, _inputAdapter.ActiveBackend);
            }
            long remTicks = _elevatedExpiresAtTicks - Stopwatch.GetTimestamp();
            int remSec = remTicks > 0 ? (int)Math.Ceiling((double)remTicks / Stopwatch.Frequency) : 0;
            return (true, remSec, _inputAdapter.ActiveBackend);
        }
    }

    private void CheckElevatedExpiration()
    {
        bool expired = false;
        lock (_elevatedLock)
        {
            if (_elevatedGrantActive && Stopwatch.GetTimestamp() >= _elevatedExpiresAtTicks)
            {
                _elevatedGrantActive = false;
                _elevatedExpiresAtTicks = 0;
                _inputAdapter.DetachBrokerCleanly();
                expired = true;
            }
        }
        if (expired)
        {
            Log("[ELEVADO] Autorización temporal expirada. Backend restaurado a Estándar.");
        }
    }

    private RemoteInputStatus ComputeCurrentInputStatus()
    {
        CheckElevatedExpiration();
        if (_inputAdapter.ActiveBackend == ActiveInputBackend.ElevatedBroker)
        {
            return RemoteInputStatus.ELEVATED_ACTIVE;
        }
        if (_inputCoordinator.HasPendingCleanup || _inputAdapter.HasUnresolvedElevatedCleanup)
        {
            return RemoteInputStatus.RECOVERING;
        }
        int fails = Volatile.Read(ref _consecutiveInputFailures);
        long firstTs = Volatile.Read(ref _firstFailureTicks);
        if (fails >= RestrictionFailureThreshold && firstTs > 0 &&
            (Stopwatch.GetTimestamp() - firstTs) >= RestrictionMinSpanTicks)
        {
            return RemoteInputStatus.RESTRICTED;
        }
        return RemoteInputStatus.NORMAL;
    }

    private void RecordInputOutcome(bool succeeded)
    {
        if (succeeded)
        {
            Volatile.Write(ref _consecutiveInputFailures, 0);
            Volatile.Write(ref _firstFailureTicks, 0);
        }
        else
        {
            int count = Interlocked.Increment(ref _consecutiveInputFailures);
            if (count == 1)
            {
                Volatile.Write(ref _firstFailureTicks, Stopwatch.GetTimestamp());
            }
        }
    }

    private async Task EmitInputStatusIfChangedAsync(ActiveSession session, StreamWriter writer)
    {
        if (!session.SupportsInputStatus || session.IsClosing) return;
        RemoteInputStatus current = ComputeCurrentInputStatus();
        if (current != session.LastReportedInputStatus)
        {
            session.LastReportedInputStatus = current;
            await writer.WriteLineAsync($"INPUT_STATUS|{current}");
        }
    }

    public bool HasActiveSession => Volatile.Read(ref _activeSession) is { IsClosing: false };

    public bool IsMouseButtonHeld(MouseButton button) => _inputCoordinator.IsMouseButtonSubmittedHeld(button);

    public (bool IsConnected, string? IpAddress, string? DeviceName, DateTimeOffset? ConnectedSinceUtc) GetClientSnapshot()
    {
        lock (_statusLock)
        {
            ActiveSession? active = Volatile.Read(ref _activeSession);
            bool connected = active is not null && !active.IsClosing && _connectedIp is not null;
            return connected
                ? (true, _connectedIp, _connectedDeviceName, _connectedSinceUtc)
                : (false, null, null, null);
        }
    }

    public bool DisconnectActiveClient()
    {
        ActiveSession? current = Volatile.Read(ref _activeSession);
        if (current is null || !current.TryMarkClosing())
        {
            return false;
        }

        Log("[DESCONECTADO] Dispositivo desconectado manualmente desde el receptor.");
        try { current.Client.Close(); } catch { }
        return true;
    }

    public bool RevokeDevice(string deviceId)
    {
        ActiveSession? toDisconnect = null;
        bool revoked;

        lock (_authOwnershipLock)
        {
            revoked = _authorizedDeviceStore.RevokeDevice(deviceId);
            ActiveSession? active = Volatile.Read(ref _activeSession);
            if (active is not null &&
                string.Equals(active.ClientDeviceId, deviceId, StringComparison.Ordinal) &&
                active.TryMarkClosing())
            {
                toDisconnect = active;
            }
        }

        if (toDisconnect is not null)
        {
            RevokeElevatedBroker("dispositivo remoto revocado");
            Log("[SEGURIDAD] Cerrando sesión activa del dispositivo revocado.");
            try { toDisconnect.Client.Close(); } catch { }
        }

        return revoked;
    }

    private void ClearClientStatus()
    {
        lock (_statusLock)
        {
            _connectedIp = null;
            _connectedDeviceName = null;
            _connectedSinceUtc = null;
        }
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        if (!_certificateStore.IsReady || _certificateStore.Certificate is null)
        {
            throw new InvalidOperationException("No se puede iniciar el servidor TLS sin un certificado válido.");
        }

        _listener = new TcpListener(IPAddress.Any, _port);
        _listener.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        _listener.Start();
        Volatile.Write(ref _isListening, true);

        Log($"Servidor TCP seguro (TLS 1.2/1.3) escuchando en el puerto {_port}.");
        LogLocalIpAddresses(_port);
        Log("Esperando conexión autenticada desde AndroidRemote...");

        Task diagTask = RunMoveDiagnosticsReporterAsync(cancellationToken);

        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                TcpClient client = await _listener.AcceptTcpClientAsync(cancellationToken);

                // Protección anti-inundación sin cola: si ya hay 8 handshakes no autenticados en curso,
                // se cierra el socket inmediatamente en O(1) sin crear tareas en espera.
                if (!_unauthHandshakeGate.Wait(0))
                {
                    LogThrottled("[SEGURIDAD] Límite de conexiones simultáneas no autenticadas alcanzado: conexión cerrada.");
                    try { client.Close(); } catch { }
                    try { client.Dispose(); } catch { }
                    continue;
                }

                _ = HandleIncomingConnectionAsync(client, cancellationToken);
            }
        }
        catch (OperationCanceledException)
        {
            Log("Deteniendo servidor TCP seguro...");
        }
        finally
        {
            Volatile.Write(ref _isListening, false);
            try { _listener.Stop(); } catch { }

            ActiveSession? active = Volatile.Read(ref _activeSession);
            if (active is not null)
            {
                active.TryMarkClosing();
                try { active.Client.Close(); } catch { }

                Task? ownerTask = active.SessionTask;
                if (ownerTask is not null)
                {
                    try { await Task.WhenAny(ownerTask, Task.Delay(2000)); } catch { }
                }
            }

            Interlocked.Exchange(ref _activeSession, null);
            ClearClientStatus();
            RevokeElevatedBroker("detención del servidor");
            if (_enableInputInjection) _inputAdapter.EndSession(0);
            if (_ownsInputCoordinator) _inputAdapter.Dispose();
            try { await diagTask; } catch { }
        }
    }

    private async Task HandleIncomingConnectionAsync(TcpClient client, CancellationToken serverToken)
    {
        bool holdsUnauthSlot = true;
        string remoteEndPoint = client.Client.RemoteEndPoint?.ToString() ?? "desconocido";
        string remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? remoteEndPoint;

        void ReleaseUnauthSlotOnce()
        {
            if (holdsUnauthSlot)
            {
                holdsUnauthSlot = false;
                _unauthHandshakeGate.Release();
            }
        }

        SslStream? sslStream = null;
        try
        {
            client.NoDelay = true;
            client.ReceiveTimeout = 0;
            client.SendTimeout = 10000;

            X509Certificate2 serverCert = _certificateStore.Certificate
                ?? throw new InvalidOperationException("Certificado TLS no disponible.");

            sslStream = new SslStream(client.GetStream(), leaveInnerStreamOpen: false);
            using (var tlsCts = CancellationTokenSource.CreateLinkedTokenSource(serverToken))
            {
                tlsCts.CancelAfter(TlsHandshakeTimeout);
                var tlsOptions = new SslServerAuthenticationOptions
                {
                    ServerCertificate = serverCert,
                    ClientCertificateRequired = false,
                    EnabledSslProtocols = SslProtocols.Tls13 | SslProtocols.Tls12,
                    CertificateRevocationCheckMode = X509RevocationMode.NoCheck
                };
                await sslStream.AuthenticateAsServerAsync(tlsOptions, tlsCts.Token);
            }

            var reader = new BoundedLineReader(sslStream);
            string? firstLine;
            using (var firstCts = CancellationTokenSource.CreateLinkedTokenSource(serverToken))
            {
                firstCts.CancelAfter(AuthMessageTimeout);
                firstLine = await reader.ReadLineAsync(MaxHandshakeLineBytes, firstCts.Token);
            }

            if (string.IsNullOrWhiteSpace(firstLine))
            {
                return;
            }

            string[] parts = firstLine.Trim().Split('|');
            string cmd = parts[0].ToUpperInvariant();

            if (cmd == "AUTH_START")
            {
                await HandleAuthenticationAndSessionAsync(
                    client, sslStream, reader, remoteEndPoint, remoteIp, serverToken, ReleaseUnauthSlotOnce);
                // Ownership (if acquired) took responsibility for closing client/sslStream
                sslStream = null;
            }
            else if (cmd == "PAIR_INIT")
            {
                await HandlePairingTransactionAsync(sslStream, reader, parts, remoteEndPoint, serverToken);
            }
            else
            {
                await WriteLineBoundedAsync(sslStream, "ERR|AUTH_REQUIRED", AuthMessageTimeout, serverToken);
            }
        }
        catch (AuthenticationException)
        {
            LogThrottled($"[SEGURIDAD] Handshake TLS fallido o cliente en texto plano rechazado ({remoteEndPoint}).");
        }
        catch (InvalidDataException)
        {
            LogThrottled($"[SEGURIDAD] Mensaje sobredimensionado rechazado desde {remoteEndPoint}.");
        }
        catch (OperationCanceledException)
        {
        }
        catch (IOException)
        {
        }
        catch (Exception ex)
        {
            LogThrottled($"[SEGURIDAD] Conexión rechazada ({remoteEndPoint}): {ex.Message}");
        }
        finally
        {
            ReleaseUnauthSlotOnce();
            if (sslStream is not null)
            {
                try { sslStream.Dispose(); } catch { }
                try { client.Close(); } catch { }
                try { client.Dispose(); } catch { }
            }
        }
    }

    private async Task HandleAuthenticationAndSessionAsync(
        TcpClient client,
        SslStream sslStream,
        BoundedLineReader reader,
        string remoteEndPoint,
        string remoteIp,
        CancellationToken serverToken,
        Action releaseUnauthSlot)
    {
        ActiveSession? ownedSession = null;

        try
        {
            string machineName = NormalizeMachineName(Environment.MachineName);
            string machineNameB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(machineName));
            string nonceB64 = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));

            await WriteLineBoundedAsync(
                sslStream,
                $"AUTH_CHALLENGE|{PairingCryptoHelper.ProtocolVersion}|{nonceB64}|{_receiverId}|{machineNameB64}",
                AuthMessageTimeout,
                serverToken);

            string? authRespLine;
            using (var authCts = CancellationTokenSource.CreateLinkedTokenSource(serverToken))
            {
                authCts.CancelAfter(AuthMessageTimeout);
                authRespLine = await reader.ReadLineAsync(MaxHandshakeLineBytes, authCts.Token);
            }

            if (string.IsNullOrWhiteSpace(authRespLine))
            {
                return;
            }

            string[] parts = authRespLine.Trim().Split('|');
            if (parts.Length != 4 ||
                !parts[0].Equals("AUTH_RESPONSE", StringComparison.OrdinalIgnoreCase) ||
                parts[1] != PairingCryptoHelper.ProtocolVersion)
            {
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|MALFORMED", AuthMessageTimeout, serverToken);
                return;
            }

            string clientDeviceId = parts[2].Trim();
            byte[] sigDer;
            try
            {
                sigDer = Convert.FromBase64String(parts[3].Trim());
            }
            catch (FormatException)
            {
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|MALFORMED", AuthMessageTimeout, serverToken);
                return;
            }

            if (string.IsNullOrWhiteSpace(clientDeviceId) || clientDeviceId.Length > 128 || sigDer.Length is < 32 or > 128)
            {
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|MALFORMED", AuthMessageTimeout, serverToken);
                return;
            }

            if (!_authorizedDeviceStore.TryGetAuthorized(clientDeviceId, out AuthorizedDeviceRecord? deviceRecord) ||
                deviceRecord is null)
            {
                LogThrottled($"[SEGURIDAD] Dispositivo no autorizado rechazado ({remoteEndPoint}).");
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|UNAUTHORIZED", AuthMessageTimeout, serverToken);
                return;
            }

            // Verificar firma ECDSA P-256 (DER) sobre el transcript canónico ligado a serverSpkiSha256 + nonce
            byte[] transcript = PairingCryptoHelper.BuildAuthChallengeTranscript(
                serverSpkiSha256Hex: _certificateStore.SpkiSha256Hex,
                receiverId: _receiverId,
                clientDeviceId: clientDeviceId,
                nonceBase64: nonceB64);

            bool sigValid = false;
            try
            {
                byte[] pubSpki = Convert.FromBase64String(deviceRecord.PublicKeySpkiBase64);
                using var ecdsa = ECDsa.Create();
                ecdsa.ImportSubjectPublicKeyInfo(pubSpki, out _);
                sigValid = ecdsa.VerifyData(transcript, sigDer, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);
            }
            catch
            {
                sigValid = false;
            }

            if (!sigValid)
            {
                LogThrottled($"[SEGURIDAD] Firma ECDSA inválida rechazada ({remoteEndPoint}).");
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|INVALID_SIGNATURE", AuthMessageTimeout, serverToken);
                return;
            }

            // Verificar autorización + reservar propiedad exclusiva atómicamente bajo _authOwnershipLock
            // (evita condición de carrera entre revocación y adquisición de propiedad).
            // Si la sesión activa pertenece al MISMO clientDeviceId recién autenticado con ECDSA + nonce fresco,
            // se reemplaza atómicamente la sesión obsoleta (p. ej. socket semiabierto tras pérdida abrupta de Wi-Fi).
            // Un dispositivo autorizado DIFERENTE jamás desplaza al cliente activo (recibe SERVER_BUSY).
            bool busy = false;
            bool revokedDuringAuth = false;
            ActiveSession? replacedSession = null;
            long sessionId = Interlocked.Increment(ref _nextSessionId);
            var candidate = new ActiveSession(sessionId, client, clientDeviceId, deviceRecord.DeviceName, remoteEndPoint, remoteIp);

            lock (_authOwnershipLock)
            {
                if (!_authorizedDeviceStore.TryGetAuthorized(clientDeviceId, out _))
                {
                    revokedDuringAuth = true;
                }
                else
                {
                    ActiveSession? existing = Volatile.Read(ref _activeSession);
                    if (existing is null)
                    {
                        Volatile.Write(ref _activeSession, candidate);
                        ownedSession = candidate;
                    }
                    else if (string.Equals(existing.ClientDeviceId, clientDeviceId, StringComparison.Ordinal))
                    {
                        existing.TryMarkClosing();
                        replacedSession = existing;
                        Volatile.Write(ref _activeSession, candidate);
                        ownedSession = candidate;
                    }
                    else
                    {
                        busy = true;
                    }
                }
            }

            if (revokedDuringAuth)
            {
                await WriteLineBoundedAsync(sslStream, "AUTH_FAIL|UNAUTHORIZED", AuthMessageTimeout, serverToken);
                return;
            }

            if (busy)
            {
                LogThrottled($"[OCUPADO] Dispositivo autorizado '{deviceRecord.DeviceName}' rechazado: ya existe un cliente activo.");
                await WriteLineBoundedAsync(sslStream, ServerBusyResponse, AuthMessageTimeout, serverToken);
                return;
            }

            if (replacedSession is not null)
            {
                RevokeElevatedBroker("sesión previa reemplazada por reconexión autenticada");
                if (_enableInputInjection)
                {
                    _inputAdapter.EndSession(replacedSession.SessionId);
                }
                try { replacedSession.Client.Close(); } catch { }
                Log($"[RECONEXIÓN] Sesión previa obsoleta #{replacedSession.SessionId} del mismo dispositivo autenticado '{deviceRecord.DeviceName}' reemplazada atómicamente por #{candidate.SessionId}.");
            }

            // ¡Autenticado y propietario exclusivo! Liberar ranura de handshake no autenticado.
            releaseUnauthSlot();
            _authorizedDeviceStore.UpdateLastConnected(clientDeviceId);
            // Nunca restaurar silenciosamente autorización elevada tras reconexión
            RevokeElevatedBroker("nueva sesión autenticada");
            Volatile.Write(ref _consecutiveInputFailures, 0);
            Volatile.Write(ref _firstFailureTicks, 0);
            if (_enableInputInjection)
            {
                _inputAdapter.BeginSession(ownedSession!.SessionId, clientDeviceId);
            }

            lock (_statusLock)
            {
                _connectedIp = remoteIp;
                _connectedDeviceName = deviceRecord.DeviceName;
                _connectedSinceUtc = ownedSession!.ConnectedSinceUtc;
            }

            Log($"[CONECTADO] Dispositivo autenticado '{deviceRecord.DeviceName}' desde {remoteEndPoint} ({sslStream.SslProtocol}).");

            await WriteLineBoundedAsync(
                sslStream,
                $"AUTH_OK|{PairingCryptoHelper.ProtocolVersion}|{_receiverId}|{machineNameB64}",
                AuthMessageTimeout,
                serverToken);

            using var writer = new StreamWriter(sslStream, new UTF8Encoding(false), leaveOpen: true)
            {
                AutoFlush = true,
                NewLine = "\n"
            };

            while (!serverToken.IsCancellationRequested && !ownedSession!.IsClosing)
            {
                string? line;
                using (var readCts = CancellationTokenSource.CreateLinkedTokenSource(serverToken))
                {
                    readCts.CancelAfter(_inactivityTimeout);
                    try
                    {
                        line = await reader.ReadLineAsync(MaxInputCommandLineBytes, readCts.Token);
                    }
                    catch (OperationCanceledException) when (!serverToken.IsCancellationRequested && !ownedSession.IsClosing)
                    {
                        Log($"[DESCONECTADO] Sin actividad de {remoteEndPoint} durante {_inactivityTimeout.TotalSeconds:0.#} s: se cierra la sesión.");
                        break;
                    }
                }

                if (line is null)
                {
                    Log($"[DESCONECTADO] El cliente {remoteEndPoint} cerró la conexión.");
                    break;
                }

                if (ownedSession.IsClosing || !ReferenceEquals(Volatile.Read(ref _activeSession), ownedSession))
                {
                    break;
                }

                string trimmed = line.Trim();
                if (string.IsNullOrEmpty(trimmed)) continue;

                bool keepOpen = await ProcessCommandAsync(ownedSession, trimmed, writer, remoteEndPoint);
                if (!keepOpen) break;
            }
        }
        catch (OperationCanceledException)
        {
            if (ownedSession is not null)
            {
                Log($"[DESCONECTADO] Sesión finalizada para {remoteEndPoint}.");
            }
        }
        catch (IOException ex)
        {
            if (ownedSession is not null)
            {
                Log($"[DESCONECTADO] Conexión interrumpida con {remoteEndPoint}: {ex.Message}");
            }
        }
        catch (Exception ex)
        {
            if (ownedSession is not null)
            {
                Log($"[ERROR] Error procesando cliente {remoteEndPoint}: {ex.Message}");
            }
        }
        finally
        {
            releaseUnauthSlot();

            if (ownedSession is not null)
            {
                ownedSession.TryMarkClosing();
                if (ReferenceEquals(Volatile.Read(ref _activeSession), ownedSession))
                {
                    // Revocar autorización elevada al desconectarse la sesión remota
                    RevokeElevatedBroker("sesión remota desconectada");
                    Volatile.Write(ref _consecutiveInputFailures, 0);
                    Volatile.Write(ref _firstFailureTicks, 0);
                    if (_enableInputInjection)
                    {
                        _inputAdapter.EndSession(ownedSession.SessionId);
                    }

                    ClearClientStatus();
                    Interlocked.CompareExchange(ref _activeSession, null, ownedSession);
                }
            }

            try { sslStream.Dispose(); } catch { }
            try { client.Close(); } catch { }
            try { client.Dispose(); } catch { }
        }
    }

    private async Task HandlePairingTransactionAsync(
        SslStream sslStream,
        BoundedLineReader reader,
        string[] initParts,
        string remoteEndPoint,
        CancellationToken serverToken)
    {
        if (initParts.Length != 4 || initParts[1] != PairingCryptoHelper.ProtocolVersion)
        {
            await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
            return;
        }

        string clientDeviceId = initParts[2].Trim();
        string clientDeviceName;
        try
        {
            byte[] nameBytes = Convert.FromBase64String(initParts[3].Trim());
            if (nameBytes.Length == 0 || nameBytes.Length > 128)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }
            clientDeviceName = Encoding.UTF8.GetString(nameBytes).Replace('|', '-').Trim();
        }
        catch
        {
            await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
            return;
        }

        if (string.IsNullOrWhiteSpace(clientDeviceId) || clientDeviceId.Length > 128)
        {
            await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
            return;
        }

        // Serializar transacciones de vinculación (una a la vez; nunca toca _activeSession)
        if (!await _pairingManager.TransactionGate.WaitAsync(0, serverToken))
        {
            await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|PAIRING_BUSY", PairingMessageTimeout, serverToken);
            return;
        }

        char[]? passwordCopy = null;
        byte[]? bindKey = null;
        byte[]? commitKey = null;

        try
        {
            if (!_pairingManager.TryGetActiveSessionInfo(out string pairingSessionId, out string failReason))
            {
                await WriteLineBoundedAsync(sslStream, $"PAIR_FAIL|{failReason}", PairingMessageTimeout, serverToken);
                return;
            }

            string txId = Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            string machineName = NormalizeMachineName(Environment.MachineName);
            string machineNameB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(machineName));

            // Consumir atómicamente 1 intento del presupuesto global ANTES de emitir cualquier mensaje
            // dependiente de la contraseña (Round 2). Así abandonar la conexión no evade el límite de 3 intentos.
            if (!_pairingManager.TryConsumeAttemptAndGetPassword(
                    pairingSessionId, out passwordCopy, out int attemptsRemainingAfter, out string consumeFail))
            {
                await WriteLineBoundedAsync(sslStream, $"PAIR_FAIL|{consumeFail}", PairingMessageTimeout, serverToken);
                return;
            }

            var jpake = new JPakeParticipant(
                PairingCryptoHelper.ServerParticipantId,
                passwordCopy,
                JPakePrimeOrderGroups.NIST_3072,
                new Sha256Digest(),
                new SecureRandom());

            // 1) Enviar Ronda 1 del servidor
            JPakeRound1Payload r1Server = jpake.CreateRound1PayloadToSend();
            string r1ServerEnc = PairingCryptoHelper.EncodeRound1(r1Server);
            await WriteLineBoundedAsync(
                sslStream,
                $"PAIR_R1|{PairingCryptoHelper.ProtocolVersion}|{pairingSessionId}|{txId}|{_receiverId}|{machineNameB64}|{r1ServerEnc}",
                PairingMessageTimeout,
                serverToken);

            // 2) Recibir Ronda 1 del cliente
            string? r1ClientLine = await ReadLineWithTimeoutAsync(reader, MaxPairingLineBytes, PairingMessageTimeout, serverToken);
            if (string.IsNullOrWhiteSpace(r1ClientLine)) return;
            string[] r1Parts = r1ClientLine.Trim().Split('|');
            if (r1Parts.Length != 4 || r1Parts[0] != "PAIR_R1" || r1Parts[1] != pairingSessionId || r1Parts[2] != txId)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            string r1ClientEnc = r1Parts[3];
            try
            {
                jpake.ValidateRound1PayloadReceived(PairingCryptoHelper.DecodeRound1(PairingCryptoHelper.ClientParticipantId, r1ClientEnc));
            }
            catch
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|INVALID_ZKP", PairingMessageTimeout, serverToken);
                return;
            }

            // 3) Enviar Ronda 2 del servidor (primer mensaje dependiente de la contraseña; intento ya consumido)
            JPakeRound2Payload r2Server = jpake.CreateRound2PayloadToSend();
            string r2ServerEnc = PairingCryptoHelper.EncodeRound2(r2Server);
            await WriteLineBoundedAsync(
                sslStream,
                $"PAIR_R2|{pairingSessionId}|{txId}|{r2ServerEnc}",
                PairingMessageTimeout,
                serverToken);

            // 4) Recibir Ronda 2 del cliente
            string? r2ClientLine = await ReadLineWithTimeoutAsync(reader, MaxPairingLineBytes, PairingMessageTimeout, serverToken);
            if (string.IsNullOrWhiteSpace(r2ClientLine)) return;
            string[] r2Parts = r2ClientLine.Trim().Split('|');
            if (r2Parts.Length != 4 || r2Parts[0] != "PAIR_R2" || r2Parts[1] != pairingSessionId || r2Parts[2] != txId)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            string r2ClientEnc = r2Parts[3];
            try
            {
                jpake.ValidateRound2PayloadReceived(PairingCryptoHelper.DecodeRound2(PairingCryptoHelper.ClientParticipantId, r2ClientEnc));
            }
            catch
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|INVALID_ZKP", PairingMessageTimeout, serverToken);
                return;
            }

            // 5) Calcular material de clave J-PAKE y derivar claves separadas K_bind y K_commit
            BigInteger keyingMaterial = jpake.CalculateKeyingMaterial();
            (bindKey, commitKey) = PairingCryptoHelper.DerivePairingKeys(keyingMaterial, pairingSessionId, txId);
            JPakeRound3Payload r3Server = jpake.CreateRound3PayloadToSend(keyingMaterial);
            string r3ServerEnc = PairingCryptoHelper.EncodeSignedBigInt(r3Server.MacTag);

            // 6) Recibir PAIR_CLIENT_CONFIRM: R3 cliente + PubKey SPKI + HMAC channel binding + ECDSA PoP
            string? confirmLine = await ReadLineWithTimeoutAsync(reader, MaxPairingLineBytes, PairingMessageTimeout, serverToken);
            if (string.IsNullOrWhiteSpace(confirmLine)) return;
            string[] cParts = confirmLine.Trim().Split('|');
            if (cParts.Length != 7 || cParts[0] != "PAIR_CLIENT_CONFIRM" || cParts[1] != pairingSessionId || cParts[2] != txId)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            // 6a) Validar Round 3 MAC tag del cliente (comprueba que el código de 3 dígitos coincidió)
            try
            {
                var r3Client = new JPakeRound3Payload(PairingCryptoHelper.ClientParticipantId, PairingCryptoHelper.DecodeSignedBigInt(cParts[3]));
                jpake.ValidateRound3PayloadReceived(r3Client, keyingMaterial);
            }
            catch
            {
                int rem = _pairingManager.GetAttemptsRemainingAndInvalidateIfExhausted();
                Log($"[VINCULACIÓN] Código incorrecto desde {remoteEndPoint} (intentos restantes: {rem}).");
                string failCode = rem <= 0 ? "ATTEMPTS_EXHAUSTED" : $"INVALID_CODE|{rem}";
                await WriteLineBoundedAsync(sslStream, $"PAIR_FAIL|{failCode}", PairingMessageTimeout, serverToken);
                return;
            }

            // 6b) Validar clave pública ECDSA P-256 del cliente
            byte[] clientPubSpki;
            byte[] bindTagClient;
            byte[] popSigDer;
            try
            {
                clientPubSpki = Convert.FromBase64String(cParts[4]);
                bindTagClient = Convert.FromBase64String(cParts[5]);
                popSigDer = Convert.FromBase64String(cParts[6]);
            }
            catch (FormatException)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            if (!AuthorizedDeviceStore.ValidateEcdsaP256PublicKey(clientPubSpki, out _))
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|INVALID_KEY", PairingMessageTimeout, serverToken);
                return;
            }

            string clientPubSpkiB64 = Convert.ToBase64String(clientPubSpki);
            if (_authorizedDeviceStore.HasConflictingAuthorizedKey(clientDeviceId, clientPubSpkiB64))
            {
                Log($"[SEGURIDAD] Conflicto de clave pública para deviceId existente desde {remoteEndPoint}.");
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|DEVICE_ID_CONFLICT", PairingMessageTimeout, serverToken);
                return;
            }

            // 6c) Verificar channel binding contra el SPKI SHA-256 REAL de este servidor (detecta MitM!)
            string clientPubSpkiSha256Hex = PairingCryptoHelper.Sha256HexLower(clientPubSpki);
            byte[] expectedBindTranscript = PairingCryptoHelper.BuildClientBindTranscript(
                pairingSessionId, txId, _receiverId, _certificateStore.SpkiSha256Hex,
                clientDeviceId, clientPubSpkiSha256Hex,
                r1ServerEnc, r1ClientEnc, r2ServerEnc, r2ClientEnc);

            if (!PairingCryptoHelper.VerifyHmacSha256FixedTime(bindKey, expectedBindTranscript, bindTagClient))
            {
                Log($"[SEGURIDAD] ¡Desajuste de canal TLS durante vinculación desde {remoteEndPoint}! Posible MitM abortado.");
                _pairingManager.CancelPairingSession("CHANNEL_MISMATCH");
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|CHANNEL_MISMATCH", PairingMessageTimeout, serverToken);
                return;
            }

            // 6d) Verificar prueba de posesión (PoP) de la clave privada ECDSA de Android
            byte[] popTranscript = PairingCryptoHelper.BuildProofOfPossessionTranscript(
                pairingSessionId, txId, _receiverId, _certificateStore.SpkiSha256Hex, clientDeviceId, clientPubSpkiSha256Hex);
            bool popOk;
            using (var ecdsa = ECDsa.Create())
            {
                ecdsa.ImportSubjectPublicKeyInfo(clientPubSpki, out _);
                popOk = ecdsa.VerifyData(popTranscript, popSigDer, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);
            }
            if (!popOk)
            {
                Log($"[SEGURIDAD] Prueba de posesión ECDSA inválida desde {remoteEndPoint}.");
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|INVALID_POP", PairingMessageTimeout, serverToken);
                return;
            }

            // 7) Notificar a Android que la verificación criptográfica terminó y espera autorización local en Windows
            await WriteLineBoundedAsync(sslStream, $"PAIR_WAITING_APPROVAL|{pairingSessionId}|{txId}", PairingMessageTimeout, serverToken);

            var (approved, approvalReason) = await _pairingManager.RequestLocalApprovalAsync(
                pairingSessionId, txId, clientDeviceName, serverToken);

            if (!approved)
            {
                await WriteLineBoundedAsync(sslStream, $"PAIR_FAIL|{approvalReason}", PairingMessageTimeout, serverToken);
                return;
            }

            // 8) Enviar PAIR_AUTHORIZED con R3 del servidor + serverCommitTag autenticado
            byte[] serverCommitTranscript = PairingCryptoHelper.BuildCommitTranscript(
                "ServerCommit", pairingSessionId, txId, _receiverId, _certificateStore.SpkiSha256Hex, clientDeviceId, clientPubSpkiSha256Hex);
            string serverCommitTagB64 = Convert.ToBase64String(PairingCryptoHelper.ComputeHmacSha256(commitKey, serverCommitTranscript));

            await WriteLineBoundedAsync(
                sslStream,
                $"PAIR_AUTHORIZED|{pairingSessionId}|{txId}|{r3ServerEnc}|{serverCommitTagB64}",
                PairingMessageTimeout,
                serverToken);

            // 9) Esperar PAIR_COMMIT autenticado de Android (confirma que Android guardó el pin)
            string? commitLine = await ReadLineWithTimeoutAsync(reader, MaxHandshakeLineBytes, PairingMessageTimeout, serverToken);
            if (string.IsNullOrWhiteSpace(commitLine)) return;
            string[] cmParts = commitLine.Trim().Split('|');
            if (cmParts.Length != 4 || cmParts[0] != "PAIR_COMMIT" || cmParts[1] != pairingSessionId || cmParts[2] != txId)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            byte[] clientCommitTag;
            try { clientCommitTag = Convert.FromBase64String(cmParts[3]); }
            catch (FormatException)
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|MALFORMED", PairingMessageTimeout, serverToken);
                return;
            }

            byte[] clientCommitTranscript = PairingCryptoHelper.BuildCommitTranscript(
                "ClientCommit", pairingSessionId, txId, _receiverId, _certificateStore.SpkiSha256Hex, clientDeviceId, clientPubSpkiSha256Hex);
            if (!PairingCryptoHelper.VerifyHmacSha256FixedTime(commitKey, clientCommitTranscript, clientCommitTag))
            {
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|INVALID_COMMIT", PairingMessageTimeout, serverToken);
                return;
            }

            // 10) Persistir autorización atómicamente en Windows e invalidar código
            if (!_authorizedDeviceStore.TryAuthorizeDevice(clientDeviceId, clientDeviceName, clientPubSpkiB64, out string? saveErr))
            {
                Log($"[SEGURIDAD] Error guardando autorización: {saveErr}");
                await WriteLineBoundedAsync(sslStream, "PAIR_FAIL|STORAGE_ERROR", PairingMessageTimeout, serverToken);
                return;
            }

            _pairingManager.MarkPairingCommitted(clientDeviceName);
            byte[] serverCompleteTranscript = PairingCryptoHelper.BuildCommitTranscript(
                "ServerComplete", pairingSessionId, txId, _receiverId, _certificateStore.SpkiSha256Hex, clientDeviceId, clientPubSpkiSha256Hex);
            string serverCompleteTagB64 = Convert.ToBase64String(PairingCryptoHelper.ComputeHmacSha256(commitKey, serverCompleteTranscript));
            await WriteLineBoundedAsync(sslStream, $"PAIR_COMPLETE|{pairingSessionId}|{txId}|{serverCompleteTagB64}", PairingMessageTimeout, serverToken);
        }
        finally
        {
            if (passwordCopy is not null) Array.Clear(passwordCopy, 0, passwordCopy.Length);
            if (bindKey is not null) CryptographicOperations.ZeroMemory(bindKey);
            if (commitKey is not null) CryptographicOperations.ZeroMemory(commitKey);
            _pairingManager.TransactionGate.Release();
        }
    }

    private static async Task<string?> ReadLineWithTimeoutAsync(
        BoundedLineReader reader,
        int maxBytes,
        TimeSpan timeout,
        CancellationToken serverToken)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(serverToken);
        cts.CancelAfter(timeout);
        return await reader.ReadLineAsync(maxBytes, cts.Token);
    }

    private static async Task WriteLineBoundedAsync(
        Stream stream,
        string line,
        TimeSpan timeout,
        CancellationToken serverToken)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(serverToken);
        cts.CancelAfter(timeout);
        byte[] bytes = Encoding.UTF8.GetBytes(line + "\n");
        await stream.WriteAsync(bytes, cts.Token);
        await stream.FlushAsync(cts.Token);
    }

    private async Task<bool> ProcessCommandAsync(ActiveSession session, string message, StreamWriter writer, string remoteEndPoint)
    {
        if (session.IsClosing || !ReferenceEquals(Volatile.Read(ref _activeSession), session))
        {
            return false;
        }

        string[] parts = message.Split('|');
        string command = parts[0].ToUpperInvariant();

        switch (command)
        {
            case "HELLO":
                string clientInfo = parts.Length > 1 ? parts[1].Trim() : session.DeviceName;
                if (parts.Length >= 3)
                {
                    for (int i = 2; i < parts.Length; i++)
                    {
                        if (parts[i].StartsWith("CAPS=", StringComparison.OrdinalIgnoreCase) &&
                            parts[i].Contains("INPUT_STATUS_V1", StringComparison.OrdinalIgnoreCase))
                        {
                            session.SupportsInputStatus = true;
                        }
                    }
                }
                Log($"[HANDSHAKE] Saludo recibido de {remoteEndPoint} ({clientInfo})");
                await writer.WriteLineAsync("HELLO_ACK|OK");
                if (session.SupportsInputStatus)
                {
                    RemoteInputStatus initial = ComputeCurrentInputStatus();
                    session.LastReportedInputStatus = initial;
                    await writer.WriteLineAsync($"INPUT_STATUS|{initial}");
                }
                return true;

            case "PING":
                string payload = parts.Length > 1 ? parts[1] : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString();
                if (payload != "hb")
                {
                    Log($"[PING] Recibido de {remoteEndPoint} (id={payload}) -> Enviando PONG");
                }
                await writer.WriteLineAsync($"PONG|{payload}");
                await EmitInputStatusIfChangedAsync(session, writer);
                return true;

            case "MOVE":
                long processStartTs = Stopwatch.GetTimestamp();
                long prevTs = Interlocked.Exchange(ref _diagLastMoveTimestamp, processStartTs);
                if (prevTs > 0)
                {
                    long interArrivalUs = TicksToMicroseconds(processStartTs - prevTs);
                    if (interArrivalUs <= 500_000) UpdateAtomicMax(ref _diagMaxInterArrivalUs, interArrivalUs);
                }

                if (parts.Length >= 3 &&
                    TryParseMoveDelta(parts[1], out double dx) &&
                    TryParseMoveDelta(parts[2], out double dy))
                {
                    Interlocked.Increment(ref _diagMoveRecvCount);
                    long sendStartTs = Stopwatch.GetTimestamp();
                    int win32Err = 0;
                    bool ok = true;
                    if (_enableInputInjection)
                    {
                        CheckElevatedExpiration();
                        InputInjectionResult moveRes = _inputAdapter.MoveCursorRelative(session.SessionId, dx, dy);
                        ok = moveRes.FullSuccess;
                        win32Err = moveRes.Win32Error;
                        RecordInputOutcome(ok);
                    }
                    long sendElapsedUs = TicksToMicroseconds(Stopwatch.GetTimestamp() - sendStartTs);
                    UpdateAtomicMax(ref _diagMaxSendInputUs, sendElapsedUs);

                    if (ok) Interlocked.Increment(ref _diagSendInputOkCount);
                    else
                    {
                        Interlocked.Increment(ref _diagSendInputFailCount);
                        Volatile.Write(ref _diagLastWin32Error, win32Err);
                    }
                    await EmitInputStatusIfChangedAsync(session, writer);
                }

                UpdateAtomicMax(ref _diagMaxProcessUs, TicksToMicroseconds(Stopwatch.GetTimestamp() - processStartTs));
                return true;

            case "SCROLL":
                if (parts.Length >= 2 && int.TryParse(parts[1], out int wheelDelta))
                {
                    bool leftHeld = _inputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left);
                    int scrollWin32Err = 0;
                    bool scrollOk = true;
                    if (_enableInputInjection)
                    {
                        CheckElevatedExpiration();
                        InputInjectionResult scrollRes = _inputAdapter.ScrollVertical(session.SessionId, wheelDelta);
                        scrollOk = scrollRes.FullSuccess;
                        scrollWin32Err = scrollRes.Win32Error;
                        RecordInputOutcome(scrollOk);
                    }

                    Interlocked.Increment(ref _diagScrollRecvCount);
                    Interlocked.Add(ref _diagScrollTotalDelta, wheelDelta);
                    Volatile.Write(ref _diagScrollLastDelta, wheelDelta);
                    Volatile.Write(ref _diagScrollLastLeftHeld, leftHeld ? 1 : 0);

                    if (scrollOk) Interlocked.Increment(ref _diagScrollOkCount);
                    else
                    {
                        Interlocked.Increment(ref _diagScrollFailCount);
                        Volatile.Write(ref _diagScrollLastWin32Error, scrollWin32Err);
                    }

                    if (!scrollOk || Math.Abs(wheelDelta) >= 120)
                    {
                        Log($"[DIAG_SCROLL_WIN] event delta={wheelDelta} ok={scrollOk} win32Err={scrollWin32Err} leftHeld={leftHeld}");
                    }
                    await EmitInputStatusIfChangedAsync(session, writer);
                }
                return true;

            case "ACTION":
                if (parts.Length >= 2)
                {
                    string actionCode = parts[1].ToUpperInvariant();
                    if (WindowsKeyboardInjector.TryBuildActionSteps(actionCode, out KeyStrokeStep[] actionSteps, out _))
                    {
                        uint accepted = (uint)actionSteps.Length;
                        int win32Err = 0;
                        bool ok = true;
                        if (_enableInputInjection)
                        {
                            CheckElevatedExpiration();
                            ok = _inputAdapter.SendAction(session.SessionId, actionCode, out accepted, out _, out win32Err);
                            RecordInputOutcome(ok);
                        }

                        Log(ok
                            ? $"[ACCIÓN] {actionCode} ejecutada (SendInput {accepted}/{actionSteps.Length})."
                            : $"[ACCIÓN] Error al ejecutar {actionCode} (SendInput {accepted}/{actionSteps.Length}, err={win32Err}).");
                        await EmitInputStatusIfChangedAsync(session, writer);
                    }
                    else
                    {
                        await writer.WriteLineAsync($"ERR|UNKNOWN_ACTION|{actionCode}");
                    }
                }
                return true;

            case "TEXT_B64":
                if (parts.Length >= 2 && !string.IsNullOrEmpty(parts[1]))
                {
                    try
                    {
                        byte[] rawBytes = Convert.FromBase64String(parts[1]);
                        string text = Encoding.UTF8.GetString(rawBytes);
                        if (_enableInputInjection)
                        {
                            CheckElevatedExpiration();
                            bool ok = _inputAdapter.SendUnicodeText(session.SessionId, text, out _);
                            RecordInputOutcome(ok);
                            await EmitInputStatusIfChangedAsync(session, writer);
                        }
                    }
                    catch (FormatException)
                    {
                        await writer.WriteLineAsync("ERR|INVALID_TEXT_B64");
                    }
                }
                return true;

            case "KEY":
                if (parts.Length >= 2 && !string.IsNullOrWhiteSpace(parts[1]))
                {
                    string keyCode = parts[1].Trim().ToUpperInvariant();
                    int modMask = (parts.Length >= 3 && int.TryParse(parts[2], out int parsedMask)) ? parsedMask : 0;

                    if (!WindowsKeyboardInjector.TryResolveVirtualKey(keyCode, out _, out _))
                    {
                        await writer.WriteLineAsync($"ERR|UNKNOWN_KEY|{keyCode}");
                    }
                    else if (_enableInputInjection)
                    {
                        CheckElevatedExpiration();
                        bool ok = _inputAdapter.SendVirtualKey(session.SessionId, keyCode, modMask, out _);
                        RecordInputOutcome(ok);
                        await EmitInputStatusIfChangedAsync(session, writer);
                    }
                }
                return true;

            case "MOD":
                if (parts.Length >= 2 && int.TryParse(parts[1], out int heldModMask))
                {
                    if (_enableInputInjection)
                    {
                        CheckElevatedExpiration();
                        bool ok = _inputAdapter.SetHeldModifiers(session.SessionId, heldModMask & 0x0F, out _);
                        RecordInputOutcome(ok);
                        await EmitInputStatusIfChangedAsync(session, writer);
                    }
                }
                return true;

            case "BTN":
                if (parts.Length >= 3 && TryParseButton(parts[1], out MouseButton button))
                {
                    if (_enableInputInjection)
                    {
                        CheckElevatedExpiration();
                        switch (parts[2].ToUpperInvariant())
                        {
                            case "D":
                                bool pressed = _inputAdapter.MouseButtonOperation(session.SessionId, button, BrokerButtonOp.Down, out int pressErr);
                                RecordInputOutcome(pressed);
                                Log(pressed
                                    ? $"[BOTÓN] {button} PULSADO"
                                    : $"[BOTÓN] {button} PULSADO FALLIDO (err={pressErr})");
                                break;
                            case "U":
                                bool released = _inputAdapter.MouseButtonOperation(session.SessionId, button, BrokerButtonOp.Up, out int relErr);
                                RecordInputOutcome(released);
                                Log(released
                                    ? $"[BOTÓN] {button} SOLTADO"
                                    : $"[BOTÓN] {button} SOLTADO PENDIENTE DE RECUPERACIÓN (err={relErr})");
                                break;
                            case "C":
                                bool clicked = _inputAdapter.MouseButtonOperation(session.SessionId, button, BrokerButtonOp.Click, out int clickErr);
                                RecordInputOutcome(clicked);
                                Log(clicked
                                    ? $"[BOTÓN] {button} CLIC"
                                    : $"[BOTÓN] {button} CLIC INCOMPLETO/FALLIDO (err={clickErr})");
                                break;
                        }
                        await EmitInputStatusIfChangedAsync(session, writer);
                    }
                }
                return true;

            case "DISCONNECT":
                Log($"[DESCONECTADO] El cliente {remoteEndPoint} solicitó desconexión limpia.");
                await writer.WriteLineAsync("BYE");
                return false;

            default:
                await writer.WriteLineAsync($"ERR|UNKNOWN_CMD|{command}");
                return true;
        }
    }

    private static bool TryParseButton(string code, out MouseButton button)
    {
        switch (code.ToUpperInvariant())
        {
            case "L": button = MouseButton.Left; return true;
            case "R": button = MouseButton.Right; return true;
            case "M": button = MouseButton.Middle; return true;
            default: button = default; return false;
        }
    }

    private static string NormalizeMachineName(string rawName) =>
        string.IsNullOrWhiteSpace(rawName) ? "PC-Windows" : rawName.Replace('|', '-').Trim();

    public static IReadOnlyList<string> GetLocalIpv4Addresses()
    {
        var results = new List<string>();
        foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up ||
                ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (UnicastIPAddressInformation ip in ni.GetIPProperties().UnicastAddresses)
            {
                if (ip.Address.AddressFamily == AddressFamily.InterNetwork)
                    results.Add($"{ni.Name}: {ip.Address}");
            }
        }
        if (results.Count == 0) results.Add("127.0.0.1");
        return results;
    }

    private void LogLocalIpAddresses(int port) =>
        Log($"IPs locales disponibles (puerto {port}): {string.Join(" | ", GetLocalIpv4Addresses())}");

    private async Task RunMoveDiagnosticsReporterAsync(CancellationToken cancellationToken)
    {
        try
        {
            using var timer = new PeriodicTimer(TimeSpan.FromSeconds(1));
            while (await timer.WaitForNextTickAsync(cancellationToken))
            {
                int recv = Interlocked.Exchange(ref _diagMoveRecvCount, 0);
                int ok = Interlocked.Exchange(ref _diagSendInputOkCount, 0);
                int fail = Interlocked.Exchange(ref _diagSendInputFailCount, 0);
                int lastErr = Interlocked.Exchange(ref _diagLastWin32Error, 0);
                long maxProcessUs = Interlocked.Exchange(ref _diagMaxProcessUs, 0);
                long maxSendInputUs = Interlocked.Exchange(ref _diagMaxSendInputUs, 0);
                long maxInterArrivalUs = Interlocked.Exchange(ref _diagMaxInterArrivalUs, 0);

                if (recv > 0 || fail > 0)
                {
                    double maxInterArrivalMs = maxInterArrivalUs / 1000.0;
                    string errSuffix = fail > 0 ? $" lastWin32Err={lastErr}" : string.Empty;
                    Log($"[DIAG_MOVE_WIN] moveRecvPerSec={recv} sendInputOk={ok} sendInputFail={fail}{errSuffix} maxProcessUs={maxProcessUs} maxSendInputUs={maxSendInputUs} maxInterArrivalMs={maxInterArrivalMs:F2}");
                }

                int scrollRecv = Interlocked.Exchange(ref _diagScrollRecvCount, 0);
                int scrollOk = Interlocked.Exchange(ref _diagScrollOkCount, 0);
                int scrollFail = Interlocked.Exchange(ref _diagScrollFailCount, 0);
                int scrollTotalDelta = Interlocked.Exchange(ref _diagScrollTotalDelta, 0);
                int scrollLastDelta = Volatile.Read(ref _diagScrollLastDelta);
                int scrollLastErr = Interlocked.Exchange(ref _diagScrollLastWin32Error, 0);
                bool scrollLeftHeld = Volatile.Read(ref _diagScrollLastLeftHeld) != 0;

                if (scrollRecv > 0 || scrollFail > 0)
                {
                    Log($"[DIAG_SCROLL_WIN] summary recv={scrollRecv} ok={scrollOk} fail={scrollFail} lastDelta={scrollLastDelta} totalDelta={scrollTotalDelta} leftHeld={scrollLeftHeld} lastWin32Err={scrollLastErr}");
                }
            }
        }
        catch (OperationCanceledException) { }
    }

    private void LogThrottled(string message)
    {
        string? toEmit = null;
        lock (_throttleLogLock)
        {
            DateTimeOffset now = DateTimeOffset.UtcNow;
            if (now - _lastThrottleLogUtc >= BusyLogThrottleInterval)
            {
                int sup = _suppressedThrottleLogs;
                _suppressedThrottleLogs = 0;
                _lastThrottleLogUtc = now;
                toEmit = sup > 0 ? $"{message} (+{sup} evento(s) reciente(s))" : message;
            }
            else
            {
                _suppressedThrottleLogs++;
            }
        }
        if (toEmit is not null) Log(toEmit);
    }

    private static bool TryParseMoveDelta(string raw, out double value)
    {
        if (int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out int intVal))
        {
            value = intVal;
            return true;
        }

        if (double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out double dblVal) &&
            double.IsFinite(dblVal))
        {
            value = dblVal;
            return true;
        }

        value = 0;
        return false;
    }

    private static long TicksToMicroseconds(long ticks) => (ticks * 1_000_000L) / Stopwatch.Frequency;

    private static void UpdateAtomicMax(ref long target, long candidate)
    {
        while (true)
        {
            long current = Volatile.Read(ref target);
            if (candidate <= current) return;
            if (Interlocked.CompareExchange(ref target, candidate, current) == current) return;
        }
    }

    private void Log(string text) => _logSink?.Invoke(text);
}
