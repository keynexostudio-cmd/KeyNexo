using System.Reflection;
using System.Security.Cryptography;

namespace AndroidRemote.Receiver.Services;

public sealed record ReceiverBuildIdentity(
    string AppVersion,
    string Phase,
    string BuildId,
    string BuildDateLocal,
    string ExecutablePath,
    string LoadedDllPath,
    string LoadedDllSha256Short);

public static class BuildIdentity
{
    public const string CurrentPhase = "Phase D.2.6.2";

    private static readonly Lazy<ReceiverBuildIdentity> Cached = new(Compute);

    public static ReceiverBuildIdentity Current => Cached.Value;

    private static ReceiverBuildIdentity Compute()
    {
        Assembly asm = typeof(BuildIdentity).Assembly;
        string appVer = asm.GetName().Version?.ToString(4) ?? "1.2.6.2";
        string infoVer = asm.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion
            ?? $"{appVer}-phase-d.2.6.2";

        string exePath = Environment.ProcessPath ?? string.Empty;
        string dllPath = asm.Location;

        string buildDate = "—";
        string shaShort = "—";
        try
        {
            if (!string.IsNullOrWhiteSpace(dllPath) && File.Exists(dllPath))
            {
                buildDate = File.GetLastWriteTime(dllPath).ToString("yyyy-MM-dd HH:mm:ss");
                byte[] hash = SHA256.HashData(File.ReadAllBytes(dllPath));
                shaShort = Convert.ToHexString(hash)[..12];
            }
        }
        catch
        {
        }

        string buildId = $"{infoVer} ({shaShort})";
        return new ReceiverBuildIdentity(
            AppVersion: appVer,
            Phase: CurrentPhase,
            BuildId: buildId,
            BuildDateLocal: buildDate,
            ExecutablePath: string.IsNullOrWhiteSpace(exePath) ? "—" : exePath,
            LoadedDllPath: string.IsNullOrWhiteSpace(dllPath) ? "—" : dllPath,
            LoadedDllSha256Short: shaShort);
    }
}
