using System.Diagnostics;
using System.Globalization;
using System.Runtime.Versioning;

namespace AndroidRemote.InputCore.Input;

/// <summary>
/// Operational state of the optional ESP32-S3 physical USB HID mouse movement backend (Phase D.5.2.3 Stage B).
/// </summary>
public enum Esp32MovementBackendState
{
    /// <summary>Default state: Standard Windows mouse movement is active; no serial port is opened.</summary>
    Disabled,

    /// <summary>Actively discovering and handshaking with the ESP32-S3 CH343 serial interface.</summary>
    Activating,

    /// <summary>Verified ESP32-S3 CH343 link is open and exclusively owns relative mouse movement.</summary>
    Active,

    /// <summary>Serial error, timeout, or disconnect triggered immediate automatic fallback to Standard.</summary>
    FallbackToStandard
}

/// <summary>
/// Configuration parameters for <see cref="Esp32MouseMovementBackend"/>.
/// </summary>
public sealed record Esp32MovementBackendOptions
{
    public const int DefaultBaudRate = 115200;
    public const double DefaultMaxPendingMagnitude = 4096.0;
    public static readonly TimeSpan DefaultActivationTimeout = TimeSpan.FromMilliseconds(2000);
    public static readonly TimeSpan DefaultCommandIoTimeout = TimeSpan.FromMilliseconds(350);
    public static readonly TimeSpan DefaultMinPacketInterval = TimeSpan.FromMilliseconds(4);
    public const int DefaultMaxStrayReplyLines = 4;

    public int BaudRate { get; init; } = DefaultBaudRate;
    public double MaxPendingMagnitude { get; init; } = DefaultMaxPendingMagnitude;
    public TimeSpan ActivationTimeout { get; init; } = DefaultActivationTimeout;
    public TimeSpan CommandIoTimeout { get; init; } = DefaultCommandIoTimeout;
    public TimeSpan MinPacketInterval { get; init; } = DefaultMinPacketInterval;
    public int MaxStrayReplyLines { get; init; } = DefaultMaxStrayReplyLines;
}

/// <summary>
/// Immutable status snapshot of <see cref="Esp32MouseMovementBackend"/> for UI and diagnostics.
/// Note: <see cref="UartAcknowledgedPackets"/> counts firmware UART acknowledgements (<c>OK|MOUSE_MOVE</c>),
/// which confirm UART reception and parsing — NOT guaranteed USB HID endpoint delivery to Windows.
/// </summary>
public sealed record Esp32MovementBackendSnapshot(
    Esp32MovementBackendState State,
    string? ActivePortName,
    string? FirmwareVersion,
    bool MountedAtActivation,
    long CoalescedInputEvents,
    long UartAcknowledgedPackets,
    string? LastError);

/// <summary>
/// Minimal movement routing contract consumed by <c>BrokerFallbackInputAdapter</c>.
/// Guarantees exclusive ownership of each relative movement delta: if <see cref="TryEnqueueMove"/>
/// returns <c>true</c>, the caller must NOT also inject the delta via the Standard backend.
/// </summary>
public interface IEsp32MouseMovementRouter
{
    bool IsMovementActive { get; }
    bool TryEnqueueMove(double dx, double dy);
    void ResetPendingMovement();
}

/// <summary>
/// Thread-safe, O(1) bounded movement coalescer with fractional remainder preservation and
/// exact displacement fragmentation into HID signed 8-bit steps (<c>-127..+127</c>).
/// Never creates an unbounded queue of individual movement events.
/// </summary>
public sealed class Esp32MouseMoveCoalescer
{
    public const int MaxStepPerPacket = 127;

    private readonly object _lock = new();
    private readonly double _maxPendingMagnitude;
    private double _pendingX;
    private double _pendingY;
    private long _coalescedInputCount;

