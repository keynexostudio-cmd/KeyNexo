using System.IO.Pipes;
using System.Security.Principal;
using System.Text;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputCore.Ipc;

public enum BrokerCallOutcome
{
    Succeeded,
    ConfirmedRejected,
    BrokerUnavailable,
    AmbiguousTimeout
}

public readonly record struct BrokerCallResult(
    BrokerCallOutcome Outcome,
    uint AcceptedCount,
    uint ExpectedCount,
    int Win32Error,
    string Detail);

public interface IBrokerInputClient : IDisposable
{
    bool IsConnected { get; }
    BrokerCallResult BeginSession(long remoteSessionId, string deviceId);
    BrokerCallResult EndSession(long remoteSessionId);
    BrokerCallResult ReleaseAll(long remoteSessionId);
    BrokerCallResult MoveCursorRelative(long remoteSessionId, int dx, int dy);
    BrokerCallResult ScrollVertical(long remoteSessionId, int wheelDelta);
    BrokerCallResult MouseButtonOp(long remoteSessionId, MouseButton button, BrokerButtonOp op);
    BrokerCallResult SendVirtualKey(long remoteSessionId, string keyCode, int modifierMask);
    BrokerCallResult SetHeldModifiers(long remoteSessionId, int modifierMask);
    BrokerCallResult SendAction(long remoteSessionId, string actionCode);
    BrokerCallResult SendUnicodeText(long remoteSessionId, string text);
}

/// <summary>
/// Cliente tipado de Named Pipe local hacia AndroidRemote.InputBroker.
/// Distingue explícitamente entre rechazo confirmado (ConfirmedRejected), broker no disponible
/// (BrokerUnavailable) y timeout/corte ambiguo tras envío (AmbiguousTimeout).
/// </summary>
public sealed class BrokerPipeClient : IBrokerInputClient
{
    private readonly string _pipeName;
    private readonly TimeSpan _commandTimeout;
    private readonly object _ioLock = new();
    private NamedPipeClientStream? _pipe;
    private long _nextSeq;
    private bool _disposed;

    public BrokerPipeClient(string pipeName, TimeSpan? commandTimeout = null)
    {
        _pipeName = pipeName;
        _commandTimeout = commandTimeout ?? TimeSpan.FromMilliseconds(800);
    }

    public bool IsConnected
    {
        get
        {
            lock (_ioLock)
            {
                return !_disposed && _pipe is { IsConnected: true };
            }
        }
    }

    public async Task<(bool Ok, string Detail)> ConnectAndAuthenticateAsync(
        string clientInstanceId,
        string grantId,
        byte[] ephemeralSessionKey,
        string userSid,
        int windowsSessionId,
        TimeSpan connectTimeout,
        CancellationToken ct = default)
    {
        var pipe = new NamedPipeClientStream(
            serverName: ".",
            pipeName: _pipeName,
            direction: PipeDirection.InOut,
            options: PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly,
            impersonationLevel: TokenImpersonationLevel.Identification);

        try
        {
            using var connectCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            connectCts.CancelAfter(connectTimeout);
            await pipe.ConnectAsync(connectCts.Token).ConfigureAwait(false);

            string? challenge = await ReadLineAsync(pipe, connectTimeout, ct).ConfigureAwait(false);
            if (string.IsNullOrWhiteSpace(challenge) || !challenge.StartsWith("BROKER_CHALLENGE|", StringComparison.Ordinal))
            {
                pipe.Dispose();
                return (false, challenge ?? "NO_CHALLENGE");
            }

            string[] cp = challenge.Split('|');
            if (cp.Length != 4)
            {
                pipe.Dispose();
                return (false, "MALFORMED_CHALLENGE");
            }

            string brokerSessionId = cp[2];
            string nonceB64 = cp[3];
            byte[] transcript = BrokerIpcProtocol.BuildAuthTranscript(
                BrokerIpcProtocol.ProtocolVersion,
                brokerSessionId,
                nonceB64,
                clientInstanceId,
                grantId,
                userSid,
                windowsSessionId);
            string macB64 = Convert.ToBase64String(BrokerIpcProtocol.ComputeHmacSha256(ephemeralSessionKey, transcript));

            await WriteLineAsync(pipe, $"BROKER_AUTH|{BrokerIpcProtocol.ProtocolVersion}|{clientInstanceId}|{grantId}|{macB64}", connectTimeout, ct).ConfigureAwait(false);
            string? reply = await ReadLineAsync(pipe, connectTimeout, ct).ConfigureAwait(false);
            if (reply is null || !reply.StartsWith("BROKER_OK|", StringComparison.Ordinal))
            {
                pipe.Dispose();
                return (false, reply ?? "AUTH_EOF");
            }

            // Autenticación mutua: verificar HMAC del servidor para prevenir suplantación de endpoint
            string[] okParts = reply.Split('|');
            if (okParts.Length != 3 || !string.Equals(okParts[1], brokerSessionId, StringComparison.Ordinal))
            {
                pipe.Dispose();
                return (false, "SERVER_AUTH_MALFORMED");
            }

            byte[] serverMac;
            try { serverMac = Convert.FromBase64String(okParts[2]); }
            catch (FormatException)
            {
                pipe.Dispose();
                return (false, "SERVER_AUTH_MALFORMED");
            }

            byte[] serverOkTranscript = BrokerIpcProtocol.BuildServerOkTranscript(
                BrokerIpcProtocol.ProtocolVersion,
                brokerSessionId,
                nonceB64,
                clientInstanceId,
                grantId);
            if (!BrokerIpcProtocol.VerifyHmacFixedTime(ephemeralSessionKey, serverOkTranscript, serverMac))
            {
                pipe.Dispose();
                return (false, "SERVER_AUTH_FAILED");
            }

            lock (_ioLock)
            {
                _pipe?.Dispose();
                _pipe = pipe;
                _nextSeq = 0;
            }
            return (true, reply);
        }
        catch (Exception ex)
        {
            pipe.Dispose();
            return (false, ex.Message);
        }
    }

