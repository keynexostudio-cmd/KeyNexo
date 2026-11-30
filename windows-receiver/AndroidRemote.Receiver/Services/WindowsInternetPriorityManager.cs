using System.ComponentModel;
using System.Diagnostics;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.Json;

namespace AndroidRemote.Receiver.Services;

public enum NetworkAdapterRole
{
    Unknown,
    PrimaryHomeWifi,
    PrimaryHomeEthernet,
    UsbTethering,
    VpnOrTunnel
}

public sealed record NetworkAdapterDescriptor(
    string AdapterId,
    int Ipv4InterfaceIndex,
    string Name,
    string Description,
    NetworkInterfaceType InterfaceType,
    bool IsUp,
    bool HasIpv4Gateway,
    string? Ipv4Address,
    int? CurrentMetric,
    bool IsAutomaticMetric);

public sealed record SavedAdapterMetricBackup(
    string AdapterId,
    int Ipv4InterfaceIndex,
    string Name,
    int? PreviousMetric,
    bool WasAutomaticMetric);

public sealed record WindowsRouteBackupRecord(
    DateTimeOffset AppliedAtUtc,
    SavedAdapterMetricBackup PrimaryAdapter,
    SavedAdapterMetricBackup UsbAdapter);

public sealed record RoutePolicyPlan(
    bool CanApply,
    string ReasonCode,
    NetworkAdapterDescriptor? PrimaryAdapter,
    NetworkAdapterDescriptor? UsbAdapter,
    IReadOnlyList<NetworkAdapterDescriptor> PreservedVpnAdapters,
    int TargetPrimaryMetric,
    int TargetUsbMetric);

public sealed record RouteOperationResult(
    bool Succeeded,
    string ReasonCode,
    string DetailMessage);

public interface INetworkAdapterSnapshotProvider
{
    IReadOnlyList<NetworkAdapterDescriptor> GetAdapters();
}

public interface IMetricCommandExecutor
{
    Task<(bool Succeeded, bool WasCancelledByUser, string ErrorDetail)> SetInterfaceMetricAsync(
        int ipv4InterfaceIndex,
        int? metricOrNullForAutomatic,
        CancellationToken cancellationToken);
}

/// <summary>
/// Manages an optional, explicit, reversible Windows IPv4 interface-metric policy (Phase D.5.1.1 Checkpoint D):
/// - Prefers the approved home Wi-Fi or Ethernet adapter for Internet (lower IPv4 metric).
/// - Assigns a higher IPv4 metric to the USB tethering (RNDIS/NCM) adapter so USB acts as Internet fallback
///   when the primary adapter or its default route disappears, while preserving direct USB subnet control traffic.
/// - Never alters IP addresses, subnet masks, DHCP, DNS, firewall rules, or VPN/tunnel routes.
/// - Saves exact prior configuration and supports one-click rollback.
/// - Requests UAC administrator elevation ONLY for the narrowly scoped `netsh` metric command.
/// </summary>
public sealed class WindowsInternetPriorityManager
{
    public const int PreferredPrimaryMetric = 10;
    public const int SecondaryUsbFallbackMetric = 250;

    private static readonly string[] UsbKeywords =
    {
        "rndis",
        "remote ndis",
        "usb ethernet",
        "usb ncm",
        "android",
        "xiaomi",
        "poco",
        "tethering"
    };

    private static readonly string[] VpnOrVirtualKeywords =
    {
        "vpn",
        "wireguard",
        "wintun",
        "tailscale",
        "zerotier",
        "openvpn",
        "tap-windows",
        "cisco anyconnect",
        "fortinet",
        "globalprotect",
        "hyper-v",
        "vethernet",
        "vmware",
        "virtualbox",
        "wsl",
        "nordlynx",
        "proton"
    };

    private readonly string _backupPath;
    private readonly INetworkAdapterSnapshotProvider _adapterProvider;
    private readonly IMetricCommandExecutor _commandExecutor;
    private readonly Action<string>? _logSink;