    public Esp32MouseMoveCoalescer(double maxPendingMagnitude = Esp32MovementBackendOptions.DefaultMaxPendingMagnitude)
    {
        if (double.IsNaN(maxPendingMagnitude) || double.IsInfinity(maxPendingMagnitude) || maxPendingMagnitude < MaxStepPerPacket)
            throw new ArgumentOutOfRangeException(nameof(maxPendingMagnitude), "Must be finite and >= 127.");

        _maxPendingMagnitude = maxPendingMagnitude;
    }

    public long CoalescedInputCount
    {
        get { lock (_lock) return _coalescedInputCount; }
    }

    public (double PendingX, double PendingY) GetPendingRemainder()
    {
        lock (_lock) return (_pendingX, _pendingY);
    }

    /// <summary>
    /// Coalesces a relative movement delta into the bounded accumulator, preserving fractional remainders.
    /// Returns true if at least one integer step (<c>|x| &gt;= 1</c> or <c>|y| &gt;= 1</c>) is ready to transmit.
    /// </summary>
    public bool AddDelta(double dx, double dy)
    {
        if (double.IsNaN(dx) || double.IsInfinity(dx) || double.IsNaN(dy) || double.IsInfinity(dy))
            return false;

        if (dx == 0.0 && dy == 0.0)
            return false;

        lock (_lock)
        {
            _pendingX = Math.Clamp(_pendingX + dx, -_maxPendingMagnitude, _maxPendingMagnitude);
            _pendingY = Math.Clamp(_pendingY + dy, -_maxPendingMagnitude, _maxPendingMagnitude);
            _coalescedInputCount++;

            return Math.Abs(_pendingX) >= 1.0 || Math.Abs(_pendingY) >= 1.0;
        }
    }

    public bool AddDelta(int dx, int dy) => AddDelta((double)dx, (double)dy);

    /// <summary>
    /// Extracts the next HID-safe packet (<c>-127..+127</c> per axis) while conserving both
    /// remaining integer displacement and exact fractional remainders.
    /// </summary>
    public bool TryDequeuePacket(out sbyte stepX, out sbyte stepY)
    {
        lock (_lock)
        {
            int intX = (int)Math.Truncate(_pendingX);
            int intY = (int)Math.Truncate(_pendingY);

            if (intX == 0 && intY == 0)
            {
                stepX = 0;
                stepY = 0;
                return false;
            }

            int clampedX = Math.Clamp(intX, -MaxStepPerPacket, MaxStepPerPacket);
            int clampedY = Math.Clamp(intY, -MaxStepPerPacket, MaxStepPerPacket);

            _pendingX -= clampedX;
            _pendingY -= clampedY;

            stepX = (sbyte)clampedX;
            stepY = (sbyte)clampedY;
            return true;
        }
    }

    /// <summary>
    /// Clears all pending displacement and fractional remainders (used on disconnect, disable, or fallback).
    /// </summary>
    public void Reset()
    {
        lock (_lock)
        {
            _pendingX = 0.0;
            _pendingY = 0.0;
        }
    }

    /// <summary>
    /// Pure deterministic helper that fragments an integer displacement into a sequence of
    /// <c>[-127, +127]</c> packets whose sum equals <c>(dx, dy)</c>.
    /// </summary>
    public static IReadOnlyList<(sbyte Dx, sbyte Dy)> FragmentDelta(int dx, int dy)
    {
        if (dx == 0 && dy == 0)
            return Array.Empty<(sbyte, sbyte)>();

        var packets = new List<(sbyte, sbyte)>();
        int remX = dx;
        int remY = dy;
        while (remX != 0 || remY != 0)
        {
            int sx = Math.Clamp(remX, -MaxStepPerPacket, MaxStepPerPacket);
            int sy = Math.Clamp(remY, -MaxStepPerPacket, MaxStepPerPacket);
            packets.Add(((sbyte)sx, (sbyte)sy));
            remX -= sx;
            remY -= sy;
        }

        return packets;
    }
}

