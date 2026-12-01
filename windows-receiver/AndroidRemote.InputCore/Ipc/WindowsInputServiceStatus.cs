using System.Runtime.InteropServices;

namespace AndroidRemote.InputCore.Ipc;

public sealed record WindowsInputServiceSnapshot(
    bool IsInstalled,
    bool IsRunning,
    uint RawServiceState,
    bool IsProtectedInstallReady,
    string ProtectedInstallDetail);

/// <summary>
/// Read-only Win32 Service Control Manager status query for AndroidRemoteInputService
/// (Phase D.5.1.2.3). Requires ZERO administrator privileges (SC_MANAGER_CONNECT + SERVICE_QUERY_STATUS).
/// </summary>
public static class WindowsInputServiceStatus
{
    public const string ServiceName = "AndroidRemoteInputService";
    public const string ServiceDisplayName = "AndroidRemote Input Service (Experimental D.5.1.2.3)";

    private const uint SC_MANAGER_CONNECT = 0x0001;
    private const uint SERVICE_QUERY_STATUS = 0x0004;
    private const uint SERVICE_RUNNING = 0x00000004;

    [StructLayout(LayoutKind.Sequential)]
    private struct SERVICE_STATUS
    {
        public uint dwServiceType;
        public uint dwCurrentState;
        public uint dwControlsAccepted;
        public uint dwWin32ExitCode;
        public uint dwServiceSpecificExitCode;
        public uint dwCheckPoint;
        public uint dwWaitHint;
    }

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern IntPtr OpenSCManagerW(string? lpMachineName, string? lpDatabaseName, uint dwDesiredAccess);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern IntPtr OpenServiceW(IntPtr hSCManager, string lpServiceName, uint dwDesiredAccess);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool QueryServiceStatus(IntPtr hService, out SERVICE_STATUS lpServiceStatus);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseServiceHandle(IntPtr hSCObject);

    public static WindowsInputServiceSnapshot QueryStatus(string? protectedInstallRoot = null)
    {
        string root = string.IsNullOrWhiteSpace(protectedInstallRoot)
            ? BrokerInstallationValidator.DefaultProtectedInstallRoot
            : protectedInstallRoot!;
        string expectedBrokerExe = Path.Combine(root, "AndroidRemote.InputBroker.exe");
        DeploymentValidationResult dep = BrokerInstallationValidator.ValidateExecutableDeployment(
            expectedBrokerExe,
            root,
            requireAclCheck: true);

        IntPtr scm = OpenSCManagerW(null, null, SC_MANAGER_CONNECT);
        if (scm == IntPtr.Zero)
        {
            return new WindowsInputServiceSnapshot(false, false, 0, dep.IsValid, dep.ReasonCode);
        }

        try
        {
            IntPtr svc = OpenServiceW(scm, ServiceName, SERVICE_QUERY_STATUS);
            if (svc == IntPtr.Zero)
            {
                return new WindowsInputServiceSnapshot(false, false, 0, dep.IsValid, dep.ReasonCode);
            }

            try
            {
                if (QueryServiceStatus(svc, out SERVICE_STATUS st))
                {
                    return new WindowsInputServiceSnapshot(
                        IsInstalled: true,
                        IsRunning: st.dwCurrentState == SERVICE_RUNNING,
                        RawServiceState: st.dwCurrentState,
                        IsProtectedInstallReady: dep.IsValid,
                        ProtectedInstallDetail: dep.ReasonCode);
                }
                return new WindowsInputServiceSnapshot(true, false, 0, dep.IsValid, dep.ReasonCode);
            }
            finally
            {
                CloseServiceHandle(svc);
            }
        }
        finally
        {
            CloseServiceHandle(scm);
        }
    }
}