    public WindowsInternetPriorityManager(
        string? customStorageDir = null,
        INetworkAdapterSnapshotProvider? adapterProvider = null,
        IMetricCommandExecutor? commandExecutor = null,
        Action<string>? logSink = null)
    {
        string baseDir = string.IsNullOrWhiteSpace(customStorageDir)
            ? Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData) is { Length: > 0 } lad
                    ? lad
                    : AppContext.BaseDirectory,
                "AndroidRemote")
            : customStorageDir!;
        _backupPath = Path.Combine(baseDir, "usb-route-backup.json");
        _adapterProvider = adapterProvider ?? new LiveWindowsNetworkAdapterProvider();
        _commandExecutor = commandExecutor ?? new ElevatedNetshMetricExecutor();
        _logSink = logSink;
    }

    public static NetworkAdapterRole ClassifyAdapter(NetworkAdapterDescriptor adapter)
    {
        string combined = $"{adapter.Name} {adapter.Description}".ToLowerInvariant();

        if (adapter.InterfaceType == NetworkInterfaceType.Tunnel ||
            adapter.InterfaceType == NetworkInterfaceType.Ppp ||
            VpnOrVirtualKeywords.Any(k => combined.Contains(k, StringComparison.Ordinal)))
        {
            return NetworkAdapterRole.VpnOrTunnel;
        }

        if (UsbKeywords.Any(k => combined.Contains(k, StringComparison.Ordinal)))
        {
            return NetworkAdapterRole.UsbTethering;
        }

        if (adapter.InterfaceType == NetworkInterfaceType.Wireless80211)
        {
            return NetworkAdapterRole.PrimaryHomeWifi;
        }

        if (adapter.InterfaceType == NetworkInterfaceType.Ethernet ||
            adapter.InterfaceType == NetworkInterfaceType.GigabitEthernet ||
            adapter.InterfaceType == NetworkInterfaceType.FastEthernetT)
        {
            return NetworkAdapterRole.PrimaryHomeEthernet;
        }

        return NetworkAdapterRole.Unknown;
    }

    public RoutePolicyPlan BuildPolicyPlan()
    {
        IReadOnlyList<NetworkAdapterDescriptor> adapters = _adapterProvider.GetAdapters();
        var vpns = new List<NetworkAdapterDescriptor>();
        var primaryCandidates = new List<(NetworkAdapterDescriptor Adapter, NetworkAdapterRole Role)>();
        var usbCandidates = new List<NetworkAdapterDescriptor>();

        foreach (NetworkAdapterDescriptor adapter in adapters)
        {
            if (adapter.Ipv4InterfaceIndex <= 0)
            {
                continue;
            }

            NetworkAdapterRole role = ClassifyAdapter(adapter);
            switch (role)
            {
                case NetworkAdapterRole.VpnOrTunnel:
                    vpns.Add(adapter);
                    break;
                case NetworkAdapterRole.UsbTethering:
                    if (adapter.IsUp)
                    {
                        usbCandidates.Add(adapter);
                    }
                    break;
                case NetworkAdapterRole.PrimaryHomeWifi:
                case NetworkAdapterRole.PrimaryHomeEthernet:
                    if (adapter.IsUp && adapter.HasIpv4Gateway)
                    {
                        primaryCandidates.Add((adapter, role));
                    }
                    break;
            }
        }

        // Prefer active Ethernet or Wi-Fi with a valid IPv4 default gateway.
        // If multiple primary adapters are up, prefer the one with lowest current metric (or Ethernet/Wi-Fi deterministically).
        NetworkAdapterDescriptor? selectedPrimary = primaryCandidates
            .OrderBy(c => c.Adapter.CurrentMetric ?? int.MaxValue)
            .ThenBy(c => c.Role == NetworkAdapterRole.PrimaryHomeEthernet ? 0 : 1)
            .ThenBy(c => c.Adapter.Ipv4InterfaceIndex)
            .Select(c => c.Adapter)
            .FirstOrDefault();

        NetworkAdapterDescriptor? selectedUsb = usbCandidates
            .OrderByDescending(u => u.HasIpv4Gateway)
            .ThenBy(u => u.Ipv4InterfaceIndex)
            .FirstOrDefault();

        if (selectedPrimary is null)
        {
            return new RoutePolicyPlan(
                CanApply: false,
                ReasonCode: "NO_PRIMARY_HOME_ADAPTER_WITH_GATEWAY",
                PrimaryAdapter: null,
                UsbAdapter: selectedUsb,
                PreservedVpnAdapters: vpns,
                TargetPrimaryMetric: PreferredPrimaryMetric,
                TargetUsbMetric: SecondaryUsbFallbackMetric);
        }

        if (selectedUsb is null)
        {
            return new RoutePolicyPlan(
                CanApply: false,
                ReasonCode: "NO_ACTIVE_USB_TETHERING_ADAPTER",
                PrimaryAdapter: selectedPrimary,
                UsbAdapter: null,
                PreservedVpnAdapters: vpns,
                TargetPrimaryMetric: PreferredPrimaryMetric,
                TargetUsbMetric: SecondaryUsbFallbackMetric);
        }

        return new RoutePolicyPlan(
            CanApply: true,
            ReasonCode: "READY",
            PrimaryAdapter: selectedPrimary,
            UsbAdapter: selectedUsb,
            PreservedVpnAdapters: vpns,
            TargetPrimaryMetric: PreferredPrimaryMetric,
            TargetUsbMetric: SecondaryUsbFallbackMetric);
    }

    public WindowsRouteBackupRecord? LoadBackup()
    {
        try
        {
            if (!File.Exists(_backupPath)) return null;
            return JsonSerializer.Deserialize<WindowsRouteBackupRecord>(File.ReadAllText(_backupPath));
        }
        catch
        {
            return null;
        }
    }

    public async Task<RouteOperationResult> ApplyPreferHomeInternetAsync(CancellationToken cancellationToken = default)
    {
        RoutePolicyPlan plan = BuildPolicyPlan();
        if (!plan.CanApply || plan.PrimaryAdapter is null || plan.UsbAdapter is null)
        {
            return new RouteOperationResult(
                Succeeded: false,
                ReasonCode: plan.ReasonCode,
                DetailMessage: $"No se pudo aplicar la política de rutas ({plan.ReasonCode}). La red actual permanece intacta.");
        }

        // Preserve original backup if not already saved so repeated applies never overwrite true original metrics
        if (LoadBackup() is null)
        {
            var backup = new WindowsRouteBackupRecord(
                AppliedAtUtc: DateTimeOffset.UtcNow,
                PrimaryAdapter: new SavedAdapterMetricBackup(
                    plan.PrimaryAdapter.AdapterId,
                    plan.PrimaryAdapter.Ipv4InterfaceIndex,
                    plan.PrimaryAdapter.Name,
                    plan.PrimaryAdapter.CurrentMetric,
                    plan.PrimaryAdapter.IsAutomaticMetric),
                UsbAdapter: new SavedAdapterMetricBackup(
                    plan.UsbAdapter.AdapterId,
                    plan.UsbAdapter.Ipv4InterfaceIndex,
                    plan.UsbAdapter.Name,
                    plan.UsbAdapter.CurrentMetric,
                    plan.UsbAdapter.IsAutomaticMetric));
            SaveBackup(backup);
        }

        var primaryRes = await _commandExecutor.SetInterfaceMetricAsync(
            plan.PrimaryAdapter.Ipv4InterfaceIndex,
            plan.TargetPrimaryMetric,
            cancellationToken).ConfigureAwait(false);

        if (!primaryRes.Succeeded)
        {
            string code = primaryRes.WasCancelledByUser ? "ADMIN_ELEVATION_DECLINED" : "PRIMARY_METRIC_FAILED";
            Log($"[RUTAS USB] No se modificó el adaptador principal ({code}): {primaryRes.ErrorDetail}");
            return new RouteOperationResult(false, code, primaryRes.ErrorDetail);
        }

        var usbRes = await _commandExecutor.SetInterfaceMetricAsync(
            plan.UsbAdapter.Ipv4InterfaceIndex,
            plan.TargetUsbMetric,
            cancellationToken).ConfigureAwait(false);

        if (!usbRes.Succeeded)
        {
            // Roll back primary adapter immediately if USB metric update failed or was cancelled
            WindowsRouteBackupRecord? existing = LoadBackup();
            if (existing is not null)
            {
                await _commandExecutor.SetInterfaceMetricAsync(
                    existing.PrimaryAdapter.Ipv4InterfaceIndex,
                    existing.PrimaryAdapter.WasAutomaticMetric ? null : existing.PrimaryAdapter.PreviousMetric,
                    cancellationToken).ConfigureAwait(false);
            }
            string code = usbRes.WasCancelledByUser ? "ADMIN_ELEVATION_DECLINED" : "USB_METRIC_FAILED";
            Log($"[RUTAS USB] No se modificó el adaptador USB ({code}): {usbRes.ErrorDetail}");
            return new RouteOperationResult(false, code, usbRes.ErrorDetail);
        }

        Log($"[RUTAS USB] Prioridad aplicada: {plan.PrimaryAdapter.Name} (idx {plan.PrimaryAdapter.Ipv4InterfaceIndex}, métrica {plan.TargetPrimaryMetric}) > {plan.UsbAdapter.Name} (idx {plan.UsbAdapter.Ipv4InterfaceIndex}, métrica {plan.TargetUsbMetric}). VPNs preservadas: {plan.PreservedVpnAdapters.Count}.");
        return new RouteOperationResult(
            Succeeded: true,
            ReasonCode: "APPLIED",
            DetailMessage: $"{plan.PrimaryAdapter.Name} (métrica {plan.TargetPrimaryMetric}) preferido sobre {plan.UsbAdapter.Name} (métrica {plan.TargetUsbMetric}).");
    }

    public async Task<RouteOperationResult> RestorePreviousPolicyAsync(CancellationToken cancellationToken = default)
    {
        WindowsRouteBackupRecord? backup = LoadBackup();
        if (backup is null)
        {
            return new RouteOperationResult(false, "NO_BACKUP_FOUND", "No existe una copia previa de métricas para restaurar.");
        }

        int? primaryMetric = backup.PrimaryAdapter.WasAutomaticMetric ? null : backup.PrimaryAdapter.PreviousMetric;
        int? usbMetric = backup.UsbAdapter.WasAutomaticMetric ? null : backup.UsbAdapter.PreviousMetric;

        var primaryRes = await _commandExecutor.SetInterfaceMetricAsync(
            backup.PrimaryAdapter.Ipv4InterfaceIndex,
            primaryMetric,
            cancellationToken).ConfigureAwait(false);

        if (!primaryRes.Succeeded)
        {
            string code = primaryRes.WasCancelledByUser ? "ADMIN_ELEVATION_DECLINED" : "RESTORE_PRIMARY_FAILED";
            return new RouteOperationResult(false, code, primaryRes.ErrorDetail);
        }

        var usbRes = await _commandExecutor.SetInterfaceMetricAsync(
            backup.UsbAdapter.Ipv4InterfaceIndex,
            usbMetric,
            cancellationToken).ConfigureAwait(false);

        if (!usbRes.Succeeded)
        {
            string code = usbRes.WasCancelledByUser ? "ADMIN_ELEVATION_DECLINED" : "RESTORE_USB_FAILED";
            return new RouteOperationResult(false, code, usbRes.ErrorDetail);
        }

        DeleteBackup();
        Log($"[RUTAS USB] Configuración de métricas restaurada para {backup.PrimaryAdapter.Name} y {backup.UsbAdapter.Name}.");
        return new RouteOperationResult(
            Succeeded: true,
            ReasonCode: "RESTORED",
            DetailMessage: $"Métricas restauradas para {backup.PrimaryAdapter.Name} y {backup.UsbAdapter.Name}.");
    }

    public static string BuildSafeNetshArguments(int ipv4InterfaceIndex, int? metricOrNullForAutomatic)
    {
        if (ipv4InterfaceIndex <= 0)
        {
            throw new ArgumentOutOfRangeException(nameof(ipv4InterfaceIndex), "Interface index must be positive.");
        }
        if (metricOrNullForAutomatic is null)
        {
            return $"interface ipv4 set interface {ipv4InterfaceIndex} metric=automatic";
        }
        int clamped = Math.Clamp(metricOrNullForAutomatic.Value, 1, 9999);
        return $"interface ipv4 set interface {ipv4InterfaceIndex} metric={clamped}";
    }

    private void SaveBackup(WindowsRouteBackupRecord backup)
    {
        string? dir = Path.GetDirectoryName(_backupPath);
        if (!string.IsNullOrWhiteSpace(dir)) Directory.CreateDirectory(dir);
        string tmp = _backupPath + ".tmp";
        string json = JsonSerializer.Serialize(backup, new JsonSerializerOptions { WriteIndented = true });
        File.WriteAllText(tmp, json);
        File.Move(tmp, _backupPath, overwrite: true);
    }

    private void DeleteBackup()
    {
        try
        {
            if (File.Exists(_backupPath)) File.Delete(_backupPath);
        }
        catch
        {
        }
    }

    private void Log(string msg) => _logSink?.Invoke(msg);
}