/// <summary>
/// Optional experimental ESP32-S3 physical USB HID mouse movement backend (Phase D.5.2.3 Stage B).
/// <para>
/// - Inactive by default (Standard Windows <c>SendInput</c> remains default).
/// - Reuses Stage A CH343 discovery (<c>VID_1A86&amp;PID_55D3</c>) and exclusive Win32 serial channel.
/// - Sends strictly <c>MOUSE_MOVE|dx|dy</c> (<c>-127..+127</c>) on a dedicated asynchronous worker thread
///   so TLS network reads and WinForms UI threads are never blocked by serial I/O.
/// - Immediately falls back to Standard on any serial disconnect, timeout, or protocol error.
/// - Treats <c>OK|MOUSE_MOVE</c> strictly as UART command acknowledgement, not guaranteed USB HID delivery.
/// </para>
/// </summary>
public sealed class Esp32MouseMovementBackend : IEsp32MouseMovementRouter, IDisposable
{
    public const string ExpectedMoveAck = "OK|MOUSE_MOVE";

    private readonly IEsp32SerialPortEnumerator _enumerator;
    private readonly IEsp32SerialChannelFactory _channelFactory;
    private readonly Esp32MovementBackendOptions _options;
    private readonly Action<string>? _logSink;
    private readonly Esp32MouseMoveCoalescer _coalescer;

    private readonly object _stateLock = new();
    private readonly SemaphoreSlim _workSignal = new(0, 1);

    private Esp32MovementBackendState _state = Esp32MovementBackendState.Disabled;
    private IEsp32SerialChannel? _channel;
    private CancellationTokenSource? _workerCts;
    private Task? _workerTask;
    private string? _activePortName;
    private string? _firmwareVersion;
    private bool _mountedAtActivation;
    private long _uartAckCount;
    private string? _lastError;
    private int _disposed;

    public event Action<Esp32MovementBackendSnapshot>? StatusChanged;

    [SupportedOSPlatform("windows")]
    public Esp32MouseMovementBackend(
        Action<string>? logSink = null,
        Esp32MovementBackendOptions? options = null)
        : this(
            new WindowsCh343SerialPortEnumerator(),
            new Win32Esp32SerialChannelFactory(),
            logSink,
            options)
    {
    }

    public Esp32MouseMovementBackend(
        IEsp32SerialPortEnumerator enumerator,
        IEsp32SerialChannelFactory channelFactory,
        Action<string>? logSink = null,
        Esp32MovementBackendOptions? options = null)
    {
        _enumerator = enumerator ?? throw new ArgumentNullException(nameof(enumerator));
        _channelFactory = channelFactory ?? throw new ArgumentNullException(nameof(channelFactory));
        _logSink = logSink;
        _options = options ?? new Esp32MovementBackendOptions();
        _coalescer = new Esp32MouseMoveCoalescer(_options.MaxPendingMagnitude);
    }

    public bool IsMovementActive
    {
        get
        {
            lock (_stateLock)
                return _disposed == 0 && _state == Esp32MovementBackendState.Active && _channel is not null;
        }
    }

    public Esp32MovementBackendSnapshot GetSnapshot()
    {
        lock (_stateLock)
        {
            return new Esp32MovementBackendSnapshot(
                State: _state,
                ActivePortName: _activePortName,
                FirmwareVersion: _firmwareVersion,
                MountedAtActivation: _mountedAtActivation,
                CoalescedInputEvents: _coalescer.CoalescedInputCount,
                UartAcknowledgedPackets: Interlocked.Read(ref _uartAckCount),
                LastError: _lastError);
        }
    }

