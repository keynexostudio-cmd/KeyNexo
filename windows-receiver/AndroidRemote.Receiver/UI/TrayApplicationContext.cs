using System.Drawing;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using AndroidRemote.Receiver.Services;
using Microsoft.Win32;

namespace AndroidRemote.Receiver.UI;

/// <summary>
/// Application context that manages the system tray icon, single-left-click context menu,
/// main configuration window, single-instance activation listener, and clean shutdown.
/// </summary>
public sealed class TrayApplicationContext : ApplicationContext
{
    private const uint WmNull = 0x0000;

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    private readonly ReceiverHostService _hostService;
    private readonly Icon _appIcon;
    private readonly MainConfigForm _mainForm;
    private readonly NotifyIcon _notifyIcon;
    private readonly ContextMenuStrip _trayMenu;
    private readonly ToolStripMenuItem _menuSettings;
    private readonly ToolStripMenuItem _menuExit;
    private readonly System.Windows.Forms.Timer _trayTooltipTimer;
    private readonly EventWaitHandle _showWindowEvent;
    private readonly ManualResetEventSlim _shutdownSignal = new(false);
    private readonly Thread _activationListenerThread;

    private UiLanguage _language;
    private int _isExiting;

    public TrayApplicationContext(int tcpPort, EventWaitHandle showWindowEvent, bool startMinimized = false)
    {
        _showWindowEvent = showWindowEvent;
        _language = UiStrings.GetDefaultLanguage();
        _hostService = new ReceiverHostService(tcpPort);
        _appIcon = TrayIconFactory.CreateAppIcon();

        _mainForm = new MainConfigForm(_hostService, _appIcon, _language);
        _mainForm.LanguageChanged += (_, newLang) =>
        {
            _language = newLang;
            UpdateMenuLabels();
            UpdateTrayTooltip();
        };

        // Ensure the form's Win32 handle exists so SetForegroundWindow and BeginInvoke always work cleanly.
        _ = _mainForm.Handle;

        _trayMenu = new ContextMenuStrip
        {
            ShowImageMargin = false,
            Font = new Font("Segoe UI", 10.5f, FontStyle.Regular),
            BackColor = Color.FromArgb(28, 34, 45),
            ForeColor = Color.FromArgb(241, 245, 249),
            Renderer = new DarkMenuRenderer()
        };

        _menuSettings = new ToolStripMenuItem
        {
            Padding = new Padding(8, 6, 12, 6)
        };
        _menuSettings.Click += (_, _) => ShowMainWindow();

        _menuExit = new ToolStripMenuItem
        {
            Padding = new Padding(8, 6, 12, 6)
        };
        _menuExit.Click += async (_, _) => await ExitApplicationAsync();

        _trayMenu.Items.Add(_menuSettings);
        _trayMenu.Items.Add(new ToolStripSeparator());
        _trayMenu.Items.Add(_menuExit);

        _notifyIcon = new NotifyIcon
        {
            Icon = _appIcon,
            ContextMenuStrip = _trayMenu,
            Visible = true
        };

        // MANDATORY ACCESSIBILITY BEHAVIOR:
        // Single LEFT click on the tray icon opens the context menu immediately (never requires double-click,
        // never opens the window directly). Right click also opens the same ContextMenuStrip automatically.
        _notifyIcon.MouseUp += OnNotifyIconMouseUp;

        UpdateMenuLabels();
        UpdateTrayTooltip();

        _trayTooltipTimer = new System.Windows.Forms.Timer { Interval = 1500 };
        _trayTooltipTimer.Tick += (_, _) => UpdateTrayTooltip();
        _trayTooltipTimer.Start();

        SystemEvents.SessionEnding += OnSystemSessionEnding;

        _activationListenerThread = new Thread(ListenForShowWindowSignal)
        {
            IsBackground = true,
            Name = "AndroidRemote.SingleInstanceListener"
        };
        _activationListenerThread.Start();

        // Show the configuration window on initial launch (unless started minimized to tray at Windows sign-in)
        // and start TCP/UDP automatically.
        if (!startMinimized)
        {
            _mainForm.ShowAndFocus();
        }
        _ = StartReceiverOnStartupAsync();
    }

    private async Task StartReceiverOnStartupAsync()
    {
        await _hostService.StartAsync();
        if (!_mainForm.IsDisposed)
        {
            _mainForm.BeginInvoke(() =>
            {
                _mainForm.RefreshSnapshotNow();
                UpdateTrayTooltip();
            });
        }
    }

