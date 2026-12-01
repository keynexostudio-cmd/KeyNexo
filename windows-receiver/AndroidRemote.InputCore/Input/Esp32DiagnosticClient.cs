using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace AndroidRemote.InputCore.Input;

/// <summary>
/// Configuration options for isolated ESP32-S3 serial diagnostics (Phase D.5.2.3 Stage A).
/// </summary>
public sealed record Esp32DiagnosticOptions
{
    public const int DefaultBaudRate = 115200;
    public static readonly TimeSpan DefaultPerPortTimeout = TimeSpan.FromMilliseconds(1500);
    public static readonly TimeSpan DefaultIoStepTimeout = TimeSpan.FromMilliseconds(500);
    public const int DefaultMaxNoiseLinesPerCommand = 8;

    public int BaudRate { get; init; } = DefaultBaudRate;
    public TimeSpan PerPortTimeout { get; init; } = DefaultPerPortTimeout;
    public TimeSpan IoStepTimeout { get; init; } = DefaultIoStepTimeout;
    public int MaxNoiseLinesPerCommand { get; init; } = DefaultMaxNoiseLinesPerCommand;
}

/// <summary>
/// Outcome of probing a single COM port candidate with <c>PING</c> and <c>STATUS</c>.
/// </summary>
public enum Esp32ProbeOutcome
{
    /// <summary>Port responded with <c>PONG</c> and a valid <c>STATUS</c> (mounted=1 and neutral HID state).</summary>
    VerifiedReady,

    /// <summary>Port responded with <c>PONG</c> and a valid <c>STATUS</c>, but HID is not mounted or not neutral.</summary>
    VerifiedNotReady,

    /// <summary>Could not open the port exclusively (e.g. busy / in use by another process or access denied).</summary>
    OpenFailed,

    /// <summary>Port opened, but did not respond with <c>PONG</c> within the bounded timeout.</summary>
    PingFailed,

    /// <summary>Port responded with <c>PONG</c>, but <c>STATUS</c> failed or was malformed.</summary>
    StatusFailed,

    /// <summary>Probe was cancelled via <see cref="CancellationToken"/>.</summary>
    Cancelled
}

/// <summary>
/// Per-candidate diagnostic result produced by <see cref="Esp32DiagnosticClient"/>.
/// </summary>
public sealed record Esp32PortProbeResult(
    string PortName,
    Esp32ProbeOutcome Outcome,
    bool PongReceived,
    Esp32StatusSnapshot? Status,
    string Detail,
    TimeSpan Elapsed);

/// <summary>
/// Aggregated result of automatic CH343 discovery and handshake probing across all active candidates.
/// </summary>
public sealed record Esp32DiscoveryReport(
    bool FoundVerifiedDevice,
    Esp32PortProbeResult? SelectedDevice,
    IReadOnlyList<Esp32SerialPortCandidate> DiscoveredCandidates,
    IReadOnlyList<Esp32PortProbeResult> ProbeAttempts,
    string Summary);

/// <summary>
/// Minimal line-oriented serial channel abstraction for deterministic unit testing and safe Win32 I/O.
/// </summary>
public interface IEsp32SerialChannel : IDisposable
{
    string PortName { get; }
    Task WriteLineAsync(string line, CancellationToken cancellationToken);
    Task<string?> ReadLineAsync(TimeSpan timeout, CancellationToken cancellationToken);
}

/// <summary>
/// Opens an exclusive serial channel configured for 115200 8N1, no hardware flow control, DTR=false, RTS=false.
/// </summary>
public interface IEsp32SerialChannelFactory
{
    IEsp32SerialChannel OpenExclusive(string portName, int baudRate, TimeSpan ioTimeout);
}

