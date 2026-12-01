using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;

namespace AndroidRemote.Receiver.Input;

public enum WindowsDesktopKind
{
    Unknown,
    Default,
    WinlogonSecureDesktop,
    ScreenSaver
}

public enum AdvancedControlCapabilityState
{
    StandardControl,
    ElevatedAppsAvailable,
    SecureDesktopSupported,
    SecureDesktopUnavailable,
    UserAuthorizationRequired
}

public sealed record WindowsPrivilegeCapabilitySnapshot(
    bool IsElevatedAdmin,
    bool IsLocalSystem,
    bool HasUiAccess,
    WindowsDesktopKind ActiveInputDesktop,
    string RawDesktopName,
    AdvancedControlCapabilityState CapabilityState,
    bool CanControlElevatedApps,
    bool CanControlSecureDesktop);

/// <summary>
/// Clean-room Win32 helper for Windows desktop classification, privilege capability detection,
/// and windowless-thread input desktop switching (Phase D.5.1.2.2).
/// - Never disables UAC, never bypasses consent, never modifies system policies.
/// - Accurately distinguishes Standard User, High-Integrity Administrator (Default desktop only),
///   and NT AUTHORITY\SYSTEM service context (capable of WinSta0\Winlogon secure desktop access).
/// </summary>
public static class WindowsDesktopContextHelper
{
    private const uint DESKTOP_READOBJECTS = 0x0001;
    private const uint DESKTOP_WRITEOBJECTS = 0x0080;
    private const uint DESKTOP_SWITCHDESKTOP = 0x0100;
    private const int UOI_NAME = 2;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr OpenInputDesktop(uint dwFlags, [MarshalAs(UnmanagedType.Bool)] bool fInherit, uint dwDesiredAccess);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetThreadDesktop(uint dwThreadId);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetThreadDesktop(IntPtr hDesktop);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseDesktop(IntPtr hDesktop);

    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetUserObjectInformationW(
        IntPtr hObj,
        int nIndex,
        [Out] byte[]? pvInfo,
        uint nLength,
        out uint lpnLengthNeeded);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();

    public static WindowsDesktopKind ClassifyDesktopName(string? desktopName)
    {
        if (string.IsNullOrWhiteSpace(desktopName)) return WindowsDesktopKind.Unknown;
        string clean = desktopName.Trim();
        if (clean.Equals("Default", StringComparison.OrdinalIgnoreCase))
            return WindowsDesktopKind.Default;
        if (clean.Equals("Winlogon", StringComparison.OrdinalIgnoreCase) ||
            clean.Equals("SecureDesktop", StringComparison.OrdinalIgnoreCase))
            return WindowsDesktopKind.WinlogonSecureDesktop;
        if (clean.Equals("Screen-saver", StringComparison.OrdinalIgnoreCase))
            return WindowsDesktopKind.ScreenSaver;
        return WindowsDesktopKind.Unknown;
    }

    /// <summary>
    /// Deterministically resolves the honest Windows control capability state from verified
    /// token privileges and desktop access. Never claims Secure Desktop support for ordinary
    /// Administrator or portable standard-user processes.
    /// </summary>
    public static WindowsPrivilegeCapabilitySnapshot EvaluateCapability(
        bool isElevatedAdmin,
        bool isLocalSystem,
        bool hasUiAccess,
        bool isServiceInstalledAndAuthorized,
        string? rawDesktopName)
    {
        WindowsDesktopKind desktopKind = ClassifyDesktopName(rawDesktopName);
        bool canControlElevated = isLocalSystem || isElevatedAdmin || hasUiAccess || isServiceInstalledAndAuthorized;
        bool canControlSecureDesktop = isLocalSystem || isServiceInstalledAndAuthorized;

        AdvancedControlCapabilityState state = (canControlSecureDesktop, canControlElevated, desktopKind) switch
        {
            (true, _, _) => AdvancedControlCapabilityState.SecureDesktopSupported,
            (false, true, WindowsDesktopKind.WinlogonSecureDesktop) => AdvancedControlCapabilityState.SecureDesktopUnavailable,
            (false, true, _) => AdvancedControlCapabilityState.ElevatedAppsAvailable,
            (false, false, WindowsDesktopKind.WinlogonSecureDesktop) => AdvancedControlCapabilityState.UserAuthorizationRequired,
            _ => AdvancedControlCapabilityState.StandardControl
        };

        return new WindowsPrivilegeCapabilitySnapshot(
            IsElevatedAdmin: isElevatedAdmin,
            IsLocalSystem: isLocalSystem,
            HasUiAccess: hasUiAccess,
            ActiveInputDesktop: desktopKind,
            RawDesktopName: rawDesktopName ?? string.Empty,
            CapabilityState: state,
            CanControlElevatedApps: canControlElevated,
            CanControlSecureDesktop: canControlSecureDesktop);
    }

