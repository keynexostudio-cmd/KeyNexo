using System.Globalization;
using System.Runtime.Versioning;
using Microsoft.Win32;

namespace AndroidRemote.InputCore.Input;

/// <summary>
/// Represents an active Windows COM port candidate matching the ESP32-S3 CH343 USB-UART bridge
/// (<c>VID_1A86&amp;PID_55D3</c>), discovered dynamically without hardcoding COM port numbers.
/// </summary>
public sealed record Esp32SerialPortCandidate(
    string PortName,
    string HardwareIdKey,
    string InstanceId,
    string FriendlyName,
    bool IsActiveInSerialComm);

/// <summary>
/// Parsed snapshot of the ESP32-S3 D.5.2.1 UART <c>STATUS</c> response:
/// <c>STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00</c>.
/// </summary>
public sealed record Esp32StatusSnapshot(
    string FirmwareVersion,
    bool IsMounted,
    byte ModifierMask,
    int PressedKeyCount,
    byte MouseButtonsMask,
    string RawLine)
{
    /// <summary>
    /// True when no keyboard modifiers, no keyboard keys, and no mouse buttons are held.
    /// </summary>
    public bool IsNeutralHidState =>
        ModifierMask == 0 && PressedKeyCount == 0 && MouseButtonsMask == 0;

    /// <summary>
    /// True when the native USB HID peripheral is mounted on Windows and in a neutral idle state.
    /// </summary>
    public bool IsReadyForHostInput => IsMounted && IsNeutralHidState;
}

/// <summary>
/// Enumerates active serial port candidates that match the target USB-UART bridge VID/PID.
/// </summary>
public interface IEsp32SerialPortEnumerator
{
    IReadOnlyList<Esp32SerialPortCandidate> EnumerateActiveCandidates();
}

/// <summary>
/// Dynamic Windows registry enumerator for WCH CH343 (<c>VID_1A86&amp;PID_55D3</c>) serial ports.
/// Cross-checks <c>HKLM\SYSTEM\CurrentControlSet\Enum\USB</c> against
/// <c>HKLM\HARDWARE\DEVICEMAP\SERIALCOMM</c> so only currently attached active COM ports are returned.
/// Never hardcodes a COM port number.
/// </summary>
[SupportedOSPlatform("windows")]
public sealed class WindowsCh343SerialPortEnumerator : IEsp32SerialPortEnumerator
{
    public const string DefaultVendorId = "1A86";
    public const string DefaultProductId = "55D3";

    private const string UsbEnumRegistryPath = @"SYSTEM\CurrentControlSet\Enum\USB";
    private const string SerialCommRegistryPath = @"HARDWARE\DEVICEMAP\SERIALCOMM";

    private readonly string _vidPidPrefix;

    public WindowsCh343SerialPortEnumerator(
        string vendorId = DefaultVendorId,
        string productId = DefaultProductId)
    {
        if (string.IsNullOrWhiteSpace(vendorId))
            throw new ArgumentException("Vendor ID is required.", nameof(vendorId));
        if (string.IsNullOrWhiteSpace(productId))
            throw new ArgumentException("Product ID is required.", nameof(productId));

        _vidPidPrefix = $"VID_{vendorId.Trim().ToUpperInvariant()}&PID_{productId.Trim().ToUpperInvariant()}";
    }

    public IReadOnlyList<Esp32SerialPortCandidate> EnumerateActiveCandidates()
    {
        HashSet<string> activeComPorts = ReadActiveSerialCommPorts();
        if (activeComPorts.Count == 0)
            return Array.Empty<Esp32SerialPortCandidate>();

        var discovered = new Dictionary<string, Esp32SerialPortCandidate>(StringComparer.OrdinalIgnoreCase);

        try
        {
            using RegistryKey? usbRoot = Registry.LocalMachine.OpenSubKey(UsbEnumRegistryPath, writable: false);
            if (usbRoot is null)
                return Array.Empty<Esp32SerialPortCandidate>();

            foreach (string hwKeyName in usbRoot.GetSubKeyNames())
            {
                if (!hwKeyName.StartsWith(_vidPidPrefix, StringComparison.OrdinalIgnoreCase))
                    continue;

                using RegistryKey? hwKey = usbRoot.OpenSubKey(hwKeyName, writable: false);
                if (hwKey is null)
                    continue;

                foreach (string instanceId in hwKey.GetSubKeyNames())
                {
                    using RegistryKey? instanceKey = hwKey.OpenSubKey(instanceId, writable: false);
                    if (instanceKey is null)
                        continue;

                    using RegistryKey? devParams = instanceKey.OpenSubKey("Device Parameters", writable: false);
                    string? portName = devParams?.GetValue("PortName") as string;
                    if (string.IsNullOrWhiteSpace(portName))
                        continue;

                    string normalizedPort = portName.Trim().ToUpperInvariant();
                    if (!normalizedPort.StartsWith("COM", StringComparison.OrdinalIgnoreCase))
                        continue;

                    if (!activeComPorts.Contains(normalizedPort))
                        continue;

                    string friendlyName =
                        (instanceKey.GetValue("FriendlyName") as string)
                        ?? (instanceKey.GetValue("DeviceDesc") as string)
                        ?? $"USB Serial ({hwKeyName})";

                    discovered.TryAdd(
                        normalizedPort,
                        new Esp32SerialPortCandidate(
                            PortName: normalizedPort,
                            HardwareIdKey: hwKeyName,
                            InstanceId: instanceId,
                            FriendlyName: friendlyName.Trim(),
                            IsActiveInSerialComm: true));
                }
            }
        }
        catch
        {
            // Fail closed: return whatever valid active candidates were collected without throwing.
        }

        List<Esp32SerialPortCandidate> ordered = discovered.Values.ToList();
        ordered.Sort((a, b) => CompareComPortNames(a.PortName, b.PortName));
        return ordered;
    }

