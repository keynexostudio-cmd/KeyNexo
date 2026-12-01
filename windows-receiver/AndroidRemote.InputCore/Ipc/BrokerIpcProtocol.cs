using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputCore.Ipc;

/// <summary>
/// Especificación estricta y acotada del protocolo IPC local entre Receptor y InputBroker (Fase D.2.2).
/// - Mensajes UTF-8 delimitados por '\n', máx. 4096 bytes.
/// - Número de secuencia estrictamente monotónico por sesión (anti-replay y orden estricto).
/// - Lista blanca cerrada exclusivamente para operaciones de entrada válidas de AndroidRemote.
/// </summary>
public static class BrokerIpcProtocol
{
    public const string ProtocolVersion = "1";
    public const int MaxMessageBytes = 4096;
    public const int MaxMoveDelta = 4096;
    public const int MaxScrollDelta = 2400;
    public const int MaxUnicodeDecodedBytes = 256;
    public const int MinModifierMask = 0;
    public const int MaxModifierMask = 15; // CTRL(1) | ALT(2) | SHIFT(4) | WIN(8)
    public const int DefaultMaxCommandsPerSecond = 600;

    public static byte[] BuildAuthTranscript(
        string protocolVersion,
        string brokerSessionId,
        string nonceBase64,
        string clientInstanceId,
        string authorizationGrantId,
        string clientUserSid,
        int clientSessionId)
    {
        string canonical = string.Join("\n",
            "AndroidRemote-BrokerAuth-v1",
            $"ver={protocolVersion}",
            $"broker_session={brokerSessionId}",
            $"nonce={nonceBase64}",
            $"client_instance={clientInstanceId}",
            $"grant_id={authorizationGrantId}",
            $"user_sid={clientUserSid}",
            $"win_session={clientSessionId}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    public static byte[] BuildServerOkTranscript(
        string protocolVersion,
        string brokerSessionId,
        string nonceBase64,
        string clientInstanceId,
        string authorizationGrantId)
    {
        string canonical = string.Join("\n",
            "AndroidRemote-BrokerServerOk-v1",
            $"ver={protocolVersion}",
            $"broker_session={brokerSessionId}",
            $"nonce={nonceBase64}",
            $"client_instance={clientInstanceId}",
            $"grant_id={authorizationGrantId}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    /// <summary>
    /// Determina si un comando corresponde a liberación/limpieza esencial que jamás debe quedar
    /// bloqueada por el limitador de tasa de alta frecuencia (evita botones atascados bajo sobrecarga).
    /// </summary>
    public static bool IsEssentialCleanupCommand(BrokerCommandKind kind, BrokerButtonOp buttonOp) =>
        kind is BrokerCommandKind.EndSession or BrokerCommandKind.ReleaseAll or BrokerCommandKind.Ping ||
        (kind == BrokerCommandKind.Button && buttonOp == BrokerButtonOp.Up) ||
        kind == BrokerCommandKind.SetHeldModifiers;

    /// <summary>
    /// Segmenta texto Unicode respetando límites de bytes UTF-8 sin cortar jamás pares sustitutos
    /// ni caracteres acentuados españoles.
    /// </summary>
    public static List<string> SplitUtf8Segments(string text, int maxUtf8Bytes = MaxUnicodeDecodedBytes)
    {
        var result = new List<string>();
        if (string.IsNullOrEmpty(text))
        {
            return result;
        }

        int limit = Math.Max(4, maxUtf8Bytes);
        var current = new StringBuilder();
        int currentBytes = 0;

        foreach (Rune rune in text.EnumerateRunes())
        {
            int runeBytes = rune.Utf8SequenceLength;
            if (currentBytes + runeBytes > limit && current.Length > 0)
            {
                result.Add(current.ToString());
                current.Clear();
                currentBytes = 0;
            }
            current.Append(rune.ToString());
            currentBytes += runeBytes;
        }

        if (current.Length > 0)
        {
            result.Add(current.ToString());
        }

        return result;
    }

    public static byte[] ComputeHmacSha256(byte[] ephemeralSessionKey, byte[] transcript)
    {
        using var hmac = new HMACSHA256(ephemeralSessionKey);
        return hmac.ComputeHash(transcript);
    }

    public static bool VerifyHmacFixedTime(byte[] ephemeralSessionKey, byte[] transcript, byte[] candidateMac)
    {
        byte[] expected = ComputeHmacSha256(ephemeralSessionKey, transcript);
        try
        {
            return candidateMac.Length == expected.Length &&
                   CryptographicOperations.FixedTimeEquals(expected, candidateMac);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(expected);
        }
    }

    public static bool TryParseCommand(string rawLine, out BrokerCommand command, out string errorCode)
    {
        command = default;
        errorCode = string.Empty;

        if (string.IsNullOrWhiteSpace(rawLine))
        {
            errorCode = "MALFORMED";
            return false;
        }

        if (Encoding.UTF8.GetByteCount(rawLine) > MaxMessageBytes)
        {
            errorCode = "OVERSIZED";
            return false;
        }

        // Formato estricto post-autenticación: CMD|<seq>|<sessionId>|<payload...>
        string[] parts = rawLine.Split('|');
        if (parts.Length < 3)
        {
            errorCode = "MALFORMED";
            return false;
        }

        string verb = parts[0].Trim().ToUpperInvariant();
        if (!long.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out long seq) || seq <= 0)
        {
            errorCode = "INVALID_SEQ";
            return false;
        }

        if (!long.TryParse(parts[2], NumberStyles.None, CultureInfo.InvariantCulture, out long remoteSessionId) || remoteSessionId < 0)
        {
            errorCode = "INVALID_SESSION";
            return false;
        }

        switch (verb)
        {
            case "PING":
                if (parts.Length != 3) { errorCode = "MALFORMED"; return false; }
                command = new BrokerCommand(BrokerCommandKind.Ping, seq, remoteSessionId);
                return true;

            case "BEGIN_SESSION":
                if (parts.Length != 4 || remoteSessionId <= 0 || string.IsNullOrWhiteSpace(parts[3]) || parts[3].Length > 128)
                {
                    errorCode = "MALFORMED";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.BeginSession, seq, remoteSessionId, TextPayload: parts[3].Trim());
                return true;

            case "END_SESSION":
                if (parts.Length != 3 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                command = new BrokerCommand(BrokerCommandKind.EndSession, seq, remoteSessionId);
                return true;

            case "RELEASE_ALL":
                if (parts.Length != 3) { errorCode = "MALFORMED"; return false; }
                command = new BrokerCommand(BrokerCommandKind.ReleaseAll, seq, remoteSessionId);
                return true;

            case "MOVE":
                if (parts.Length != 5 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                if (!TryParseBoundedInt(parts[3], -MaxMoveDelta, MaxMoveDelta, out int dx) ||
                    !TryParseBoundedInt(parts[4], -MaxMoveDelta, MaxMoveDelta, out int dy))
                {
                    errorCode = "RANGE_ERROR";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.Move, seq, remoteSessionId, DeltaX: dx, DeltaY: dy);
                return true;

            case "SCROLL":
                if (parts.Length != 4 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                if (!TryParseBoundedInt(parts[3], -MaxScrollDelta, MaxScrollDelta, out int wheelDelta))
                {
                    errorCode = "RANGE_ERROR";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.Scroll, seq, remoteSessionId, DeltaY: wheelDelta);
                return true;

            case "BTN":
                if (parts.Length != 5 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                if (!TryParseMouseButton(parts[3], out MouseButton btn) ||
                    !TryParseButtonOp(parts[4], out BrokerButtonOp op))
                {
                    errorCode = "INVALID_BUTTON";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.Button, seq, remoteSessionId, Button: btn, ButtonOp: op);
                return true;

            case "KEY":
                if (parts.Length != 5 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                string keyCode = parts[3].Trim().ToUpperInvariant();
                if (!WindowsKeyboardInjector.TryResolveVirtualKey(keyCode, out _, out _))
                {
                    errorCode = "INVALID_KEY";
                    return false;
                }
                if (!TryParseBoundedInt(parts[4], MinModifierMask, MaxModifierMask, out int modMask))
                {
                    errorCode = "INVALID_MODIFIER";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.VirtualKey, seq, remoteSessionId, TextPayload: keyCode, ModifierMask: modMask);
                return true;

            case "MOD":
                if (parts.Length != 4 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                if (!TryParseBoundedInt(parts[3], MinModifierMask, MaxModifierMask, out int heldModMask))
                {
                    errorCode = "INVALID_MODIFIER";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.SetHeldModifiers, seq, remoteSessionId, ModifierMask: heldModMask);
                return true;

            case "ACTION":
                if (parts.Length != 4 || remoteSessionId <= 0) { errorCode = "MALFORMED"; return false; }
                string action = parts[3].Trim().ToUpperInvariant();
                if (!WindowsKeyboardInjector.TryBuildActionSteps(action, out _, out _))
                {
                    errorCode = "INVALID_ACTION";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.Action, seq, remoteSessionId, TextPayload: action);
                return true;

            case "TEXT_B64":
                if (parts.Length != 4 || remoteSessionId <= 0 || string.IsNullOrEmpty(parts[3]))
                {
                    errorCode = "MALFORMED";
                    return false;
                }
                byte[] decoded;
                try
                {
                    decoded = Convert.FromBase64String(parts[3]);
                }
                catch (FormatException)
                {
                    errorCode = "INVALID_BASE64";
                    return false;
                }
                if (decoded.Length == 0 || decoded.Length > MaxUnicodeDecodedBytes)
                {
                    errorCode = "RANGE_ERROR";
                    return false;
                }
                string text;
                try
                {
                    text = new UTF8Encoding(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true).GetString(decoded);
                }
                catch (DecoderFallbackException)
                {
                    errorCode = "INVALID_UTF8";
                    return false;
                }
                command = new BrokerCommand(BrokerCommandKind.UnicodeText, seq, remoteSessionId, TextPayload: text);
                return true;

            default:
                errorCode = "UNKNOWN_COMMAND";
                return false;
        }
    }

    private static bool TryParseBoundedInt(string raw, int min, int max, out int value)
    {
        if (!int.TryParse(raw, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out value))
        {
            return false;
        }
        return value >= min && value <= max;
    }

    private static bool TryParseMouseButton(string code, out MouseButton button)
    {
        switch (code.Trim().ToUpperInvariant())
        {
            case "L": button = MouseButton.Left; return true;
            case "R": button = MouseButton.Right; return true;
            case "M": button = MouseButton.Middle; return true;
            default: button = default; return false;
        }
    }

    private static bool TryParseButtonOp(string code, out BrokerButtonOp op)
    {
        switch (code.Trim().ToUpperInvariant())
        {
            case "D": op = BrokerButtonOp.Down; return true;
            case "U": op = BrokerButtonOp.Up; return true;
            case "C": op = BrokerButtonOp.Click; return true;
            default: op = default; return false;
        }
    }

    public static string FormatButtonCode(MouseButton button) => button switch
    {
        MouseButton.Left => "L",
        MouseButton.Right => "R",
        MouseButton.Middle => "M",
        _ => "L"
    };

    public static string FormatButtonOp(BrokerButtonOp op) => op switch
    {
        BrokerButtonOp.Down => "D",
        BrokerButtonOp.Up => "U",
        BrokerButtonOp.Click => "C",
        _ => "C"
    };
}

public enum BrokerCommandKind
{
    Ping,
    BeginSession,
    EndSession,
    ReleaseAll,
    Move,
    Scroll,
    Button,
    VirtualKey,
    SetHeldModifiers,
    Action,
    UnicodeText
}

public enum BrokerButtonOp
{
    Down,
    Up,
    Click
}

public readonly record struct BrokerCommand(
    BrokerCommandKind Kind,
    long SequenceNumber,
    long RemoteSessionId,
    int DeltaX = 0,
    int DeltaY = 0,
    MouseButton Button = MouseButton.Left,
    BrokerButtonOp ButtonOp = BrokerButtonOp.Click,
    string? TextPayload = null,
    int ModifierMask = 0);
