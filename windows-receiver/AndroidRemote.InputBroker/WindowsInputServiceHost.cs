using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Principal;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputBroker;

/// <summary>
/// Minimal, native Win32 Service Control Manager (SCM) host for AndroidRemoteInputService
/// (Phase D.5.1.2.3). Zero external NuGet dependencies.
///
/// Architecture (Session 0 -> Active Interactive Console Session):
/// 1. Runs in Session 0 as NT AUTHORITY\SYSTEM after explicit local admin installation into
///    C:\Program Files\AndroidRemote.
/// 2. Monitors WTSGetActiveConsoleSessionId() and spawns a single narrowly scoped
///    `AndroidRemote.InputBroker.exe --session-worker --session <id>` in the active console session
///    using DuplicateTokenEx + TokenSessionId + CreateProcessAsUserW.
/// 3. Never executes arbitrary commands, never modifies UAC policies, never auto-approves UAC.
/// </summary>
internal static class WindowsInputServiceHost
{
    private const uint SERVICE_WIN32_OWN_PROCESS = 0x00000010;
    private const uint SERVICE_STOPPED = 0x00000001;
    private const uint SERVICE_START_PENDING = 0x00000002;
    private const uint SERVICE_STOP_PENDING = 0x00000003;
    private const uint SERVICE_RUNNING = 0x00000004;
    private const uint SERVICE_ACCEPT_STOP = 0x00000001;
    private const uint SERVICE_ACCEPT_SHUTDOWN = 0x00000004;
    private const uint SERVICE_CONTROL_STOP = 0x00000001;
    private const uint SERVICE_CONTROL_SHUTDOWN = 0x00000005;

    private const uint TOKEN_DUPLICATE = 0x0002;
    private const uint TOKEN_QUERY = 0x0008;
    private const uint TOKEN_ASSIGN_PRIMARY = 0x0001;
    private const uint TOKEN_ADJUST_SESSIONID = 0x0100;
    private const uint MAXIMUM_ALLOWED = 0x02000000;
    private const int SecurityIdentification = 2;
    private const int TokenPrimary = 1;
    private const int TokenSessionId = 12;
    private const uint CREATE_NO_WINDOW = 0x08000000;