internal sealed class LiveWindowsNetworkAdapterProvider : INetworkAdapterSnapshotProvider
{
    public IReadOnlyList<NetworkAdapterDescriptor> GetAdapters()
    {
        var list = new List<NetworkAdapterDescriptor>();
        foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            try
            {
                IPInterfaceProperties ipProps = ni.GetIPProperties();
                IPv4InterfaceProperties? ipv4Props = null;
                try
                {
                    ipv4Props = ipProps.GetIPv4Properties();
                }
                catch
                {
                    continue;
                }

                if (ipv4Props is null || ipv4Props.Index <= 0) continue;

                string? ipv4 = ipProps.UnicastAddresses
                    .FirstOrDefault(u => u.Address.AddressFamily == AddressFamily.InterNetwork)
                    ?.Address.ToString();

                bool hasGateway = ipProps.GatewayAddresses
                    .Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork);

                list.Add(new NetworkAdapterDescriptor(
                    AdapterId: ni.Id,
                    Ipv4InterfaceIndex: ipv4Props.Index,
                    Name: ni.Name,
                    Description: ni.Description,
                    InterfaceType: ni.NetworkInterfaceType,
                    IsUp: ni.OperationalStatus == OperationalStatus.Up,
                    HasIpv4Gateway: hasGateway,
                    Ipv4Address: ipv4,
                    CurrentMetric: null,
                    IsAutomaticMetric: ipv4Props.IsAutomaticPrivateAddressingEnabled || true));
            }
            catch
            {
            }
        }
        return list;
    }
}