    public BrokerCallResult BeginSession(long remoteSessionId, string deviceId) =>
        SendCommand($"BEGIN_SESSION|{{SEQ}}|{remoteSessionId}|{deviceId}", expectedCount: 1);

    public BrokerCallResult EndSession(long remoteSessionId) =>
        SendCommand($"END_SESSION|{{SEQ}}|{remoteSessionId}", expectedCount: 1);

    public BrokerCallResult ReleaseAll(long remoteSessionId) =>
        SendCommand($"RELEASE_ALL|{{SEQ}}|{remoteSessionId}", expectedCount: 1);

    public BrokerCallResult MoveCursorRelative(long remoteSessionId, int dx, int dy) =>
        SendCommand($"MOVE|{{SEQ}}|{remoteSessionId}|{dx}|{dy}", expectedCount: 1);

    public BrokerCallResult ScrollVertical(long remoteSessionId, int wheelDelta) =>
        SendCommand($"SCROLL|{{SEQ}}|{remoteSessionId}|{wheelDelta}", expectedCount: 1);

    public BrokerCallResult MouseButtonOp(long remoteSessionId, MouseButton button, BrokerButtonOp op) =>
        SendCommand($"BTN|{{SEQ}}|{remoteSessionId}|{BrokerIpcProtocol.FormatButtonCode(button)}|{BrokerIpcProtocol.FormatButtonOp(op)}", expectedCount: 1);

    public BrokerCallResult SendVirtualKey(long remoteSessionId, string keyCode, int modifierMask) =>
        SendCommand($"KEY|{{SEQ}}|{remoteSessionId}|{keyCode}|{modifierMask}", expectedCount: 2);

    public BrokerCallResult SetHeldModifiers(long remoteSessionId, int modifierMask) =>
        SendCommand($"MOD|{{SEQ}}|{remoteSessionId}|{modifierMask & 0x0F}", expectedCount: 1);

    public BrokerCallResult SendAction(long remoteSessionId, string actionCode) =>
        SendCommand($"ACTION|{{SEQ}}|{remoteSessionId}|{actionCode}", expectedCount: 4);

    public BrokerCallResult SendUnicodeText(long remoteSessionId, string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            return new BrokerCallResult(BrokerCallOutcome.Succeeded, 0, 0, 0, "EMPTY");
        }

        List<string> segments = BrokerIpcProtocol.SplitUtf8Segments(text, BrokerIpcProtocol.MaxUnicodeDecodedBytes);
        uint totalAccepted = 0;
        uint totalExpected = (uint)(text.Length * 2);