    /// <summary>
    /// Explicitly activates experimental ESP32-S3 HID mouse movement by discovering an active CH343 port,
    /// opening it exclusively (115200 8N1, DTR=false, RTS=false), verifying <c>PING</c>-&gt;<c>PONG</c> and
    /// <c>STATUS</c> (<c>mounted=1</c>), and starting the background serial worker.
    /// </summary>
    public async Task<bool> EnableAsync(CancellationToken cancellationToken = default)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);

        lock (_stateLock)
        {
            if (_state == Esp32MovementBackendState.Active)
                return true;
            if (_state == Esp32MovementBackendState.Activating)
                return false;

            _state = Esp32MovementBackendState.Activating;
            _lastError = null;
        }
        NotifyStatusChanged();

        using var activationCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        activationCts.CancelAfter(_options.ActivationTimeout);
        CancellationToken token = activationCts.Token;

        try
        {
            IReadOnlyList<Esp32SerialPortCandidate> candidates = await Task.Run(
                () => _enumerator.EnumerateActiveCandidates(),
                token).ConfigureAwait(false);

            if (candidates.Count == 0)
            {
                FailActivation("No se detectaron puertos CH343 activos (VID_1A86&PID_55D3).");
                return false;
            }

            string lastFailure = "Ningún candidato CH343 completó el handshake PING/STATUS.";

            foreach (Esp32SerialPortCandidate candidate in candidates)
            {
                token.ThrowIfCancellationRequested();

                IEsp32SerialChannel? opened = null;
                try
                {
                    opened = await Task.Run(
                        () => _channelFactory.OpenExclusive(candidate.PortName, _options.BaudRate, _options.CommandIoTimeout),
                        token).ConfigureAwait(false);

                    await opened.WriteLineAsync(Esp32ProtocolParser.PingCommand, token).ConfigureAwait(false);
                    string? pong = await ReadMatchingLineAsync(opened, Esp32ProtocolParser.IsPongResponse, token)
                        .ConfigureAwait(false);
                    if (pong is null)
                    {
                        lastFailure = $"{candidate.PortName}: sin respuesta PONG.";
                        opened.Dispose();
                        continue;
                    }

                    await opened.WriteLineAsync(Esp32ProtocolParser.StatusCommand, token).ConfigureAwait(false);
                    Esp32StatusSnapshot? snapshot = null;
                    string parseErr = "sin respuesta STATUS.";

                    await ReadMatchingLineAsync(
                        opened,
                        line =>
                        {
                            if (!line.TrimStart().StartsWith("STATUS|", StringComparison.Ordinal))
                                return false;
                            if (Esp32ProtocolParser.TryParseStatusLine(line, out Esp32StatusSnapshot? s, out string e))
                            {
                                snapshot = s;
                                return true;
                            }
                            parseErr = e;
                            return true;
                        },
                        token).ConfigureAwait(false);

                    if (snapshot is null)
                    {
                        lastFailure = $"{candidate.PortName}: {parseErr}";
                        opened.Dispose();
                        continue;
                    }

                    if (!snapshot.IsMounted)
                    {
                        lastFailure = $"{candidate.PortName}: USB HID no montado (mounted=0). Conecta primero USB-C derecho y luego USB-C izquierdo.";
                        opened.Dispose();
                        continue;
                    }

                    // Verified mounted ESP32-S3! Transition atomically to Active and start worker.
                    var workerCts = new CancellationTokenSource();
                    lock (_stateLock)
                    {
                        if (_disposed != 0 || _state != Esp32MovementBackendState.Activating)
                        {
                            opened.Dispose();
                            workerCts.Dispose();
                            return false;
                        }

                        _coalescer.Reset();
                        Interlocked.Exchange(ref _uartAckCount, 0);
                        _channel = opened;
                        _workerCts = workerCts;
                        _activePortName = candidate.PortName;
                        _firmwareVersion = snapshot.FirmwareVersion;
                        _mountedAtActivation = snapshot.IsMounted;
                        _lastError = null;
                        _state = Esp32MovementBackendState.Active;
                        _workerTask = Task.Run(() => RunWorkerLoopAsync(opened, workerCts.Token));
                    }

                    _logSink?.Invoke($"[ESP32-HID] Movimiento experimental activado en {candidate.PortName} (fw={snapshot.FirmwareVersion}, mounted=1).");
                    NotifyStatusChanged();
                    return true;
                }
                catch (OperationCanceledException)
                {
                    opened?.Dispose();
                    throw;
                }
                catch (Exception ex)
                {
                    lastFailure = $"{candidate.PortName}: {ex.Message}";
                    opened?.Dispose();
                }
            }

            FailActivation(lastFailure);
            return false;
        }
        catch (OperationCanceledException)
        {
            FailActivation("Activación cancelada o tiempo de espera agotado.");
            return false;
        }
        catch (Exception ex)
        {
            FailActivation(ex.Message);
            return false;
        }
    }

    /// <summary>
    /// Manually returns mouse movement to the default Standard Windows backend and closes the serial port cleanly.
    /// </summary>
    public void Disable(string reason = "Retorno manual a Estándar")
    {
        IEsp32SerialChannel? channelToDispose;
        CancellationTokenSource? ctsToCancel;
        bool changed;

        lock (_stateLock)
        {
            changed = _state != Esp32MovementBackendState.Disabled || _channel is not null;
            _state = Esp32MovementBackendState.Disabled;
            _activePortName = null;
            _firmwareVersion = null;
            _mountedAtActivation = false;
            _lastError = null;
            channelToDispose = _channel;
            _channel = null;
            ctsToCancel = _workerCts;
            _workerCts = null;
            _workerTask = null;
            _coalescer.Reset();
        }

        SafeStopWorkerAndChannel(ctsToCancel, channelToDispose);

        if (changed)
        {
            _logSink?.Invoke($"[ESP32-HID] Desactivado ({reason}). Movimiento de mouse en modo Estándar.");
            NotifyStatusChanged();
        }
    }

    /// <summary>
    /// Non-blocking O(1) movement submission called from the authenticated receiver input path.
    /// Returns <c>true</c> if and only if the ESP32 backend is currently active and accepted exclusive ownership.
    /// Returns <c>false</c> when inactive or in fallback so the caller routes immediately to Standard.
    /// </summary>
    public bool TryEnqueueMove(double dx, double dy)
    {
        if (Volatile.Read(ref _disposed) != 0)
            return false;

        lock (_stateLock)
        {
            if (_state != Esp32MovementBackendState.Active || _channel is null)
                return false;

            if (_coalescer.AddDelta(dx, dy))
            {
                SignalWorker();
            }

            return true;
        }
    }

    public bool TryEnqueueMove(int dx, int dy) => TryEnqueueMove((double)dx, (double)dy);

    public void ResetPendingMovement()
    {
        _coalescer.Reset();
    }

    private void SignalWorker()
    {
        try
        {
            if (_workSignal.CurrentCount == 0)
            {
                _workSignal.Release();
            }
        }
        catch (SemaphoreFullException)
        {
            // Already signaled; bounded to 1.
        }
        catch (ObjectDisposedException)
        {
        }
    }

    private async Task RunWorkerLoopAsync(IEsp32SerialChannel channel, CancellationToken ct)
    {
        long lastSendTimestamp = 0;
        long minIntervalTicks = (long)(_options.MinPacketInterval.TotalSeconds * Stopwatch.Frequency);

        try
        {
            while (!ct.IsCancellationRequested)
            {
                await _workSignal.WaitAsync(ct).ConfigureAwait(false);

                while (!ct.IsCancellationRequested && _coalescer.TryDequeuePacket(out sbyte stepX, out sbyte stepY))
                {
                    if (minIntervalTicks > 0 && lastSendTimestamp > 0)
                    {
                        long elapsedTicks = Stopwatch.GetTimestamp() - lastSendTimestamp;
                        if (elapsedTicks < minIntervalTicks)
                        {
                            double remainingMs = (minIntervalTicks - elapsedTicks) * 1000.0 / Stopwatch.Frequency;
                            if (remainingMs >= 1.0)
                            {
                                await Task.Delay(TimeSpan.FromMilliseconds(remainingMs), ct).ConfigureAwait(false);
                            }
                        }
                    }

                    string cmd = string.Create(CultureInfo.InvariantCulture, $"MOUSE_MOVE|{stepX}|{stepY}");
                    await channel.WriteLineAsync(cmd, ct).ConfigureAwait(false);

                    bool acked = await ReadMoveAckAsync(channel, ct).ConfigureAwait(false);
                    lastSendTimestamp = Stopwatch.GetTimestamp();

                    if (!acked)
                    {
                        TripFallback(channel, "Sin confirmación UART OK|MOUSE_MOVE (timeout o respuesta de error).");
                        return;
                    }

                    // Note: OK|MOUSE_MOVE confirms UART parsing on ESP32-S3, NOT guaranteed USB HID host delivery.
                    Interlocked.Increment(ref _uartAckCount);
                }
            }
        }
        catch (OperationCanceledException)
        {
            // Normal disable/dispose cancellation.
        }
        catch (Exception ex)
        {
            TripFallback(channel, $"Error serie en movimiento ESP32-S3: {ex.Message}");
        }
    }

    private async Task<bool> ReadMoveAckAsync(IEsp32SerialChannel channel, CancellationToken ct)
    {
        int maxLines = Math.Max(1, _options.MaxStrayReplyLines);
        for (int i = 0; i < maxLines; i++)
        {
            string? line = await channel.ReadLineAsync(_options.CommandIoTimeout, ct).ConfigureAwait(false);
            if (line is null)
                return false;

            string trimmed = line.Trim();
            if (string.Equals(trimmed, ExpectedMoveAck, StringComparison.Ordinal))
                return true;

            if (trimmed.StartsWith("ERR|", StringComparison.Ordinal))
                return false;
        }

        return false;
    }

    private async Task<string?> ReadMatchingLineAsync(
        IEsp32SerialChannel channel,
        Func<string, bool> predicate,
        CancellationToken ct)
    {
        int maxLines = Math.Max(1, Esp32DiagnosticOptions.DefaultMaxNoiseLinesPerCommand);
        for (int i = 0; i < maxLines; i++)
        {
            ct.ThrowIfCancellationRequested();
            string? line = await channel.ReadLineAsync(_options.CommandIoTimeout, ct).ConfigureAwait(false);
            if (line is null)
                return null;

            if (predicate(line))
                return line;
        }

        return null;
    }

    private void FailActivation(string error)
    {
        lock (_stateLock)
        {
            if (_state == Esp32MovementBackendState.Activating)
            {
                _state = Esp32MovementBackendState.FallbackToStandard;
                _activePortName = null;
                _firmwareVersion = null;
                _mountedAtActivation = false;
                _lastError = error;
            }
        }

        _logSink?.Invoke($"[ESP32-HID] No se pudo activar el movimiento experimental: {error}");
        NotifyStatusChanged();
    }

    private void TripFallback(IEsp32SerialChannel failingChannel, string reason)
    {
        IEsp32SerialChannel? channelToDispose = null;
        CancellationTokenSource? ctsToCancel = null;
        bool tripped = false;

        lock (_stateLock)
        {
            if (ReferenceEquals(_channel, failingChannel) && _state == Esp32MovementBackendState.Active)
            {
                _state = Esp32MovementBackendState.FallbackToStandard;
                _lastError = reason;
                _activePortName = null;
                _firmwareVersion = null;
                _mountedAtActivation = false;
                channelToDispose = _channel;
                _channel = null;
                ctsToCancel = _workerCts;
                _workerCts = null;
                _workerTask = null;
                _coalescer.Reset();
                tripped = true;
            }
        }

        if (tripped)
        {
            SafeStopWorkerAndChannel(ctsToCancel, channelToDispose);
            _logSink?.Invoke($"[ESP32-HID] Respaldo inmediato a Estándar: {reason}");
            NotifyStatusChanged();
        }
    }

    private static void SafeStopWorkerAndChannel(CancellationTokenSource? cts, IEsp32SerialChannel? channel)
    {
        try { cts?.Cancel(); } catch { }
        try { channel?.Dispose(); } catch { }
        try { cts?.Dispose(); } catch { }
    }

    private void NotifyStatusChanged()
    {
        Action<Esp32MovementBackendSnapshot>? handler = StatusChanged;
        if (handler is null) return;
        try
        {
            handler(GetSnapshot());
        }
        catch
        {
            // Never let UI listener exceptions break backend state transitions.
        }
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0)
            return;

        Disable("Dispose");
        try { _workSignal.Dispose(); } catch { }
    }
}