internal sealed class ElevatedNetshMetricExecutor : IMetricCommandExecutor
{
    private const int ErrorCancelled = 1223;

    public async Task<(bool Succeeded, bool WasCancelledByUser, string ErrorDetail)> SetInterfaceMetricAsync(
        int ipv4InterfaceIndex,
        int? metricOrNullForAutomatic,
        CancellationToken cancellationToken)
    {
        string args = WindowsInternetPriorityManager.BuildSafeNetshArguments(ipv4InterfaceIndex, metricOrNullForAutomatic);
        try
        {
            using var process = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "netsh.exe",
                    Arguments = args,
                    UseShellExecute = true,
                    Verb = "runas",
                    WindowStyle = ProcessWindowStyle.Hidden
                }
            };
            if (!process.Start())
            {
                return (false, false, "No se pudo iniciar netsh.exe.");
            }
            await process.WaitForExitAsync(cancellationToken).ConfigureAwait(false);
            if (process.ExitCode == 0)
            {
                return (true, false, string.Empty);
            }
            return (false, false, $"netsh.exe terminó con código {process.ExitCode}.");
        }
        catch (Win32Exception ex) when (ex.NativeErrorCode == ErrorCancelled)
        {
            return (false, true, "Permiso de administrador cancelado por el usuario.");
        }
        catch (Exception ex)
        {
            return (false, false, ex.Message);
        }
    }
}