/// <summary>
/// Pure Win32 (<c>kernel32.dll</c>) exclusive serial channel implementation with zero external NuGet dependencies.
/// <para>
/// Configures <c>115200 8N1</c>, disables hardware/software flow control, sets <c>DTR_CONTROL_DISABLE</c> and
/// <c>RTS_CONTROL_DISABLE</c> in the Win32 <c>DCB</c>, explicitly calls <c>EscapeCommFunction(CLRDTR/CLRRTS)</c>,
/// and purges stale RX/TX buffers.
/// </para>
/// <para>
/// <b>Opening-time line transition note (Windows CH343):</b> During <c>CreateFileW</c> (<c>IRP_MJ_CREATE</c>),
/// the Windows CH343 driver may briefly transition DTR or RTS to its driver-default idle state before user-mode
/// <c>SetCommState</c> and <c>EscapeCommFunction</c> execute. On ESP32-S3 devkits with an auto-reset transistor
/// network wired to DTR/RTS, that opening-time transition cannot be prevented from user mode alone; this channel
/// immediately forces both lines low and purges RX noise, while <see cref="Esp32DiagnosticClient"/> tolerates
/// bounded non-protocol boot log lines before failing the handshake.
/// </para>
/// </summary>
[SupportedOSPlatform("windows")]
public sealed class Win32Esp32SerialChannel : IEsp32SerialChannel
{
    private const uint GenericRead = 0x80000000;
    private const uint GenericWrite = 0x40000000;
    private const uint OpenExisting = 3;
    private const uint FileAttributeNormal = 0x00000080;

    private const uint ClrDtr = 6;
    private const uint ClrRts = 4;
    private const uint PurgeTxAbort = 0x0001;
    private const uint PurgeRxAbort = 0x0002;
    private const uint PurgeTxClear = 0x0004;
    private const uint PurgeRxClear = 0x0008;

    private const byte NoParity = 0;
    private const byte OneStopBit = 0;

    // DCB bit flags: fBinary = 1 (bit 0); all flow control and DTR/RTS control bits = 0 (DISABLE).
    private const uint DcbFlagsBinaryNoFlowNoDtrNoRts = 0x00000001;

    private const int MaxLineBytes = 256;

    private SafeFileHandle? _handle;
    private int _disposed;

    public string PortName { get; }

    private Win32Esp32SerialChannel(string portName, SafeFileHandle handle)
    {
        PortName = portName;
        _handle = handle;
    }

    public static Win32Esp32SerialChannel OpenExclusive(string portName, int baudRate, TimeSpan ioTimeout)
    {
        if (string.IsNullOrWhiteSpace(portName))
            throw new ArgumentException("COM port name is required.", nameof(portName));

        string normalized = portName.Trim().ToUpperInvariant();
        string devicePath = normalized.StartsWith(@"\\.\", StringComparison.Ordinal)
            ? normalized
            : @"\\.\" + normalized;

        SafeFileHandle handle = CreateFileW(
            devicePath,
            GenericRead | GenericWrite,
            dwShareMode: 0, // Exclusive access: fail if another process holds the port.
            IntPtr.Zero,
            OpenExisting,
            FileAttributeNormal,
            IntPtr.Zero);

        if (handle.IsInvalid)
        {
            int err = Marshal.GetLastWin32Error();
            handle.Dispose();
            throw new Win32Exception(err, $"Failed to open {normalized} exclusively (Win32 error {err}).");
        }

        try
        {
            var dcb = new Dcb { DCBlength = (uint)Marshal.SizeOf<Dcb>() };
            if (!GetCommState(handle, ref dcb))
            {
                int err = Marshal.GetLastWin32Error();
                throw new Win32Exception(err, $"GetCommState failed on {normalized} (Win32 error {err}).");
            }

            dcb.BaudRate = (uint)baudRate;
            dcb.ByteSize = 8;
            dcb.Parity = NoParity;
            dcb.StopBits = OneStopBit;
            dcb.Flags = DcbFlagsBinaryNoFlowNoDtrNoRts;

            if (!SetCommState(handle, ref dcb))
            {
                int err = Marshal.GetLastWin32Error();
                throw new Win32Exception(err, $"SetCommState failed on {normalized} (Win32 error {err}).");
            }

            // Explicitly de-assert DTR and RTS immediately after SetCommState.
            EscapeCommFunction(handle, ClrDtr);
            EscapeCommFunction(handle, ClrRts);

            uint writeTimeoutMs = (uint)Math.Clamp((int)ioTimeout.TotalMilliseconds, 100, 5000);
            var timeouts = new CommTimeouts
            {
                // Short bounded read slice so CancellationToken is checked promptly without blocking UI/worker threads.
                ReadIntervalTimeout = 50,
                ReadTotalTimeoutMultiplier = 0,
                ReadTotalTimeoutConstant = 100,
                WriteTotalTimeoutMultiplier = 0,
                WriteTotalTimeoutConstant = writeTimeoutMs
            };

            if (!SetCommTimeouts(handle, ref timeouts))
            {
                int err = Marshal.GetLastWin32Error();
                throw new Win32Exception(err, $"SetCommTimeouts failed on {normalized} (Win32 error {err}).");
            }

            PurgeComm(handle, PurgeRxAbort | PurgeTxAbort | PurgeRxClear | PurgeTxClear);
            return new Win32Esp32SerialChannel(normalized, handle);
        }
        catch
        {
            handle.Dispose();
            throw;
        }
    }

    public Task WriteLineAsync(string line, CancellationToken cancellationToken)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        cancellationToken.ThrowIfCancellationRequested();

        byte[] payload = Encoding.ASCII.GetBytes(line.TrimEnd('\r', '\n') + "\n");

        return Task.Run(() =>
        {
            cancellationToken.ThrowIfCancellationRequested();
            SafeFileHandle handle = GetActiveHandle();

            if (!WriteFile(handle, payload, (uint)payload.Length, out uint written, IntPtr.Zero) ||
                written != payload.Length)
            {
                int err = Marshal.GetLastWin32Error();
                throw new IOException($"Serial write failed on {PortName} (wrote {written}/{payload.Length}, Win32 error {err}).");
            }
        }, cancellationToken);
    }