    private void OnNotifyIconMouseUp(object? sender, MouseEventArgs e)
    {
        if (e.Button == MouseButtons.Left)
        {
            ShowTrayMenuAtCursor();
        }
    }

    private void ShowTrayMenuAtCursor()
    {
        if (Volatile.Read(ref _isExiting) != 0)
        {
            return;
        }

        // Standard Win32 pattern (KB135788) so clicking anywhere outside immediately dismisses the popup menu.
        if (!_mainForm.IsDisposed && _mainForm.IsHandleCreated)
        {
            SetForegroundWindow(_mainForm.Handle);
        }

        _trayMenu.Show(Cursor.Position);

        if (!_mainForm.IsDisposed && _mainForm.IsHandleCreated)
        {
            PostMessage(_mainForm.Handle, WmNull, IntPtr.Zero, IntPtr.Zero);
        }
    }

    private void ShowMainWindow()
    {
        if (Volatile.Read(ref _isExiting) != 0 || _mainForm.IsDisposed)
        {
            return;
        }

        _mainForm.ShowAndFocus();
    }

    private void UpdateMenuLabels()
    {
        _menuSettings.Text = UiStrings.TrayMenuSettings(_language);
        _menuExit.Text = UiStrings.TrayMenuExit(_language);
    }

    private void UpdateTrayTooltip()
    {
        if (Volatile.Read(ref _isExiting) != 0)
        {
            return;
        }

        ReceiverStatusSnapshot snap = _hostService.GetStatusSnapshot();
        string tooltip = UiStrings.TrayTooltip(_language, snap.IsRunning, snap.IsClientConnected, snap.ConnectedIp);
        if (_notifyIcon.Text != tooltip)
        {
            _notifyIcon.Text = tooltip;
        }
    }

    private void ListenForShowWindowSignal()
    {
        WaitHandle[] handles = { _showWindowEvent, _shutdownSignal.WaitHandle };
        while (true)
        {
            int signaled = WaitHandle.WaitAny(handles);
            if (signaled != 0)
            {
                return;
            }

            if (Volatile.Read(ref _isExiting) != 0 || _mainForm.IsDisposed)
            {
                return;
            }

            try
            {
                _mainForm.BeginInvoke(ShowMainWindow);
            }
            catch
            {
                return;
            }
        }
    }

    private void OnSystemSessionEnding(object? sender, SessionEndingEventArgs e)
    {
        if (Interlocked.Exchange(ref _isExiting, 1) != 0)
        {
            return;
        }

        _shutdownSignal.Set();
        _trayTooltipTimer.Stop();
        _notifyIcon.Visible = false;
        _hostService.Dispose();
        _mainForm.AllowRealClose();
        if (!_mainForm.IsDisposed)
        {
            _mainForm.Close();
        }
        ExitThread();
    }

    private async Task ExitApplicationAsync()
    {
        if (Interlocked.Exchange(ref _isExiting, 1) != 0)
        {
            return;
        }

        _shutdownSignal.Set();
        _trayTooltipTimer.Stop();
        _notifyIcon.Visible = false;

        try
        {
            await _hostService.StopAsync();
        }
        catch
        {
        }

        _mainForm.AllowRealClose();
        if (!_mainForm.IsDisposed)
        {
            _mainForm.Close();
        }

        ExitThread();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            SystemEvents.SessionEnding -= OnSystemSessionEnding;
            _shutdownSignal.Set();
            _trayTooltipTimer.Dispose();
            _notifyIcon.Visible = false;
            _notifyIcon.Dispose();
            _trayMenu.Dispose();
            if (!_mainForm.IsDisposed)
            {
                _mainForm.AllowRealClose();
                _mainForm.Dispose();
            }
            _hostService.Dispose();
            _appIcon.Dispose();
            _shutdownSignal.Dispose();
        }

        base.Dispose(disposing);
    }

    private sealed class DarkMenuRenderer : ToolStripProfessionalRenderer
    {
        public DarkMenuRenderer() : base(new DarkMenuColorTable()) { }

        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
        {
            e.TextColor = Color.FromArgb(241, 245, 249);
            base.OnRenderItemText(e);
        }
    }

    private sealed class DarkMenuColorTable : ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground => Color.FromArgb(28, 34, 45);
        public override Color MenuBorder => Color.FromArgb(56, 68, 88);
        public override Color MenuItemBorder => Color.FromArgb(59, 130, 246);
        public override Color MenuItemSelected => Color.FromArgb(46, 58, 78);
        public override Color SeparatorDark => Color.FromArgb(56, 68, 88);
        public override Color SeparatorLight => Color.FromArgb(56, 68, 88);
    }
}
