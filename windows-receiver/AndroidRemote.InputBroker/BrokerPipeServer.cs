using System.Diagnostics;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputBroker;

public enum BrokerDeploymentMode
{
    Production,
    IsolatedTestInternal
}

public sealed record BrokerServerOptions(
    string PipeName,
    string AuthorizedUserSid,
    int AuthorizedWindowsSessionId,
    string ExpectedBrokerExePath,
    string ExpectedReceiverExePath,
    TimeSpan AuthTimeout,
    int MaxCommandsPerSecond = BrokerIpcProtocol.DefaultMaxCommandsPerSecond,
    bool AllowSecureDesktop = false);

/// <summary>
/// Servidor local de Named Pipe del InputBroker (Fase D.2.2).
/// - Sin sockets TCP/UDP, sin TLS ni J-PAKE.
/// - Instancia única (PipeOptions.FirstPipeInstance, maxNumberOfServerInstances = 1) y denegación explícita
///   a NetworkSid (S-1-5-2) para bloquear conexiones remotas por SMB a nivel kernel.
/// - Autenticación challenge-response HMAC-SHA256 con clave efímera + verificación Win32 del proceso cliente
///   (PID -> imagen -> SID de usuario -> sesión interactiva).
/// - Propietario único y autoritativo del InputRecoveryCoordinator mientras el broker está activo.
/// </summary>
public sealed class BrokerPipeServer : IDisposable
{
    private readonly BrokerServerOptions _options;
    private readonly BrokerDeploymentMode _deploymentMode;
    private readonly BrokerAuthorizationController _authzController;
    private readonly IPipeClientVerifier _clientVerifier;
    private readonly InputRecoveryCoordinator _inputCoordinator;
    private readonly Action<string>? _logSink;

    private readonly HashSet<string> _usedNonces = new(StringComparer.Ordinal);
    private readonly object _nonceLock = new();
    private long _activeRemoteSessionId;
    private int _isRunning;
    private bool _disposed;

    // Limitador de tasa por ventana deslizante de 1 segundo
    private long _rateWindowStartTicks;
    private int _commandsInCurrentWindow;

    public BrokerPipeServer(
        BrokerServerOptions options,
        BrokerAuthorizationController authzController,
        Action<string>? logSink = null)
        : this(
            options,
            BrokerDeploymentMode.Production,
            authzController,
            new Win32PipeClientVerifier(),
            Win32InputInjector.Instance,
            logSink)
    {
    }

    internal BrokerPipeServer(
        BrokerServerOptions options,
        BrokerDeploymentMode deploymentMode,
        BrokerAuthorizationController authzController,
        IPipeClientVerifier clientVerifier,
        IInputInjector inputInjector,
        Action<string>? logSink = null)
    {
        _options = options;
        _deploymentMode = deploymentMode;
        _authzController = authzController;
        _clientVerifier = clientVerifier;
        _inputCoordinator = new InputRecoveryCoordinator(inputInjector, logSink);
        _logSink = logSink;
    }

    public InputRecoveryCoordinator InputCoordinator => _inputCoordinator;
    public bool IsRunning => Volatile.Read(ref _isRunning) != 0;