    private static HashSet<string> ReadActiveSerialCommPorts()
    {
        var active = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        try
        {
            using RegistryKey? serialComm = Registry.LocalMachine.OpenSubKey(SerialCommRegistryPath, writable: false);
            if (serialComm is null)
                return active;

            foreach (string valueName in serialComm.GetValueNames())
            {
                if (serialComm.GetValue(valueName) is string comName &&
                    !string.IsNullOrWhiteSpace(comName))
                {
                    active.Add(comName.Trim().ToUpperInvariant());
                }
            }
        }
        catch
        {
            // Ignore registry access failures and return empty set (fail closed).
        }

        return active;
    }

    internal static int CompareComPortNames(string a, string b)
    {
        int numA = ExtractComNumber(a);
        int numB = ExtractComNumber(b);
        if (numA >= 0 && numB >= 0)
            return numA.CompareTo(numB);

        return StringComparer.OrdinalIgnoreCase.Compare(a, b);
    }

    private static int ExtractComNumber(string portName)
    {
        if (portName.StartsWith("COM", StringComparison.OrdinalIgnoreCase) &&
            int.TryParse(portName.AsSpan(3), NumberStyles.None, CultureInfo.InvariantCulture, out int num))
        {
            return num;
        }

        return -1;
    }
}

/// <summary>
/// Strict parser for ESP32-S3 D.5.2.1 UART protocol responses (<c>PONG</c> and <c>STATUS|...</c>).
/// </summary>
public static class Esp32ProtocolParser
{
    public const string PingCommand = "PING";
    public const string ExpectedPongResponse = "PONG";
    public const string StatusCommand = "STATUS";

    public static bool IsPongResponse(string? line)
    {
        return string.Equals(line?.Trim(), ExpectedPongResponse, StringComparison.Ordinal);
    }

    public static bool TryParseStatusLine(
        string? line,
        out Esp32StatusSnapshot? snapshot,
        out string error)
    {
        snapshot = null;
        error = string.Empty;

        if (string.IsNullOrWhiteSpace(line))
        {
            error = "Empty STATUS response.";
            return false;
        }

        string trimmed = line.Trim();
        string[] parts = trimmed.Split('|', StringSplitOptions.None);
        if (parts.Length < 6 || !string.Equals(parts[0], "STATUS", StringComparison.Ordinal))
        {
            error = $"Unexpected STATUS prefix or token count: '{trimmed}'.";
            return false;
        }

        string? fw = null;
        bool? mounted = null;
        byte? mod = null;
        int? keys = null;
        byte? btns = null;

        for (int i = 1; i < parts.Length; i++)
        {
            int eq = parts[i].IndexOf('=');
            if (eq <= 0 || eq >= parts[i].Length - 1)
            {
                error = $"Malformed key=value token '{parts[i]}' in STATUS response.";
                return false;
            }

            string key = parts[i][..eq];
            string value = parts[i][(eq + 1)..];

            switch (key)
            {
                case "fw":
                    if (string.IsNullOrWhiteSpace(value))
                    {
                        error = "Empty fw field in STATUS response.";
                        return false;
                    }
                    fw = value;
                    break;

                case "mounted":
                    if (value == "1")
                        mounted = true;
                    else if (value == "0")
                        mounted = false;
                    else
                    {
                        error = $"Invalid mounted value '{value}' (expected 0 or 1).";
                        return false;
                    }
                    break;

                case "mod":
                    if (!TryParseHexByte(value, out byte parsedMod))
                    {
                        error = $"Invalid mod hex byte '{value}'.";
                        return false;
                    }
                    mod = parsedMod;
                    break;

                case "keys":
                    if (!int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out int parsedKeys) ||
                        parsedKeys < 0 || parsedKeys > 6)
                    {
                        error = $"Invalid keys count '{value}' (expected 0..6).";
                        return false;
                    }
                    keys = parsedKeys;
                    break;

                case "btns":
                    if (!TryParseHexByte(value, out byte parsedBtns))
                    {
                        error = $"Invalid btns hex byte '{value}'.";
                        return false;
                    }
                    btns = parsedBtns;
                    break;

                default:
                    // Ignore future forward-compatible extension fields while keeping required fields strict.
                    break;
            }
        }

        if (fw is null || mounted is null || mod is null || keys is null || btns is null)
        {
            error = $"Missing required STATUS fields in '{trimmed}'.";
            return false;
        }

        snapshot = new Esp32StatusSnapshot(
            FirmwareVersion: fw,
            IsMounted: mounted.Value,
            ModifierMask: mod.Value,
            PressedKeyCount: keys.Value,
            MouseButtonsMask: btns.Value,
            RawLine: trimmed);
        return true;
    }

    private static bool TryParseHexByte(string raw, out byte value)
    {
        value = 0;
        if (!raw.StartsWith("0x", StringComparison.OrdinalIgnoreCase) || raw.Length < 3 || raw.Length > 4)
            return false;

        return byte.TryParse(
            raw.AsSpan(2),
            NumberStyles.AllowHexSpecifier,
            CultureInfo.InvariantCulture,
            out value);
    }
}