    public Task<string?> ReadLineAsync(TimeSpan timeout, CancellationToken cancellationToken)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        cancellationToken.ThrowIfCancellationRequested();

        return Task.Run<string?>(() =>
        {
            SafeFileHandle handle = GetActiveHandle();
            var sw = Stopwatch.StartNew();
            var buffer = new byte[MaxLineBytes];
            int count = 0;
            var singleByte = new byte[1];

            while (sw.Elapsed < timeout)
            {
                cancellationToken.ThrowIfCancellationRequested();

                if (!ReadFile(handle, singleByte, 1, out uint bytesRead, IntPtr.Zero))
                {
                    int err = Marshal.GetLastWin32Error();
                    throw new IOException($"Serial read failed on {PortName} (Win32 error {err}).");
                }

                if (bytesRead == 0)
                    continue;

                byte b = singleByte[0];
                if (b == (byte)'\r')
                    continue;

                if (b == (byte)'\n')
                {
                    if (count == 0)
                        continue; // Skip blank line

                    return Encoding.ASCII.GetString(buffer, 0, count);
                }

                if (count < MaxLineBytes)
                {
                    buffer[count++] = b;
                }
                else
                {
                    // Bounded line protection: flush oversized garbage line and return what was collected.
                    return Encoding.ASCII.GetString(buffer, 0, count);
                }
            }

            return count > 0 ? Encoding.ASCII.GetString(buffer, 0, count) : null;
        }, cancellationToken);
    }

    private SafeFileHandle GetActiveHandle()
    {
        SafeFileHandle? handle = _handle;
        if (Volatile.Read(ref _disposed) != 0 || handle is null || handle.IsInvalid || handle.IsClosed)
            throw new ObjectDisposedException(nameof(Win32Esp32SerialChannel));

        return handle;
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0)
            return;

        SafeFileHandle? handle = Interlocked.Exchange(ref _handle, null);
        if (handle is not null && !handle.IsInvalid && !handle.IsClosed)
        {
            try
            {
                EscapeCommFunction(handle, ClrDtr);
                EscapeCommFunction(handle, ClrRts);
            }
            catch
            {
                // Best-effort cleanup only.
            }

            handle.Dispose();
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct Dcb
    {
        public uint DCBlength;
        public uint BaudRate;
        public uint Flags;
        public ushort wReserved;
        public ushort XonLim;
        public ushort XoffLim;
        public byte ByteSize;
        public byte Parity;
        public byte StopBits;
        public sbyte XonChar;
        public sbyte XoffChar;
        public sbyte ErrorChar;
        public sbyte EofChar;
        public sbyte EvtChar;
        public ushort wReserved1;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct CommTimeouts
    {
        public uint ReadIntervalTimeout;
        public uint ReadTotalTimeoutMultiplier;
        public uint ReadTotalTimeoutConstant;
        public uint WriteTotalTimeoutMultiplier;
        public uint WriteTotalTimeoutConstant;
    }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern SafeFileHandle CreateFileW(
        string lpFileName,
        uint dwDesiredAccess,
        uint dwShareMode,
        IntPtr lpSecurityAttributes,
        uint dwCreationDisposition,
        uint dwFlagsAndAttributes,
        IntPtr hTemplateFile);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetCommState(SafeFileHandle hFile, ref Dcb lpDcb);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetCommState(SafeFileHandle hFile, ref Dcb lpDcb);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetCommTimeouts(SafeFileHandle hFile, ref CommTimeouts lpCommTimeouts);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool EscapeCommFunction(SafeFileHandle hFile, uint dwFunc);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PurgeComm(SafeFileHandle hFile, uint dwFlags);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool WriteFile(
        SafeFileHandle hFile,
        byte[] lpBuffer,
        uint nNumberOfBytesToWrite,
        out uint lpNumberOfBytesWritten,
        IntPtr lpOverlapped);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ReadFile(
        SafeFileHandle hFile,
        byte[] lpBuffer,
        uint nNumberOfBytesToRead,
        out uint lpNumberOfBytesRead,
        IntPtr lpOverlapped);
}

/// <summary>
/// Default Win32 channel factory for <see cref="Esp32DiagnosticClient"/>.
/// </summary>
[SupportedOSPlatform("windows")]
public sealed class Win32Esp32SerialChannelFactory : IEsp32SerialChannelFactory
{
    public IEsp32SerialChannel OpenExclusive(string portName, int baudRate, TimeSpan ioTimeout) =>
        Win32Esp32SerialChannel.OpenExclusive(portName, baudRate, ioTimeout);
}

/// <summary>
/// Isolated, strictly opt-in diagnostic client for the ESP32-S3 CH343 serial bridge (Phase D.5.2.3 Stage A).
/// <para>
/// Never opens serial ports automatically at startup and never sends HID keyboard or mouse commands.
/// Only executes read-only <c>PING</c> and <c>STATUS</c> handshakes when explicitly invoked.
/// </para>
/// </summary>
public sealed class Esp32DiagnosticClient : IDisposable
{
    private readonly IEsp32SerialPortEnumerator _enumerator;
    private readonly IEsp32SerialChannelFactory _channelFactory;
    private readonly Esp32DiagnosticOptions _options;
    private int _disposed;

    [SupportedOSPlatform("windows")]
    public Esp32DiagnosticClient(Esp32DiagnosticOptions? options = null)
        : this(
            new WindowsCh343SerialPortEnumerator(),
            new Win32Esp32SerialChannelFactory(),
            options)
    {
    }

    public Esp32DiagnosticClient(
        IEsp32SerialPortEnumerator enumerator,
        IEsp32SerialChannelFactory channelFactory,
        Esp32DiagnosticOptions? options = null)
    {
        _enumerator = enumerator ?? throw new ArgumentNullException(nameof(enumerator));
        _channelFactory = channelFactory ?? throw new ArgumentNullException(nameof(channelFactory));
        _options = options ?? new Esp32DiagnosticOptions();
    }

    /// <summary>
    /// Discovers active CH343 (<c>VID_1A86&amp;PID_55D3</c>) COM ports and validates each candidate with
    /// <c>PING</c> -> <c>PONG</c> and <c>STATUS</c> until a verified ESP32-S3 HID bridge is found.
    /// Runs asynchronously off the caller's UI/input thread.
    /// </summary>
    public async Task<Esp32DiscoveryReport> DiscoverAndProbeAsync(CancellationToken cancellationToken = default)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        cancellationToken.ThrowIfCancellationRequested();

        IReadOnlyList<Esp32SerialPortCandidate> candidates = await Task.Run(
            () => _enumerator.EnumerateActiveCandidates(),
            cancellationToken).ConfigureAwait(false);

        if (candidates.Count == 0)
        {
            return new Esp32DiscoveryReport(
                FoundVerifiedDevice: false,
                SelectedDevice: null,
                DiscoveredCandidates: candidates,
                ProbeAttempts: Array.Empty<Esp32PortProbeResult>(),
                Summary: "No active CH343 (VID_1A86&PID_55D3) COM ports detected.");
        }

        var attempts = new List<Esp32PortProbeResult>(candidates.Count);
        Esp32PortProbeResult? bestVerifiedNotReady = null;

        foreach (Esp32SerialPortCandidate candidate in candidates)
        {
            cancellationToken.ThrowIfCancellationRequested();

            Esp32PortProbeResult probe = await ProbePortAsync(candidate.PortName, cancellationToken)
                .ConfigureAwait(false);
            attempts.Add(probe);

            if (probe.Outcome == Esp32ProbeOutcome.VerifiedReady)
            {
                return new Esp32DiscoveryReport(
                    FoundVerifiedDevice: true,
                    SelectedDevice: probe,
                    DiscoveredCandidates: candidates,
                    ProbeAttempts: attempts,
                    Summary: $"ESP32-S3 verified on {probe.PortName} (fw={probe.Status!.FirmwareVersion}, mounted=1, neutral HID).");
            }

            if (probe.Outcome == Esp32ProbeOutcome.VerifiedNotReady && bestVerifiedNotReady is null)
            {
                bestVerifiedNotReady = probe;
            }
        }

        if (bestVerifiedNotReady is not null)
        {
            Esp32StatusSnapshot st = bestVerifiedNotReady.Status!;
            return new Esp32DiscoveryReport(
                FoundVerifiedDevice: true,
                SelectedDevice: bestVerifiedNotReady,
                DiscoveredCandidates: candidates,
                ProbeAttempts: attempts,
                Summary: $"ESP32-S3 responded on {bestVerifiedNotReady.PortName} (fw={st.FirmwareVersion}), but not ready: mounted={(st.IsMounted ? 1 : 0)}, mod=0x{st.ModifierMask:X2}, keys={st.PressedKeyCount}, btns=0x{st.MouseButtonsMask:X2}.");
        }

        return new Esp32DiscoveryReport(
            FoundVerifiedDevice: false,
            SelectedDevice: null,
            DiscoveredCandidates: candidates,
            ProbeAttempts: attempts,
            Summary: $"Probed {attempts.Count} CH343 candidate(s); none completed ESP32-S3 PING/STATUS handshake.");
    }

    /// <summary>
    /// Opens a single COM port exclusively with DTR/RTS disabled, validates <c>PING</c>-&gt;<c>PONG</c> and
    /// <c>STATUS</c>, checks mounted &amp; neutral HID state, and closes the port cleanly in all code paths.
    /// </summary>
    public async Task<Esp32PortProbeResult> ProbePortAsync(
        string portName,
        CancellationToken cancellationToken = default)
    {
        ObjectDisposedException.ThrowIf(Volatile.Read(ref _disposed) != 0, this);
        if (string.IsNullOrWhiteSpace(portName))
            throw new ArgumentException("Port name is required.", nameof(portName));

        string normalizedPort = portName.Trim().ToUpperInvariant();
        var sw = Stopwatch.StartNew();

        using var linkedCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        linkedCts.CancelAfter(_options.PerPortTimeout);
        CancellationToken probeToken = linkedCts.Token;

        IEsp32SerialChannel? channel = null;
        try
        {
            channel = await Task.Run(
                () => _channelFactory.OpenExclusive(normalizedPort, _options.BaudRate, _options.IoStepTimeout),
                probeToken).ConfigureAwait(false);

            // Step 1: PING -> PONG handshake
            await channel.WriteLineAsync(Esp32ProtocolParser.PingCommand, probeToken).ConfigureAwait(false);
            bool pongOk = await ReadMatchingLineAsync(
                channel,
                Esp32ProtocolParser.IsPongResponse,
                probeToken).ConfigureAwait(false) is not null;

            if (!pongOk)
            {
                return new Esp32PortProbeResult(
                    PortName: normalizedPort,
                    Outcome: Esp32ProbeOutcome.PingFailed,
                    PongReceived: false,
                    Status: null,
                    Detail: "Did not receive expected PONG response within bounded timeout.",
                    Elapsed: sw.Elapsed);
            }

            // Step 2: STATUS -> STATUS|fw=...|mounted=...|mod=...|keys=...|btns=...
            await channel.WriteLineAsync(Esp32ProtocolParser.StatusCommand, probeToken).ConfigureAwait(false);
            Esp32StatusSnapshot? parsedStatus = null;
            string lastParseError = "Did not receive STATUS line within bounded timeout.";

            string? statusLine = await ReadMatchingLineAsync(
                channel,
                line =>
                {
                    if (!line.TrimStart().StartsWith("STATUS|", StringComparison.Ordinal))
                        return false;

                    if (Esp32ProtocolParser.TryParseStatusLine(line, out Esp32StatusSnapshot? snap, out string err))
                    {
                        parsedStatus = snap;
                        return true;
                    }

                    lastParseError = err;
                    return true; // Stop reading on malformed STATUS line so we report parse failure promptly.
                },
                probeToken).ConfigureAwait(false);

            if (statusLine is null || parsedStatus is null)
            {
                return new Esp32PortProbeResult(
                    PortName: normalizedPort,
                    Outcome: Esp32ProbeOutcome.StatusFailed,
                    PongReceived: true,
                    Status: null,
                    Detail: lastParseError,
                    Elapsed: sw.Elapsed);
            }

            if (parsedStatus.IsReadyForHostInput)
            {
                return new Esp32PortProbeResult(
                    PortName: normalizedPort,
                    Outcome: Esp32ProbeOutcome.VerifiedReady,
                    PongReceived: true,
                    Status: parsedStatus,
                    Detail: $"Mounted=1 and HID neutral (fw={parsedStatus.FirmwareVersion}).",
                    Elapsed: sw.Elapsed);
            }

            string reason = !parsedStatus.IsMounted
                ? "USB HID interface is not mounted (mounted=0)."
                : $"HID state is not neutral (mod=0x{parsedStatus.ModifierMask:X2}, keys={parsedStatus.PressedKeyCount}, btns=0x{parsedStatus.MouseButtonsMask:X2}).";

            return new Esp32PortProbeResult(
                PortName: normalizedPort,
                Outcome: Esp32ProbeOutcome.VerifiedNotReady,
                PongReceived: true,
                Status: parsedStatus,
                Detail: reason,
                Elapsed: sw.Elapsed);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            return new Esp32PortProbeResult(
                PortName: normalizedPort,
                Outcome: Esp32ProbeOutcome.Cancelled,
                PongReceived: false,
                Status: null,
                Detail: "Probe cancelled by caller.",
                Elapsed: sw.Elapsed);
        }
        catch (OperationCanceledException)
        {
            return new Esp32PortProbeResult(
                PortName: normalizedPort,
                Outcome: channel is null ? Esp32ProbeOutcome.OpenFailed : Esp32ProbeOutcome.PingFailed,
                PongReceived: false,
                Status: null,
                Detail: $"Per-port probe timeout ({_options.PerPortTimeout.TotalMilliseconds:0} ms) exceeded.",
                Elapsed: sw.Elapsed);
        }
        catch (Exception ex) when (channel is null)
        {
            return new Esp32PortProbeResult(
                PortName: normalizedPort,
                Outcome: Esp32ProbeOutcome.OpenFailed,
                PongReceived: false,
                Status: null,
                Detail: ex.Message,
                Elapsed: sw.Elapsed);
        }
        catch (Exception ex)
        {
            return new Esp32PortProbeResult(
                PortName: normalizedPort,
                Outcome: Esp32ProbeOutcome.StatusFailed,
                PongReceived: false,
                Status: null,
                Detail: ex.Message,
                Elapsed: sw.Elapsed);
        }
        finally
        {
            channel?.Dispose();
        }
    }

    private async Task<string?> ReadMatchingLineAsync(
        IEsp32SerialChannel channel,
        Func<string, bool> predicate,
        CancellationToken cancellationToken)
    {
        int maxLines = Math.Max(1, _options.MaxNoiseLinesPerCommand);
        for (int i = 0; i < maxLines; i++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            string? line = await channel.ReadLineAsync(_options.IoStepTimeout, cancellationToken)
                .ConfigureAwait(false);
            if (line is null)
                return null;

            if (predicate(line))
                return line;
        }

        return null;
    }

    public void Dispose()
    {
        Interlocked.Exchange(ref _disposed, 1);
    }
}