    /// <summary>
    /// Valida condiciones de despliegue protegido antes de abrir el Named Pipe.
    /// En modo Production, falla cerrado si las rutas o ACLs no son seguras.
    /// </summary>
    public DeploymentValidationResult ValidateStartupConditions()
    {
        if (_deploymentMode == BrokerDeploymentMode.Production)
        {
            var brokerCheck = BrokerInstallationValidator.ValidateExecutableDeployment(
                _options.ExpectedBrokerExePath,
                BrokerInstallationValidator.DefaultProtectedInstallRoot,
                requireAclCheck: true);
            if (!brokerCheck.IsValid)
            {
                return brokerCheck;
            }

            var receiverCheck = BrokerInstallationValidator.ValidateExecutableDeployment(
                _options.ExpectedReceiverExePath,
                BrokerInstallationValidator.DefaultProtectedInstallRoot,
                requireAclCheck: true);
            if (!receiverCheck.IsValid)
            {
                return receiverCheck;
            }

            if (!_options.AllowSecureDesktop && !_clientVerifier.IsInteractiveDefaultDesktop(out string desktopName))
            {
                return new DeploymentValidationResult(
                    false,
                    "UNSUPPORTED_DESKTOP",
                    $"Escritorio actual no soportado ('{desktopName}'); solo se permite el escritorio interactivo 'Default'.");
            }
        }

        return new DeploymentValidationResult(true, "OK", "Condiciones de inicio validadas.");
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        DeploymentValidationResult startup = ValidateStartupConditions();
        if (!startup.IsValid)
        {
            Log($"[BROKER_SEGURIDAD] Inicio rechazado ({startup.ReasonCode}): {startup.Detail}");
            throw new InvalidOperationException($"Broker startup rejected: {startup.ReasonCode} - {startup.Detail}");
        }

        PipeSecurity pipeSecurity = BuildRestrictivePipeSecurity(_options.AuthorizedUserSid);
        Volatile.Write(ref _isRunning, 1);

        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                // FirstPipeInstance + maxNumberOfServerInstances=1: evita suplantación de endpoint (pipe squatting)
                // y limita estrictamente a un único cliente conectado simultáneamente.
                await using var pipeServer = NamedPipeServerStreamAcl.Create(
                    pipeName: _options.PipeName,
                    direction: PipeDirection.InOut,
                    maxNumberOfServerInstances: 1,
                    transmissionMode: PipeTransmissionMode.Byte,
                    options: PipeOptions.Asynchronous | PipeOptions.FirstPipeInstance,
                    inBufferSize: BrokerIpcProtocol.MaxMessageBytes * 2,
                    outBufferSize: BrokerIpcProtocol.MaxMessageBytes * 2,
                    pipeSecurity: pipeSecurity);

                await pipeServer.WaitForConnectionAsync(cancellationToken).ConfigureAwait(false);
                await HandleSingleClientAsync(pipeServer, cancellationToken).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            Volatile.Write(ref _isRunning, 0);
            _inputCoordinator.EndSession(Volatile.Read(ref _activeRemoteSessionId));
            Volatile.Write(ref _activeRemoteSessionId, 0);
        }
    }

    public static PipeSecurity BuildRestrictivePipeSecurity(string authorizedUserSid)
    {
        var security = new PipeSecurity();

        // Denegar explícitamente conexiones remotas de red (NetworkSid S-1-5-2) a nivel kernel
        var networkSid = new SecurityIdentifier(WellKnownSidType.NetworkSid, null);
        security.AddAccessRule(new PipeAccessRule(
            networkSid,
            PipeAccessRights.FullControl,
            AccessControlType.Deny));

        // Permitir SYSTEM y Administradores
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null),
            PipeAccessRights.FullControl,
            AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null),
            PipeAccessRights.FullControl,
            AccessControlType.Allow));

        // Permitir ReadWrite + CreateNewInstance al SID exacto del usuario autorizado (nunca Everyone ni Users)
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(authorizedUserSid),
            PipeAccessRights.ReadWrite | PipeAccessRights.CreateNewInstance,
            AccessControlType.Allow));

        return security;
    }

    private async Task HandleSingleClientAsync(NamedPipeServerStream pipe, CancellationToken serverToken)
    {
        try
        {
            // 1) Verificación Win32 del proceso cliente conectado
            VerifiedPipeClientIdentity clientId = _clientVerifier.VerifyConnectedClient(pipe);
            if (!clientId.IsVerified)
            {
                Log($"[BROKER_SEGURIDAD] Cliente IPC rechazado al verificar identidad: {clientId.FailureReason}");
                await WriteLineAsync(pipe, "BROKER_FAIL|CLIENT_VERIFY_FAILED", _options.AuthTimeout, serverToken);
                return;
            }

            // Verificar SID de usuario y sesión interactiva
            if (!string.Equals(clientId.UserSid, _options.AuthorizedUserSid, StringComparison.OrdinalIgnoreCase) ||
                clientId.WindowsSessionId != _options.AuthorizedWindowsSessionId)
            {
                Log($"[BROKER_SEGURIDAD] Cliente IPC de usuario/sesión no autorizados (sid={clientId.UserSid}, session={clientId.WindowsSessionId}).");
                await WriteLineAsync(pipe, "BROKER_FAIL|USER_OR_SESSION_MISMATCH", _options.AuthTimeout, serverToken);
                return;
            }

            // Verificar ruta exacta del ejecutable cliente
            if (!string.Equals(clientId.ExecutablePath, _options.ExpectedReceiverExePath, StringComparison.OrdinalIgnoreCase))
            {
                Log($"[BROKER_SEGURIDAD] Proceso cliente no autorizado: '{clientId.ExecutablePath}'.");
                await WriteLineAsync(pipe, "BROKER_FAIL|CLIENT_IDENTITY_MISMATCH", _options.AuthTimeout, serverToken);
                return;
            }

            // 2) Enviar desafío efímero de un solo uso
            string brokerSessionId = Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            string nonceB64 = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
            await WriteLineAsync(
                pipe,
                $"BROKER_CHALLENGE|{BrokerIpcProtocol.ProtocolVersion}|{brokerSessionId}|{nonceB64}",
                _options.AuthTimeout,
                serverToken);

            // 3) Leer respuesta de autenticación con timeout estricto
            string? authLine = await ReadBoundedLineAsync(pipe, BrokerIpcProtocol.MaxMessageBytes, _options.AuthTimeout, serverToken);
            if (string.IsNullOrWhiteSpace(authLine))
            {
                return;
            }

            string[] ap = authLine.Split('|');
            if (ap.Length != 5 ||
                !string.Equals(ap[0], "BROKER_AUTH", StringComparison.Ordinal) ||
                ap[1] != BrokerIpcProtocol.ProtocolVersion)
            {
                await WriteLineAsync(pipe, "BROKER_FAIL|MALFORMED_AUTH", _options.AuthTimeout, serverToken);
                return;
            }

            string clientInstanceId = ap[2].Trim();
            string grantId = ap[3].Trim();
            byte[] macBytes;
            try
            {
                macBytes = Convert.FromBase64String(ap[4].Trim());
            }
            catch (FormatException)
            {
                await WriteLineAsync(pipe, "BROKER_FAIL|MALFORMED_AUTH", _options.AuthTimeout, serverToken);
                return;
            }

            // Anti-replay de material de autenticación (nonce de un solo uso)
            lock (_nonceLock)
            {
                if (!_usedNonces.Add(nonceB64))
                {
                    return;
                }
            }

            if (!_authzController.TryValidateGrant(
                    grantId,
                    clientId.UserSid,
                    clientId.WindowsSessionId,
                    clientId.ExecutablePath,
                    out ElevatedAuthorizationGrant? grant,
                    out string grantFail) || grant is null)
            {
                Log($"[BROKER_SEGURIDAD] Autorización rechazada ({grantFail}).");
                await WriteLineAsync(pipe, $"BROKER_FAIL|{grantFail}", _options.AuthTimeout, serverToken);
                return;
            }

            byte[] transcript = BrokerIpcProtocol.BuildAuthTranscript(
                BrokerIpcProtocol.ProtocolVersion,
                brokerSessionId,
                nonceB64,
                clientInstanceId,
                grantId,
                clientId.UserSid,
                clientId.WindowsSessionId);

            if (!BrokerIpcProtocol.VerifyHmacFixedTime(grant.EphemeralSessionKey, transcript, macBytes))
            {
                Log("[BROKER_SEGURIDAD] HMAC de autenticación IPC inválido.");
                await WriteLineAsync(pipe, "BROKER_FAIL|INVALID_AUTH_MAC", _options.AuthTimeout, serverToken);
                return;
            }

            // Autenticación mutua: el servidor demuestra posesión de la clave efímera con un HMAC propio
            byte[] serverOkTranscript = BrokerIpcProtocol.BuildServerOkTranscript(
                BrokerIpcProtocol.ProtocolVersion,
                brokerSessionId,
                nonceB64,
                clientInstanceId,
                grantId);
            string serverOkMacB64 = Convert.ToBase64String(
                BrokerIpcProtocol.ComputeHmacSha256(grant.EphemeralSessionKey, serverOkTranscript));
            await WriteLineAsync(pipe, $"BROKER_OK|{brokerSessionId}|{serverOkMacB64}", _options.AuthTimeout, serverToken);
            Log($"[BROKER] Cliente IPC autenticado mutuamente (pid={clientId.ProcessId}, session={clientId.WindowsSessionId}).");

            // 4) Bucle principal de comandos acotados (máximo 1 comando pendiente; orden monotónico estricto)
            long lastSeq = 0;
            while (!serverToken.IsCancellationRequested && pipe.IsConnected)
            {
                string? line;
                try
                {
                    line = await ReadBoundedLineAsync(pipe, BrokerIpcProtocol.MaxMessageBytes, TimeSpan.FromSeconds(30), serverToken);
                }
                catch (InvalidDataException)
                {
                    await WriteLineAsync(pipe, "ERR|0|OVERSIZED", TimeSpan.FromSeconds(2), serverToken);
                    break;
                }
                catch (OperationCanceledException)
                {
                    break;
                }

                if (line is null)
                {
                    break;
                }

                if (!_authzController.IsCurrentlyAuthorized(out string authzErr))
                {
                    await WriteLineAsync(pipe, $"ERR|0|{authzErr}", TimeSpan.FromSeconds(2), serverToken);
                    break;
                }

                if (_deploymentMode == BrokerDeploymentMode.Production && !_clientVerifier.IsInteractiveDefaultDesktop(out _))
                {
                    await WriteLineAsync(pipe, "ERR|0|UNSUPPORTED_DESKTOP", TimeSpan.FromSeconds(2), serverToken);
                    break;
                }

                if (!BrokerIpcProtocol.TryParseCommand(line, out BrokerCommand cmd, out string parseErr))
                {
                    await WriteLineAsync(pipe, $"ERR|0|{parseErr}", TimeSpan.FromSeconds(2), serverToken);
                    continue;
                }

                if (cmd.SequenceNumber <= lastSeq)
                {
                    await WriteLineAsync(pipe, $"ERR|{cmd.SequenceNumber}|REPLAY_OR_ORDER", TimeSpan.FromSeconds(2), serverToken);
                    continue;
                }

                // Las operaciones esenciales de liberación/limpieza (UP, RELEASE_ALL, END_SESSION, PING)
                // nunca pueden ser bloqueadas por el limitador de tasa de movimiento de alta frecuencia.
                if (!BrokerIpcProtocol.IsEssentialCleanupCommand(cmd.Kind, cmd.ButtonOp) && !CheckRateLimit())
                {
                    await WriteLineAsync(pipe, $"ERR|{cmd.SequenceNumber}|RATE_LIMIT", TimeSpan.FromSeconds(2), serverToken);
                    continue;
                }

                lastSeq = cmd.SequenceNumber;
                string reply = ExecuteValidatedCommand(cmd, grant);
                await WriteLineAsync(pipe, reply, TimeSpan.FromSeconds(2), serverToken);
            }
        }
        catch (OperationCanceledException)
        {
        }
        catch (IOException)
        {
        }
        catch (InvalidDataException)
        {
        }
        finally
        {
            // Al cerrarse la conexión del receptor aprobado, liberar toda entrada sintética y terminar la sesión activa
            long endedSession = Interlocked.Exchange(ref _activeRemoteSessionId, 0);
            if (endedSession > 0)
            {
                _inputCoordinator.EndSession(endedSession);
            }
            else
            {
                _inputCoordinator.TryFlushPendingReleases("desconexión IPC");
            }
        }
    }

    private string ExecuteValidatedCommand(BrokerCommand cmd, ElevatedAuthorizationGrant grant)
    {
        switch (cmd.Kind)
        {
            case BrokerCommandKind.Ping:
                return $"OK|{cmd.SequenceNumber}|PONG";

            case BrokerCommandKind.BeginSession:
                long prev = Interlocked.Exchange(ref _activeRemoteSessionId, cmd.RemoteSessionId);
                if (prev > 0 && prev != cmd.RemoteSessionId)
                {
                    _inputCoordinator.EndSession(prev);
                }
                grant.BindRemoteDevice(cmd.TextPayload ?? "unknown");
                _inputCoordinator.BeginSession(cmd.RemoteSessionId);
                return $"OK|{cmd.SequenceNumber}|SESSION_STARTED";

            case BrokerCommandKind.EndSession:
                if (Volatile.Read(ref _activeRemoteSessionId) != cmd.RemoteSessionId)
                {
                    return $"ERR|{cmd.SequenceNumber}|STALE_SESSION";
                }
                int rel = _inputCoordinator.EndSession(cmd.RemoteSessionId);
                Interlocked.CompareExchange(ref _activeRemoteSessionId, 0, cmd.RemoteSessionId);
                grant.ClearRemoteDevice();
                return $"OK|{cmd.SequenceNumber}|SESSION_ENDED|{rel}";

            case BrokerCommandKind.ReleaseAll:
                int flushed = _inputCoordinator.TryFlushPendingReleases("ipc_release_all");
                long cur = Volatile.Read(ref _activeRemoteSessionId);
                if (cur > 0)
                {
                    flushed += _inputCoordinator.EndSession(cur);
                    _inputCoordinator.BeginSession(cur);
                }
                return $"OK|{cmd.SequenceNumber}|RELEASED|{flushed}";

            default:
                long activeSess = Volatile.Read(ref _activeRemoteSessionId);
                if (activeSess <= 0 || cmd.RemoteSessionId != activeSess)
                {
                    return $"ERR|{cmd.SequenceNumber}|STALE_SESSION";
                }
                return ExecuteInputCommand(cmd);
        }
    }

    private string ExecuteInputCommand(BrokerCommand cmd)
    {
        switch (cmd.Kind)
        {
            case BrokerCommandKind.Move:
            {
                InputInjectionResult res = _inputCoordinator.MoveCursorRelative(cmd.RemoteSessionId, cmd.DeltaX, cmd.DeltaY);
                return res.FullSuccess
                    ? $"OK|{cmd.SequenceNumber}|1|1|0"
                    : $"FAIL|{cmd.SequenceNumber}|{res.AcceptedCount}|{res.ExpectedCount}|{res.Win32Error}";
            }

            case BrokerCommandKind.Scroll:
            {
                InputInjectionResult res = _inputCoordinator.ScrollVertical(cmd.RemoteSessionId, cmd.DeltaY);
                return res.FullSuccess
                    ? $"OK|{cmd.SequenceNumber}|1|1|0"
                    : $"FAIL|{cmd.SequenceNumber}|{res.AcceptedCount}|{res.ExpectedCount}|{res.Win32Error}";
            }

            case BrokerCommandKind.Button:
            {
                bool ok;
                int err;
                switch (cmd.ButtonOp)
                {
                    case BrokerButtonOp.Down:
                        ok = _inputCoordinator.PressMouseButton(cmd.RemoteSessionId, cmd.Button, out err);
                        break;
                    case BrokerButtonOp.Up:
                        ok = _inputCoordinator.ReleaseMouseButton(cmd.RemoteSessionId, cmd.Button, out err);
                        break;
                    default:
                        ok = _inputCoordinator.ClickMouseButton(cmd.RemoteSessionId, cmd.Button, out err);
                        break;
                }
                return ok ? $"OK|{cmd.SequenceNumber}|1|1|0" : $"FAIL|{cmd.SequenceNumber}|0|1|{err}";
            }

            case BrokerCommandKind.VirtualKey:
            {
                bool ok = _inputCoordinator.SendVirtualKeyWithHeldAwareness(
                    cmd.RemoteSessionId,
                    cmd.TextPayload ?? string.Empty,
                    cmd.ModifierMask,
                    out int err);
                return ok
                    ? $"OK|{cmd.SequenceNumber}|2|2|0"
                    : $"FAIL|{cmd.SequenceNumber}|0|2|{err}";
            }

            case BrokerCommandKind.SetHeldModifiers:
            {
                bool ok = _inputCoordinator.SetHeldModifiers(cmd.RemoteSessionId, cmd.ModifierMask, out int err);
                return ok
                    ? $"OK|{cmd.SequenceNumber}|1|1|0"
                    : $"FAIL|{cmd.SequenceNumber}|0|1|{err}";
            }

            case BrokerCommandKind.Action:
            {
                if (!WindowsKeyboardInjector.TryBuildActionSteps(cmd.TextPayload ?? string.Empty, out KeyStrokeStep[] steps, out string label))
                {
                    return $"ERR|{cmd.SequenceNumber}|INVALID_ACTION";
                }
                bool ok = _inputCoordinator.SendKeySequence(
                    cmd.RemoteSessionId,
                    steps,
                    $"BROKER_{label}",
                    out uint accepted,
                    out uint expected,
                    out int err);
                return ok
                    ? $"OK|{cmd.SequenceNumber}|{accepted}|{expected}|0"
                    : $"FAIL|{cmd.SequenceNumber}|{accepted}|{expected}|{err}";
            }

            case BrokerCommandKind.UnicodeText:
            {
                bool ok = _inputCoordinator.SendUnicodeText(
                    cmd.RemoteSessionId,
                    cmd.TextPayload ?? string.Empty,
                    out uint accepted,
                    out uint expected,
                    out int err);
                return ok
                    ? $"OK|{cmd.SequenceNumber}|{accepted}|{expected}|0"
                    : $"FAIL|{cmd.SequenceNumber}|{accepted}|{expected}|{err}";
            }

            default:
                return $"ERR|{cmd.SequenceNumber}|UNKNOWN_COMMAND";
        }
    }

    private bool CheckRateLimit()
    {
        long now = Stopwatch.GetTimestamp();
        if (_rateWindowStartTicks == 0 || (now - _rateWindowStartTicks) >= Stopwatch.Frequency)
        {
            _rateWindowStartTicks = now;
            _commandsInCurrentWindow = 1;
            return true;
        }

        _commandsInCurrentWindow++;
        return _commandsInCurrentWindow <= _options.MaxCommandsPerSecond;
    }

    private static async Task<string?> ReadBoundedLineAsync(Stream stream, int maxBytes, TimeSpan timeout, CancellationToken ct)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct);
        linked.CancelAfter(timeout);

        var buffer = new byte[Math.Min(maxBytes + 2, 4200)];
        int count = 0;
        var oneByte = new byte[1];

        while (true)
        {
            int read = await stream.ReadAsync(oneByte.AsMemory(0, 1), linked.Token).ConfigureAwait(false);
            if (read == 0)
            {
                return count == 0 ? null : Encoding.UTF8.GetString(buffer, 0, count).TrimEnd('\r');
            }

            byte b = oneByte[0];
            if (b == (byte)'\n')
            {
                return Encoding.UTF8.GetString(buffer, 0, count).TrimEnd('\r');
            }

            if (count >= maxBytes)
            {
                throw new InvalidDataException("IPC message exceeded maximum allowed byte length.");
            }

            buffer[count++] = b;
        }
    }

    private static async Task WriteLineAsync(Stream stream, string line, TimeSpan timeout, CancellationToken ct)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct);
        linked.CancelAfter(timeout);
        byte[] bytes = Encoding.UTF8.GetBytes(line + "\n");
        await stream.WriteAsync(bytes, linked.Token).ConfigureAwait(false);
        await stream.FlushAsync(linked.Token).ConfigureAwait(false);
    }

    private void Log(string message) => _logSink?.Invoke(message);

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _authzController.RevokeActiveGrant();
        _inputCoordinator.Dispose();
    }
}