        foreach (string seg in segments)
        {
            string b64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(seg));
            BrokerCallResult segRes = SendCommand($"TEXT_B64|{{SEQ}}|{remoteSessionId}|{b64}", expectedCount: (uint)(seg.Length * 2));
            totalAccepted += segRes.AcceptedCount;
            if (segRes.Outcome != BrokerCallOutcome.Succeeded)
            {
                // Detener inmediatamente sin reenviar segmentos siguientes (evita duplicados tras timeout ambiguo)
                return new BrokerCallResult(segRes.Outcome, totalAccepted, totalExpected, segRes.Win32Error, segRes.Detail);
            }
        }

        return new BrokerCallResult(BrokerCallOutcome.Succeeded, totalAccepted, totalExpected, 0, "OK");
    }

    public BrokerCallResult SendRawForTest(string rawLine)
    {
        lock (_ioLock)
        {
            if (_disposed || _pipe is not { IsConnected: true })
            {
                return new BrokerCallResult(BrokerCallOutcome.BrokerUnavailable, 0, 1, 0, "NOT_CONNECTED");
            }
            return ExecuteOverPipeLocked(_pipe, rawLine, 1);
        }
    }

    private BrokerCallResult SendCommand(string template, uint expectedCount)
    {
        lock (_ioLock)
        {
            if (_disposed || _pipe is not { IsConnected: true })
            {
                return new BrokerCallResult(BrokerCallOutcome.BrokerUnavailable, 0, expectedCount, 0, "NOT_CONNECTED");
            }

            long seq = ++_nextSeq;
            string line = template.Replace("{SEQ}", seq.ToString(), StringComparison.Ordinal);
            return ExecuteOverPipeLocked(_pipe, line, expectedCount);
        }
    }

    private BrokerCallResult ExecuteOverPipeLocked(NamedPipeClientStream pipe, string line, uint expectedCount)
    {
        bool written = false;
        try
        {
            WriteLineAsync(pipe, line, _commandTimeout, CancellationToken.None).GetAwaiter().GetResult();
            written = true;
            string? resp = ReadLineAsync(pipe, _commandTimeout, CancellationToken.None).GetAwaiter().GetResult();
            if (string.IsNullOrWhiteSpace(resp))
            {
                DisconnectLocked();
                return new BrokerCallResult(BrokerCallOutcome.AmbiguousTimeout, 0, expectedCount, 0, "EOF_AFTER_SEND");
            }

            string[] parts = resp.Split('|');
            if (parts[0] == "OK")
            {
                uint acc = parts.Length >= 3 && uint.TryParse(parts[2], out uint a) ? a : expectedCount;
                uint exp = parts.Length >= 4 && uint.TryParse(parts[3], out uint e) ? e : expectedCount;
                return new BrokerCallResult(BrokerCallOutcome.Succeeded, acc, exp, 0, resp);
            }

            if (parts[0] == "FAIL" && parts.Length >= 5)
            {
                uint.TryParse(parts[2], out uint acc);
                uint.TryParse(parts[3], out uint exp);
                int.TryParse(parts[4], out int err);
                return new BrokerCallResult(BrokerCallOutcome.ConfirmedRejected, acc, exp, err, resp);
            }

            return new BrokerCallResult(BrokerCallOutcome.ConfirmedRejected, 0, expectedCount, 0, resp);
        }
        catch (Exception ex)
        {
            DisconnectLocked();
            BrokerCallOutcome outcome = written ? BrokerCallOutcome.AmbiguousTimeout : BrokerCallOutcome.BrokerUnavailable;
            return new BrokerCallResult(outcome, 0, expectedCount, 0, ex.Message);
        }
    }

    private void DisconnectLocked()
    {
        try { _pipe?.Dispose(); } catch { }
        _pipe = null;
    }

    private static async Task WriteLineAsync(Stream stream, string line, TimeSpan timeout, CancellationToken ct)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeout);
        byte[] bytes = Encoding.UTF8.GetBytes(line + "\n");
        await stream.WriteAsync(bytes, cts.Token).ConfigureAwait(false);
        await stream.FlushAsync(cts.Token).ConfigureAwait(false);
    }

    private static async Task<string?> ReadLineAsync(Stream stream, TimeSpan timeout, CancellationToken ct)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeout);
        var buf = new byte[BrokerIpcProtocol.MaxMessageBytes + 2];
        int count = 0;
        var one = new byte[1];
        while (true)
        {
            int n = await stream.ReadAsync(one.AsMemory(0, 1), cts.Token).ConfigureAwait(false);
            if (n == 0) return count == 0 ? null : Encoding.UTF8.GetString(buf, 0, count).TrimEnd('\r');
            if (one[0] == (byte)'\n') return Encoding.UTF8.GetString(buf, 0, count).TrimEnd('\r');
            if (count >= BrokerIpcProtocol.MaxMessageBytes) throw new InvalidDataException("Broker reply oversized.");
            buf[count++] = one[0];
        }
    }

    public void Dispose()
    {
        lock (_ioLock)
        {
            if (_disposed) return;
            _disposed = true;
            DisconnectLocked();
        }
    }
}
