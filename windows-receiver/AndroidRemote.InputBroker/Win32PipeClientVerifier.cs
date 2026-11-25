using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;

namespace AndroidRemote.InputBroker;

public readonly record struct VerifiedPipeClientIdentity(
    bool IsVerified,
    int ProcessId,
    int WindowsSessionId,
    string UserSid,
    string ExecutablePath,
    string FailureReason,
    long ProcessCreationTimeUtcTicks = 0);

public interface IPipeClientVerifier
{
    VerifiedPipeClientIdentity VerifyConnectedClient(NamedPipeServerStream pipeStream);
    bool IsInteractiveDefaultDesktop(out string desktopName);
}

/// <summary>
/// Verifica la identidad real del proceso cliente conectado al Named Pipe mediante APIs Win32
/// oficiales: GetNamedPipeClientProcessId, OpenProcess, QueryFullProcessImageNameW,
/// ProcessIdToSessionId y OpenProcessToken/GetTokenInformation(TokenUser).
/// </summary>
public sealed class Win32PipeClientVerifier : IPipeClientVerifier
{
    private const uint PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
    private const uint TOKEN_QUERY = 0x0008;
    private const int TokenUser = 1;
    private const int UOI_NAME = 2;

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetNamedPipeClientProcessId(SafeHandle pipe, out uint clientProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint dwDesiredAccess, bool bInheritHandle, uint dwProcessId);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool QueryFullProcessImageNameW(IntPtr hProcess, uint dwFlags, StringBuilder lpExeName, ref uint lpdwSize);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool ProcessIdToSessionId(uint dwProcessId, out uint pSessionId);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(IntPtr processHandle, uint desiredAccess, out IntPtr tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool GetTokenInformation(IntPtr tokenHandle, int tokenInfoClass, IntPtr tokenInfo, int tokenInfoLength, out int returnLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr hObject);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetProcessTimes(IntPtr hProcess, out long creationTime, out long exitTime, out long kernelTime, out long userTime);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseDesktop(IntPtr hDesktop);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetThreadDesktop(uint dwThreadId);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();

    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool GetUserObjectInformationW(IntPtr hObj, int nIndex, IntPtr pvInfo, uint nLength, out uint lpnLengthNeeded);

    public VerifiedPipeClientIdentity VerifyConnectedClient(NamedPipeServerStream pipeStream)
    {
        if (!GetNamedPipeClientProcessId(pipeStream.SafePipeHandle, out uint clientPid) || clientPid == 0)
        {
            int err = Marshal.GetLastWin32Error();
            return new VerifiedPipeClientIdentity(false, 0, -1, string.Empty, string.Empty, $"GET_CLIENT_PID_FAILED:{err}");
        }

        if (!ProcessIdToSessionId(clientPid, out uint sessionId))
        {
            int err = Marshal.GetLastWin32Error();
            return new VerifiedPipeClientIdentity(false, (int)clientPid, -1, string.Empty, string.Empty, $"GET_SESSION_ID_FAILED:{err}");
        }

        IntPtr hProc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, clientPid);
        if (hProc == IntPtr.Zero)
        {
            int err = Marshal.GetLastWin32Error();
            return new VerifiedPipeClientIdentity(false, (int)clientPid, (int)sessionId, string.Empty, string.Empty, $"OPEN_PROCESS_FAILED:{err}");
        }

        IntPtr hToken = IntPtr.Zero;
        try
        {
            uint capacity = 1024;
            var pathBuf = new StringBuilder((int)capacity);
            if (!QueryFullProcessImageNameW(hProc, 0, pathBuf, ref capacity))
            {
                int err = Marshal.GetLastWin32Error();
                return new VerifiedPipeClientIdentity(false, (int)clientPid, (int)sessionId, string.Empty, string.Empty, $"QUERY_IMAGE_FAILED:{err}");
            }
            string exePath = Path.GetFullPath(pathBuf.ToString());

            if (!OpenProcessToken(hProc, TOKEN_QUERY, out hToken))
            {
                int err = Marshal.GetLastWin32Error();
                return new VerifiedPipeClientIdentity(false, (int)clientPid, (int)sessionId, string.Empty, exePath, $"OPEN_TOKEN_FAILED:{err}");
            }

            GetTokenInformation(hToken, TokenUser, IntPtr.Zero, 0, out int needed);
            if (needed <= 0)
            {
                return new VerifiedPipeClientIdentity(false, (int)clientPid, (int)sessionId, string.Empty, exePath, "TOKEN_USER_SIZE_ZERO");
            }

            IntPtr buf = Marshal.AllocHGlobal(needed);
            try
            {
                if (!GetTokenInformation(hToken, TokenUser, buf, needed, out _))
                {
                    int err = Marshal.GetLastWin32Error();
                    return new VerifiedPipeClientIdentity(false, (int)clientPid, (int)sessionId, string.Empty, exePath, $"GET_TOKEN_USER_FAILED:{err}");
                }

                IntPtr pSid = Marshal.ReadIntPtr(buf);
                var sid = new SecurityIdentifier(pSid);
                long creationTicks = GetProcessTimes(hProc, out long ct, out _, out _, out _) ? ct : 0;
                return new VerifiedPipeClientIdentity(true, (int)clientPid, (int)sessionId, sid.Value, exePath, string.Empty, creationTicks);
            }
            finally
            {
                Marshal.FreeHGlobal(buf);
            }
        }
        finally
        {
            if (hToken != IntPtr.Zero) CloseHandle(hToken);
            CloseHandle(hProc);
        }
    }

    public bool IsInteractiveDefaultDesktop(out string desktopName)
    {
        desktopName = string.Empty;
        const uint DESKTOP_READOBJECTS = 0x0001;
        IntPtr hDesk = OpenInputDesktop(0, false, DESKTOP_READOBJECTS);
        bool shouldClose = hDesk != IntPtr.Zero;
        if (hDesk == IntPtr.Zero)
        {
            hDesk = GetThreadDesktop(GetCurrentThreadId());
            if (hDesk == IntPtr.Zero) return false;
        }

        try
        {
            GetUserObjectInformationW(hDesk, UOI_NAME, IntPtr.Zero, 0, out uint needed);
            if (needed == 0 || needed > 512) return false;

            IntPtr buf = Marshal.AllocHGlobal((int)needed);
            try
            {
                if (!GetUserObjectInformationW(hDesk, UOI_NAME, buf, needed, out _))
                {
                    return false;
                }
                desktopName = Marshal.PtrToStringUni(buf) ?? string.Empty;
                return string.Equals(desktopName, "Default", StringComparison.OrdinalIgnoreCase);
            }
            finally
            {
                Marshal.FreeHGlobal(buf);
            }
        }
        finally
        {
            if (shouldClose) CloseDesktop(hDesk);
        }
    }
}