    private delegate void ServiceMainCallback(uint argc, IntPtr argv);
    private delegate uint ServiceCtrlHandlerEx(uint control, uint eventType, IntPtr eventData, IntPtr context);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct SERVICE_TABLE_ENTRY
    {
        public string? lpServiceName;
        public ServiceMainCallback? lpServiceProc;
    }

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

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct STARTUPINFO
    {
        public int cb;
        public string? lpReserved;
        public string? lpDesktop;
        public string? lpTitle;
        public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
        public short wShowWindow, cbReserved2;
        public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_INFORMATION
    {
        public IntPtr hProcess;
        public IntPtr hThread;
        public uint dwProcessId;
        public uint dwThreadId;
    }

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool StartServiceCtrlDispatcherW(SERVICE_TABLE_ENTRY[] lpServiceTable);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern IntPtr RegisterServiceCtrlHandlerExW(string lpServiceName, ServiceCtrlHandlerEx lpHandlerProc, IntPtr lpContext);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetServiceStatus(IntPtr hServiceStatus, ref SERVICE_STATUS lpServiceStatus);

    [DllImport("kernel32.dll")]
    private static extern uint WTSGetActiveConsoleSessionId();

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool OpenProcessToken(IntPtr processHandle, uint desiredAccess, out IntPtr tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DuplicateTokenEx(
        IntPtr hExistingToken,
        uint dwDesiredAccess,
        IntPtr lpTokenAttributes,
        int impersonationLevel,
        int tokenType,
        out IntPtr phNewToken);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetTokenInformation(IntPtr tokenHandle, int tokenInformationClass, ref uint tokenInformation, uint tokenInformationLength);

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessAsUserW(
        IntPtr hToken,
        string? lpApplicationName,
        string lpCommandLine,
        IntPtr lpProcessAttributes,
        IntPtr lpThreadAttributes,
        [MarshalAs(UnmanagedType.Bool)] bool bInheritHandles,
        uint dwCreationFlags,
        IntPtr lpEnvironment,
        string? lpCurrentDirectory,
        ref STARTUPINFO lpStartupInfo,
        out PROCESS_INFORMATION lpProcessInformation);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr hObject);

    private static IntPtr _statusHandle;
    private static SERVICE_STATUS _status;
    private static readonly ManualResetEventSlim _stopEvent = new(false);
    private static ServiceCtrlHandlerEx? _ctrlHandlerRef;

    public static int RunAsScmService()
    {
        if (!IsRunningAsLocalSystem())
        {
            Console.Error.WriteLine("[INPUT_SERVICE] El modo --service solo puede ejecutarse bajo NT AUTHORITY\\SYSTEM desde SCM.");
            return 5;
        }

        _ctrlHandlerRef = OnServiceControl;
        var table = new[]
        {
            new SERVICE_TABLE_ENTRY
            {
                lpServiceName = WindowsInputServiceStatus.ServiceName,
                lpServiceProc = ServiceMain
            },
            new SERVICE_TABLE_ENTRY { lpServiceName = null, lpServiceProc = null }
        };

        return StartServiceCtrlDispatcherW(table) ? 0 : Marshal.GetLastWin32Error();
    }

    public static int RunSessionWorker(int expectedSessionId)
    {
        if (!IsRunningAsLocalSystem())
        {
            Console.Error.WriteLine("[INPUT_WORKER] El modo --session-worker requiere contexto NT AUTHORITY\\SYSTEM.");
            return 5;
        }

        string exePath = Environment.ProcessPath ?? string.Empty;
        DeploymentValidationResult dep = BrokerInstallationValidator.ValidateExecutableDeployment(
            exePath,
            BrokerInstallationValidator.DefaultProtectedInstallRoot,
            requireAclCheck: true);
        if (!dep.IsValid)
        {
            Console.Error.WriteLine($"[INPUT_WORKER] Despliegue rechazado ({dep.ReasonCode}): {dep.Detail}");
            return 3;
        }

        // Dedicated windowless desktop-switching injector ready for Default and Winlogon desktops
        using var desktopInjector = new DesktopSwitchingInputInjector();
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        // Standby loop ready to host authenticated BrokerPipeServer once local receiver grant is activated
        try
        {
            while (!cts.IsCancellationRequested)
            {
                Thread.Sleep(500);
            }
        }
        catch (OperationCanceledException)
        {
        }
        return 0;
    }

    private static void ServiceMain(uint argc, IntPtr argv)
    {
        _statusHandle = RegisterServiceCtrlHandlerExW(WindowsInputServiceStatus.ServiceName, _ctrlHandlerRef!, IntPtr.Zero);
        if (_statusHandle == IntPtr.Zero) return;

        UpdateStatus(SERVICE_START_PENDING);
        UpdateStatus(SERVICE_RUNNING);

        uint currentWorkerSession = 0xFFFFFFFF;
        Process? activeWorker = null;

        try
        {
            while (!_stopEvent.Wait(TimeSpan.FromSeconds(2)))
            {
                uint consoleSession = WTSGetActiveConsoleSessionId();
                if (consoleSession == 0xFFFFFFFF || consoleSession == 0)
                {
                    TerminateWorker(ref activeWorker);
                    currentWorkerSession = 0xFFFFFFFF;
                    continue;
                }

                bool workerDead = activeWorker is null || activeWorker.HasExited;
                if (workerDead || currentWorkerSession != consoleSession)
                {
                    TerminateWorker(ref activeWorker);
                    activeWorker = TryLaunchSessionWorker(consoleSession);
                    currentWorkerSession = activeWorker is not null ? consoleSession : 0xFFFFFFFF;
                }
            }
        }
        finally
        {
            TerminateWorker(ref activeWorker);
            UpdateStatus(SERVICE_STOPPED);
        }
    }

    private static uint OnServiceControl(uint control, uint eventType, IntPtr eventData, IntPtr context)
    {
        if (control is SERVICE_CONTROL_STOP or SERVICE_CONTROL_SHUTDOWN)
        {
            UpdateStatus(SERVICE_STOP_PENDING);
            _stopEvent.Set();
        }
        return 0;
    }

    private static void UpdateStatus(uint state)
    {
        _status = new SERVICE_STATUS
        {
            dwServiceType = SERVICE_WIN32_OWN_PROCESS,
            dwCurrentState = state,
            dwControlsAccepted = state == SERVICE_RUNNING ? (SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN) : 0
        };
        SetServiceStatus(_statusHandle, ref _status);
    }

    private static Process? TryLaunchSessionWorker(uint sessionId)
    {
        string exePath = Environment.ProcessPath ?? string.Empty;
        if (string.IsNullOrWhiteSpace(exePath)) return null;

        if (!OpenProcessToken(Process.GetCurrentProcess().Handle, TOKEN_DUPLICATE | TOKEN_QUERY | TOKEN_ASSIGN_PRIMARY | TOKEN_ADJUST_SESSIONID, out IntPtr currentToken))
            return null;

        IntPtr dupToken = IntPtr.Zero;
        try
        {
            if (!DuplicateTokenEx(currentToken, MAXIMUM_ALLOWED, IntPtr.Zero, SecurityIdentification, TokenPrimary, out dupToken))
                return null;

            uint targetSession = sessionId;
            if (!SetTokenInformation(dupToken, TokenSessionId, ref targetSession, sizeof(uint)))
                return null;

            var si = new STARTUPINFO
            {
                cb = Marshal.SizeOf<STARTUPINFO>(),
                lpDesktop = @"winsta0\default"
            };
            string cmdLine = $"\"{exePath}\" --session-worker --session {sessionId}";
            if (!CreateProcessAsUserW(
                    dupToken,
                    exePath,
                    cmdLine,
                    IntPtr.Zero,
                    IntPtr.Zero,
                    bInheritHandles: false,
                    CREATE_NO_WINDOW,
                    IntPtr.Zero,
                    Path.GetDirectoryName(exePath),
                    ref si,
                    out PROCESS_INFORMATION pi))
            {
                return null;
            }

            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
            try { return Process.GetProcessById((int)pi.dwProcessId); } catch { return null; }
        }
        finally
        {
            if (dupToken != IntPtr.Zero) CloseHandle(dupToken);
            CloseHandle(currentToken);
        }
    }

    private static void TerminateWorker(ref Process? worker)
    {
        if (worker is null) return;
        try
        {
            if (!worker.HasExited) worker.Kill(entireProcessTree: true);
        }
        catch { }
        try { worker.Dispose(); } catch { }
        worker = null;
    }

    private static bool IsRunningAsLocalSystem()
    {
        try
        {
            using WindowsIdentity id = WindowsIdentity.GetCurrent();
            return id.IsSystem;
        }
        catch
        {
            return false;
        }
    }
}
