using Microsoft.Win32;

namespace AndroidRemote.Receiver.Services;

public interface IStartupRegistryStore
{
    string? ReadRunValue(string valueName);
    void WriteRunValue(string valueName, string commandLine);
    void DeleteRunValue(string valueName);
}

/// <summary>
/// Manages optional per-user Windows sign-in auto-start via standard HKCU\...\Run
/// (Phase D.5.1.1 Checkpoint E).
/// - Requires ZERO administrator privileges.
/// - Disabled by default until explicitly enabled by the user.
/// - Visible and controllable in Windows Settings -> Apps -> Startup and Task Manager.
/// - Never creates hidden services or bypasses Windows user controls.
/// </summary>
public sealed class WindowsStartupManager
{
    public const string RunRegistrySubKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    public const string DefaultValueName = "AndroidRemoteReceiver";
    public const string MinimizedFlag = "--minimized";

    private readonly IStartupRegistryStore _store;
    private readonly Func<string?> _executablePathProvider;
    private readonly string _valueName;
    private readonly Action<string>? _logSink;

    public WindowsStartupManager(
        IStartupRegistryStore? store = null,
        Func<string?>? executablePathProvider = null,
        string valueName = DefaultValueName,
        Action<string>? logSink = null)
    {
        _store = store ?? new HkcuRunRegistryStore();
        _executablePathProvider = executablePathProvider ?? (() => Environment.ProcessPath);
        _valueName = string.IsNullOrWhiteSpace(valueName) ? DefaultValueName : valueName.Trim();
        _logSink = logSink;
    }

    public bool IsEnabled()
    {
        try
        {
            string? value = _store.ReadRunValue(_valueName);
            return !string.IsNullOrWhiteSpace(value);
        }
        catch
        {
            return false;
        }
    }

    public bool IsMinimizedConfigured()
    {
        try
        {
            string? value = _store.ReadRunValue(_valueName);
            return !string.IsNullOrWhiteSpace(value) &&
                   value.Contains(MinimizedFlag, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    public (bool Succeeded, string? Error) SetEnabled(bool enabled, bool startMinimized)
    {
        try
        {
            if (!enabled)
            {
                _store.DeleteRunValue(_valueName);
                _logSink?.Invoke("[INICIO WINDOWS] Inicio automático al iniciar sesión desactivado.");
                return (true, null);
            }

            string? exePath = _executablePathProvider()?.Trim();
            if (string.IsNullOrWhiteSpace(exePath))
            {
                return (false, "No se pudo determinar la ruta del ejecutable actual.");
            }

            string command = BuildStartupCommandLine(exePath, startMinimized);
            _store.WriteRunValue(_valueName, command);
            _logSink?.Invoke($"[INICIO WINDOWS] Inicio automático activado ({(startMinimized ? "minimizado en bandeja" : "ventana visible")}).");
            return (true, null);
        }
        catch (Exception ex)
        {
            _logSink?.Invoke($"[INICIO WINDOWS] Error al actualizar el inicio automático: {ex.Message}");
            return (false, ex.Message);
        }
    }

    public static string BuildStartupCommandLine(string executablePath, bool startMinimized)
    {
        string cleanPath = executablePath.Trim().Trim('"');
        return startMinimized
            ? $"\"{cleanPath}\" {MinimizedFlag}"
            : $"\"{cleanPath}\"";
    }

    public static (int Port, bool StartMinimized) ParseLaunchArguments(string[] args, int defaultPort = 45678)
    {
        int port = defaultPort;
        bool minimized = false;
        foreach (string raw in args)
        {
            if (string.IsNullOrWhiteSpace(raw)) continue;
            string arg = raw.Trim();
            if (arg.Equals(MinimizedFlag, StringComparison.OrdinalIgnoreCase) ||
                arg.Equals("--tray", StringComparison.OrdinalIgnoreCase))
            {
                minimized = true;
            }
            else if (int.TryParse(arg, out int customPort) && customPort is > 0 and <= 65535)
            {
                port = customPort;
            }
        }
        return (port, minimized);
    }
}

internal sealed class HkcuRunRegistryStore : IStartupRegistryStore
{
    public string? ReadRunValue(string valueName)
    {
        using RegistryKey? key = Registry.CurrentUser.OpenSubKey(WindowsStartupManager.RunRegistrySubKey, writable: false);
        return key?.GetValue(valueName) as string;
    }

    public void WriteRunValue(string valueName, string commandLine)
    {
        using RegistryKey key = Registry.CurrentUser.CreateSubKey(WindowsStartupManager.RunRegistrySubKey, writable: true)
            ?? throw new InvalidOperationException("No se pudo abrir la clave HKCU Run.");
        key.SetValue(valueName, commandLine, RegistryValueKind.String);
    }

    public void DeleteRunValue(string valueName)
    {
        using RegistryKey? key = Registry.CurrentUser.OpenSubKey(WindowsStartupManager.RunRegistrySubKey, writable: true);
        if (key?.GetValue(valueName) is not null)
        {
            key.DeleteValue(valueName, throwOnMissingValue: false);
        }
    }
}