    public static WindowsPrivilegeCapabilitySnapshot QueryCurrentProcessCapability(bool isServiceInstalledAndAuthorized = false)
    {
        bool isAdmin = false;
        bool isSystem = false;
        try
        {
            using WindowsIdentity identity = WindowsIdentity.GetCurrent();
            isSystem = identity.IsSystem;
            var principal = new WindowsPrincipal(identity);
            isAdmin = principal.IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch
        {
        }

        string desktopName = TryReadInputDesktopName(out bool openedInput)
            ? TryGetCurrentOrInputDesktopName(openedInput)
            : TryGetThreadDesktopName();

        return EvaluateCapability(
            isElevatedAdmin: isAdmin,
            isLocalSystem: isSystem,
            hasUiAccess: false,
            isServiceInstalledAndAuthorized: isServiceInstalledAndAuthorized,
            rawDesktopName: desktopName);
    }

    /// <summary>
    /// Executes a narrowly scoped input action on the currently active Windows input desktop
    /// (Default or Winlogon) from a windowless worker thread. Intended solely for an installed
    /// NT AUTHORITY\SYSTEM input service; standard/admin processes cleanly return false when
    /// Winlogon denies OpenInputDesktop.
    /// </summary>
    public static bool TryExecuteOnActiveInputDesktop(Action action, out int win32Error)
    {
        win32Error = 0;
        IntPtr originalDesktop = GetThreadDesktop(GetCurrentThreadId());
        IntPtr inputDesktop = OpenInputDesktop(0, false, DESKTOP_READOBJECTS | DESKTOP_WRITEOBJECTS | DESKTOP_SWITCHDESKTOP);
        if (inputDesktop == IntPtr.Zero)
        {
            win32Error = Marshal.GetLastWin32Error();
            return false;
        }

        try
        {
            if (!SetThreadDesktop(inputDesktop))
            {
                win32Error = Marshal.GetLastWin32Error();
                return false;
            }

            try
            {
                action();
                return true;
            }
            finally
            {
                if (originalDesktop != IntPtr.Zero)
                {
                    SetThreadDesktop(originalDesktop);
                }
            }
        }
        finally
        {
            CloseDesktop(inputDesktop);
        }
    }

    private static bool TryReadInputDesktopName(out bool succeeded)
    {
        IntPtr hDesk = OpenInputDesktop(0, false, DESKTOP_READOBJECTS);
        if (hDesk == IntPtr.Zero)
        {
            succeeded = false;
            return false;
        }
        try
        {
            succeeded = !string.IsNullOrEmpty(ReadDesktopObjectName(hDesk));
            return succeeded;
        }
        finally
        {
            CloseDesktop(hDesk);
        }
    }

    private static string TryGetCurrentOrInputDesktopName(bool _)
    {
        IntPtr hDesk = OpenInputDesktop(0, false, DESKTOP_READOBJECTS);
        if (hDesk == IntPtr.Zero) return TryGetThreadDesktopName();
        try
        {
            return ReadDesktopObjectName(hDesk);
        }
        finally
        {
            CloseDesktop(hDesk);
        }
    }

    private static string TryGetThreadDesktopName()
    {
        IntPtr hDesk = GetThreadDesktop(GetCurrentThreadId());
        return hDesk == IntPtr.Zero ? string.Empty : ReadDesktopObjectName(hDesk);
    }

    private static string ReadDesktopObjectName(IntPtr hDesktop)
    {
        GetUserObjectInformationW(hDesktop, UOI_NAME, null, 0, out uint needed);
        if (needed == 0 || needed > 512) return string.Empty;
        byte[] buffer = new byte[needed];
        if (!GetUserObjectInformationW(hDesktop, UOI_NAME, buffer, needed, out _))
        {
            return string.Empty;
        }
        return Encoding.Unicode.GetString(buffer).TrimEnd('\0');
    }
}
