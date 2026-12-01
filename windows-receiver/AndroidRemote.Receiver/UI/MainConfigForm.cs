using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;
using AndroidRemote.InputCore.Input;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Services;
using Microsoft.Win32;

namespace AndroidRemote.Receiver.UI;

public enum ConfigPage
{
    General,
    Security,
    Permissions,
    Settings,
    Diagnostics
}

/// <summary>
/// Modernized Windows 11 Fluent-inspired configuration window for AndroidRemote Receiver (Phase D.2.6).
/// Features a permanent left navigation sidebar, 5 independent scrollable pages, Dark/Light/System themes,
/// locally rendered vector icons, rounded accessible controls, and DPI-safe adaptive geometry.
/// </summary>
public sealed class MainConfigForm : Form, IMessageFilter
{
    private const int WmMouseWheel = 0x020A;
    private const int SidebarWidthPx = 220;

    private readonly ReceiverHostService _hostService;
    private readonly System.Windows.Forms.Timer _refreshTimer;

    private UiLanguage _language;
    private UiThemeMode _themeMode;
    private ThemePalette _palette;
    private ConfigPage _currentPage = ConfigPage.General;
    private bool _allowRealClose;
    private bool _busy;
    private bool _isInitializing = true;
    private long _lastRenderedLogVersion = -1;
    private string _lastDeviceListSignature = string.Empty;
    private List<AuthorizedDeviceRecord> _renderedDevices = new();
    private string _selectedElevatedMode = "60m";

    // Top-level chrome
    private readonly Panel _headerPanel;
    private readonly Panel _headerDivider;
    private readonly Panel _footerPanel;
    private readonly Panel _footerDivider;
    private readonly Panel _sidebarPanel;
    private readonly Panel _sidebarDivider;
    private readonly Panel _contentHost;

    // Header widgets
    private readonly FlowLayoutPanel _headerLeftFlow;
    private readonly FlowLayoutPanel _headerRightFlow;
    private readonly PictureBox _appIconBox;
    private readonly Label _titleLabel;
    private readonly Label _versionBadge;
    private readonly FluentButton _pendingPairingAlertBtn;
    private readonly FluentStatusPill _headerStatusPill;

    // Footer widget
    private readonly Label _footerStatusLabel;

    // Sidebar navigation
    private readonly FlowLayoutPanel _navStack;
    private readonly Dictionary<ConfigPage, FluentNavButton> _navButtons = new();
    private readonly Dictionary<ConfigPage, ScrollablePagePanel> _pages = new();

    // Themeable collections
    private readonly List<FluentCard> _cards = new();
    private readonly List<FluentSectionHeading> _headings = new();
    private readonly List<FluentButton> _buttons = new();
    private readonly List<FluentInfoPanel> _infoPanels = new();
    private readonly List<FluentSegmentedSelector> _selectors = new();
    private readonly List<FluentToggleSwitch> _toggles = new();
    private readonly List<Label> _primaryLabels = new();
    private readonly List<Label> _secondaryLabels = new();
    private readonly List<Label> _monoLabels = new();

    // Page 1: General
    private FluentSectionHeading _statusHeading = null!;
    private FluentSectionHeading _actionsHeading = null!;
    private Label _lblReceiverKey = null!, _lblReceiverVal = null!;
    private Label _lblConnectionKey = null!, _lblConnectionVal = null!;
    private Label _lblDeviceNameKey = null!, _lblDeviceNameVal = null!;
    private Label _lblLocalIpKey = null!, _lblLocalIpVal = null!;
    private Label _lblDeviceIpKey = null!, _lblDeviceIpVal = null!;
    private Label _lblPortsKey = null!, _lblPortsVal = null!;
    private Label _lblDurationKey = null!, _lblDurationVal = null!;
    private FluentButton _btnStart = null!, _btnStop = null!, _btnDisconnect = null!, _btnMinimizeTray = null!;

    // Page 2: Security
    private FluentSectionHeading _securityHeading = null!;
    private FluentSectionHeading _devicesHeading = null!;
    private Label _lblTlsKey = null!, _lblTlsVal = null!;
    private FluentButton _btnPairNew = null!, _btnCancelPair = null!;
    private FluentComboBox _cboPairingDuration = null!;
    private Label _lblPairCode = null!, _lblPairCountdown = null!;
    private FluentInfoPanel _pairHintPanel = null!;
    private Panel _approvalBox = null!;
    private Label _lblApprovalPrompt = null!;
    private FluentButton _btnApprovePair = null!, _btnRejectPair = null!;
    private Panel _devicesListBorder = null!;
    private ListBox _lstAuthorizedDevices = null!;
    private FluentButton _btnRevokeDevice = null!;

    // Page 3: Permissions
    private FluentSectionHeading _elevatedHeading = null!;
    private FluentStatusPill _elevatedStatePill = null!;
    private Label _lblElevatedStatusKey = null!, _lblElevatedStatusVal = null!;
    private Label _lblElevatedBackendKey = null!, _lblElevatedBackendVal = null!;
    private Label _lblElevatedRemainingKey = null!, _lblElevatedRemainingVal = null!;
    private Label _lblElevatedModeKey = null!;
    private FluentSegmentedSelector _elevatedModeSelector = null!;
    private FluentToggleSwitch _tglElevatedOnStart = null!;
    private FluentButton _btnActivateElevated = null!, _btnDeactivateElevated = null!;
    private FluentInfoPanel _elevatedModeNoticePanel = null!;
    private FluentInfoPanel _elevatedLimitsPanel = null!;

    // Page 4: Settings
    private FluentSectionHeading _appearanceHeading = null!;
    private Label _lblAppearanceDesc = null!;
    private FluentSegmentedSelector _themeSelector = null!;
    private FluentSectionHeading _languageHeading = null!;
    private Label _lblLanguageDesc = null!;
    private FluentSegmentedSelector _languageSelector = null!;
    private FluentSectionHeading _startupHeading = null!;
    private FluentToggleSwitch _tglStartWithWindows = null!;
    private FluentToggleSwitch _tglStartMinimized = null!;
    private Label _lblStartupHint = null!;
    private FluentSectionHeading _usbRouteHeading = null!;
    private Label _lblUsbRouteDesc = null!;
    private Label _lblUsbRouteStatus = null!;
    private FluentButton _btnApplyUsbRoute = null!;
    private FluentButton _btnRestoreUsbRoute = null!;
    private FluentSectionHeading _advControlHeading = null!;
    private Label _lblAdvControlDesc = null!;
    private Label _lblAdvControlStatus = null!;
    private FluentButton _btnRefreshAdvControl = null!;

    // Page 5: Diagnostics
    private FluentSectionHeading _diagSummaryHeading = null!;
    private FluentSectionHeading _diagEsp32Heading = null!;
    private FluentSectionHeading _diagBuildHeading = null!;
    private FluentSectionHeading _diagLogHeading = null!;
    private Label _lblDiagEsp32Desc = null!;
    private Label _lblDiagEsp32MoveStatus = null!;
    private Label _lblDiagEsp32Result = null!;
    private FluentButton _btnDiagEsp32Probe = null!;
    private FluentButton _btnDiagEsp32EnableMove = null!;
    private FluentButton _btnDiagEsp32ReturnStandard = null!;
    private CancellationTokenSource? _esp32ProbeCts;
    private bool _esp32ProbeHasRun;
    private Label _lblDiagTcpKey = null!, _lblDiagTcpVal = null!;
    private Label _lblDiagUdpKey = null!, _lblDiagUdpVal = null!;
    private Label _lblDiagTlsKey = null!, _lblDiagTlsVal = null!;
    private Label _lblDiagBackendKey = null!, _lblDiagBackendVal = null!;
    private Label _lblDiagRecoveryKey = null!, _lblDiagRecoveryVal = null!;
    private Label _lblDiagVersionKey = null!, _lblDiagVersionVal = null!;
    private Label _lblDiagPhaseKey = null!, _lblDiagPhaseVal = null!;
    private Label _lblDiagBuildIdKey = null!, _lblDiagBuildIdVal = null!;
    private Label _lblDiagBuildDateKey = null!, _lblDiagBuildDateVal = null!;
    private Label _lblDiagExePathKey = null!, _lblDiagExePathVal = null!;
    private Panel _logBoxBorder = null!;
    private TextBox _logBox = null!;

    public event EventHandler<UiLanguage>? LanguageChanged;
    public event EventHandler<UiThemeMode>? ThemeChanged;

    public MainConfigForm(ReceiverHostService hostService, Icon appIcon, UiLanguage initialLanguage)
    {
        _hostService = hostService;

        ReceiverUiPreferences prefs = _hostService.GetUiPreferences();
        _language = prefs.LanguageCode switch
        {
            "en" => UiLanguage.English,
            "es" => UiLanguage.Spanish,
            _ => initialLanguage
        };
        _themeMode = ThemePalette.ParseMode(prefs.ThemeMode);
        _palette = ThemePalette.Resolve(_themeMode);
        _selectedElevatedMode = prefs.PreferredElevatedMode;
        if (Enum.TryParse<ConfigPage>(prefs.LastSelectedPage, ignoreCase: true, out ConfigPage savedPage))
        {
            _currentPage = savedPage;
        }

        Icon = appIcon;
        AutoScaleMode = AutoScaleMode.Dpi;
        DoubleBuffered = true;
        KeyPreview = true;
        Font = UiTypography.Create(9.5f, FontStyle.Regular);
        MinimumSize = new Size(640, 460);

        // 1) Compact Fluent Header
        _headerPanel = new Panel
        {
            Dock = DockStyle.Top,
            Height = 58,
            Padding = new Padding(16, 10, 16, 10)
        };
        _headerDivider = new Panel { Dock = DockStyle.Top, Height = 1 };

        _headerLeftFlow = new FlowLayoutPanel
        {
            Dock = DockStyle.Left,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            FlowDirection = FlowDirection.LeftToRight,
            WrapContents = false,
            Padding = new Padding(0, 4, 0, 0)
        };

        _appIconBox = new PictureBox
        {
            Image = appIcon.ToBitmap(),
            Size = new Size(26, 26),
            SizeMode = PictureBoxSizeMode.Zoom,
            Margin = new Padding(0, 3, 10, 0),
            BackColor = Color.Transparent
        };
        _titleLabel = new Label
        {
            Text = "AndroidRemote",
            AutoSize = true,
            Font = UiTypography.Create(13f, FontStyle.Bold),
            Margin = new Padding(0, 2, 10, 0),
            BackColor = Color.Transparent
        };
        _primaryLabels.Add(_titleLabel);

        _versionBadge = new Label
        {
            Text = $"v{BuildIdentity.Current.AppVersion}",
            AutoSize = true,
            Font = UiTypography.Create(8.5f, FontStyle.Regular),
            Padding = new Padding(7, 2, 7, 2),
            Margin = new Padding(0, 5, 0, 0)
        };
        _headerLeftFlow.Controls.Add(_appIconBox);
        _headerLeftFlow.Controls.Add(_titleLabel);
        _headerLeftFlow.Controls.Add(_versionBadge);

        _headerRightFlow = new FlowLayoutPanel
        {
            Dock = DockStyle.Right,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            FlowDirection = FlowDirection.LeftToRight,
            WrapContents = false,
            Padding = new Padding(0, 4, 0, 0)
        };

        _pendingPairingAlertBtn = new FluentButton
        {
            Kind = FluentButtonKind.Warning,
            IconKind = VectorIconKind.Warning,
            CornerRadius = 14f,
            Font = UiTypography.Create(8.75f, FontStyle.Bold),
            AutoSize = true,
            MinimumSize = new Size(0, 30),
            Padding = new Padding(8, 0, 8, 0),
            Margin = new Padding(0, 0, 10, 0),
            Visible = false
        };
        _pendingPairingAlertBtn.Click += (_, _) => NavigateToPage(ConfigPage.Security);
        _buttons.Add(_pendingPairingAlertBtn);

        _headerStatusPill = new FluentStatusPill
        {
            Font = UiTypography.Create(9f, FontStyle.Regular),
            Margin = new Padding(0, 1, 0, 0)
        };

        _headerRightFlow.Controls.Add(_pendingPairingAlertBtn);
        _headerRightFlow.Controls.Add(_headerStatusPill);
        _headerPanel.Controls.Add(_headerRightFlow);
        _headerPanel.Controls.Add(_headerLeftFlow);

        // 2) Compact Footer
        _footerDivider = new Panel { Dock = DockStyle.Bottom, Height = 1 };
        _footerPanel = new Panel
        {
            Dock = DockStyle.Bottom,
            Height = 34,
            Padding = new Padding(16, 0, 16, 0)
        };
        _footerStatusLabel = new Label
        {
            Dock = DockStyle.Fill,
            TextAlign = ContentAlignment.MiddleLeft,
            Font = UiTypography.Create(8.5f, FontStyle.Regular),
            AutoEllipsis = true,
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_footerStatusLabel);
        _footerPanel.Controls.Add(_footerStatusLabel);

        // 3) Permanent Left Sidebar
        _sidebarPanel = new Panel
        {
            Dock = DockStyle.Left,
            Width = SidebarWidthPx,
            Padding = new Padding(10, 14, 10, 14)
        };
        _sidebarDivider = new Panel { Dock = DockStyle.Left, Width = 1 };

        _navStack = new FlowLayoutPanel
        {
            Dock = DockStyle.Fill,
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false
        };

        AddNavButton(_navStack, ConfigPage.General, VectorIconKind.General);
        AddNavButton(_navStack, ConfigPage.Security, VectorIconKind.Security);
        AddNavButton(_navStack, ConfigPage.Permissions, VectorIconKind.Permissions);
        AddNavButton(_navStack, ConfigPage.Settings, VectorIconKind.Settings);
        AddNavButton(_navStack, ConfigPage.Diagnostics, VectorIconKind.Diagnostics);
        _sidebarPanel.Controls.Add(_navStack);

        // 4) Independent Scrollable Content Host
        _contentHost = new Panel
        {
            Dock = DockStyle.Fill,
            Padding = new Padding(0)
        };

        BuildGeneralPage();
        BuildSecurityPage();
        BuildPermissionsPage();
        BuildSettingsPage();
        BuildDiagnosticsPage();

        // Dock order: Fill first, then Left, then Bottom, then Top
        Controls.Add(_contentHost);
        Controls.Add(_sidebarDivider);
        Controls.Add(_sidebarPanel);
        Controls.Add(_footerDivider);
        Controls.Add(_footerPanel);
        Controls.Add(_headerDivider);
        Controls.Add(_headerPanel);

        ApplySavedOrAdaptiveWindowBounds(prefs);
        ApplyLocalization();
        ApplyThemePalette(_palette);
        NavigateToPage(_currentPage, persistPreference: false);
        _isInitializing = false;

        Application.AddMessageFilter(this);
        SystemEvents.UserPreferenceChanged += OnSystemUserPreferenceChanged;

        _refreshTimer = new System.Windows.Forms.Timer { Interval = 650 };
        _refreshTimer.Tick += (_, _) => RefreshSnapshotNow();
        _refreshTimer.Start();

        RefreshSnapshotNow();
    }

    public ConfigPage CurrentPage => _currentPage;
    public UiThemeMode CurrentThemeMode => _themeMode;
    public ThemePalette CurrentPalette => _palette;
    public ScrollablePagePanel GetActivePageScrollContainer() => _pages[_currentPage];
    public FluentNavButton GetNavButton(ConfigPage page) => _navButtons[page];
    public FluentStatusPill HeaderStatusPill => _headerStatusPill;
    public Panel SidebarPanel => _sidebarPanel;

    public void AllowRealClose() => _allowRealClose = true;

    public void ShowAndFocus()
    {
        if (!Visible) Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        BringToFront();
        Activate();
        RefreshSnapshotNow();
    }

    public void SetLanguage(UiLanguage language)
    {
        if (_language == language) return;
        _language = language;
        _hostService.UpdateUiPreferences(p => p with { LanguageCode = language == UiLanguage.English ? "en" : "es" });
        ApplyLocalization();
        RefreshSnapshotNow();
        LanguageChanged?.Invoke(this, _language);
    }

    public void SetThemeMode(UiThemeMode mode, bool persist = true)
    {
        _themeMode = mode;
        if (persist)
        {
            _hostService.SetThemeMode(ThemePalette.ToCode(mode));
        }
        _themeSelector?.SelectKey(ThemePalette.ToCode(mode), raiseEvent: false);
        _palette = ThemePalette.Resolve(mode);
        ApplyThemePalette(_palette);
        RefreshSnapshotNow();
        ThemeChanged?.Invoke(this, mode);
    }

    public void NavigateToPage(ConfigPage page, bool persistPreference = true)
    {
        _currentPage = page;
        foreach (var kv in _pages)
        {
            bool active = kv.Key == page;
            kv.Value.Visible = active;
            if (active)
            {
                kv.Value.BringToFront();
                kv.Value.SyncCardWidths();
            }
        }
        UpdateNavButtonStyles();

        if (persistPreference && !_isInitializing)
        {
            _hostService.UpdateUiPreferences(p => p with { LastSelectedPage = page.ToString() });
        }
    }

    private void OnSystemUserPreferenceChanged(object? sender, UserPreferenceChangedEventArgs e)
    {
        if (_themeMode != UiThemeMode.System || IsDisposed || !IsHandleCreated) return;
        try
        {
            BeginInvoke(() =>
            {
                _palette = ThemePalette.Resolve(UiThemeMode.System);
                ApplyThemePalette(_palette);
                RefreshSnapshotNow();
            });
        }
        catch
        {
        }
    }

    private void AddNavButton(FlowLayoutPanel host, ConfigPage page, VectorIconKind icon)
    {
        var btn = new FluentNavButton
        {
            Width = SidebarWidthPx - 22,
            Height = 42,
            IconKind = icon,
            Font = UiTypography.Create(9.5f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 5)
        };
        btn.Click += (_, _) => NavigateToPage(page);
        _navButtons[page] = btn;
        host.Controls.Add(btn);
    }

    private void UpdateNavButtonStyles()
    {
        foreach (var kv in _navButtons)
        {
            kv.Value.IsSelected = kv.Key == _currentPage;
        }
    }

    // ==================== PAGE 1: GENERAL ====================
    private void BuildGeneralPage()
    {
        var page = CreatePage(ConfigPage.General);

        var statusCard = CreateCard();
        var statusLayout = CreateCardStack();
        _statusHeading = CreateSectionHeading(VectorIconKind.Connection);
        statusLayout.Controls.Add(_statusHeading);

        var grid = CreateKeyValueTable(7);
        (_lblReceiverKey, _lblReceiverVal) = AddKeyValueRow(grid, 0, monoValue: false);
        (_lblConnectionKey, _lblConnectionVal) = AddKeyValueRow(grid, 1, monoValue: false);
        (_lblDeviceNameKey, _lblDeviceNameVal) = AddKeyValueRow(grid, 2, monoValue: false);
        (_lblLocalIpKey, _lblLocalIpVal) = AddKeyValueRow(grid, 3, monoValue: true);
        (_lblDeviceIpKey, _lblDeviceIpVal) = AddKeyValueRow(grid, 4, monoValue: true);
        (_lblPortsKey, _lblPortsVal) = AddKeyValueRow(grid, 5, monoValue: true);
        (_lblDurationKey, _lblDurationVal) = AddKeyValueRow(grid, 6, monoValue: false);
        statusLayout.Controls.Add(grid);
        statusCard.Controls.Add(statusLayout);

        var actionsCard = CreateCard();
        var actionsLayout = CreateCardStack();
        _actionsHeading = CreateSectionHeading(VectorIconKind.Wifi);
        actionsLayout.Controls.Add(_actionsHeading);

        var btnGrid = new TableLayoutPanel
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            ColumnCount = 2,
            RowCount = 2,
            BackColor = Color.Transparent
        };
        btnGrid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));
        btnGrid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));

        _btnStart = CreateActionButton(FluentButtonKind.Primary);
        _btnStop = CreateActionButton(FluentButtonKind.Secondary);
        _btnMinimizeTray = CreateActionButton(FluentButtonKind.Secondary);
        _btnDisconnect = CreateActionButton(FluentButtonKind.Danger);

        _btnStart.Click += async (_, _) => await RunActionAsync(async () => await _hostService.StartAsync());
        _btnStop.Click += async (_, _) => await RunActionAsync(async () => await _hostService.StopAsync());
        _btnDisconnect.Click += (_, _) => { _hostService.DisconnectCurrentClient(); RefreshSnapshotNow(); };
        _btnMinimizeTray.Click += (_, _) => Hide();

        btnGrid.Controls.Add(_btnStart, 0, 0);
        btnGrid.Controls.Add(_btnStop, 1, 0);
        btnGrid.Controls.Add(_btnMinimizeTray, 0, 1);
        btnGrid.Controls.Add(_btnDisconnect, 1, 1);
        actionsLayout.Controls.Add(btnGrid);
        actionsCard.Controls.Add(actionsLayout);

        page.AddCard(statusCard);
        page.AddCard(actionsCard);
    }

    // ==================== PAGE 2: SECURITY ====================
    private void BuildSecurityPage()
    {
        var page = CreatePage(ConfigPage.Security);

        var pairCard = CreateCard();
        var pairLayout = CreateCardStack();
        _securityHeading = CreateSectionHeading(VectorIconKind.Security);
        pairLayout.Controls.Add(_securityHeading);

        var tlsGrid = CreateKeyValueTable(1);
        (_lblTlsKey, _lblTlsVal) = AddKeyValueRow(tlsGrid, 0, monoValue: true);
        pairLayout.Controls.Add(tlsGrid);

        var pairControls = new FlowLayoutPanel
        {
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            WrapContents = true,
            BackColor = Color.Transparent,
            Margin = new Padding(0, 8, 0, 6)
        };

        _btnPairNew = CreateCompactButton(FluentButtonKind.Primary, VectorIconKind.Pairing);
        _btnPairNew.Click += (_, _) => { _hostService.StartPairing(); RefreshSnapshotNow(); };

        _cboPairingDuration = new FluentComboBox
        {
            Width = 104,
            Font = UiTypography.Create(9.5f, FontStyle.Regular),
            Margin = new Padding(0, 2, 8, 6),
            AccessibleName = "Duración del código de vinculación"
        };
        _cboPairingDuration.Items.AddRange(new object[] { "60 s", "120 s", "180 s" });
        _cboPairingDuration.SelectedIndex = 1;
        _cboPairingDuration.SelectedIndexChanged += (_, _) =>
        {
            int secs = _cboPairingDuration.SelectedIndex switch { 0 => 60, 2 => 180, _ => 120 };
            _hostService.SetPairingDurationSeconds(secs);
        };

        _btnCancelPair = CreateCompactButton(FluentButtonKind.OutlineNeutral);
        _btnCancelPair.Visible = false;
        _btnCancelPair.Click += (_, _) => { _hostService.CancelPairing(); RefreshSnapshotNow(); };

        pairControls.Controls.Add(_btnPairNew);
        pairControls.Controls.Add(_cboPairingDuration);
        pairControls.Controls.Add(_btnCancelPair);
        pairLayout.Controls.Add(pairControls);

        _lblPairCode = new Label
        {
            AutoSize = true,
            Font = UiTypography.CreateMono(26f, FontStyle.Bold),
            Padding = new Padding(14, 6, 14, 6),
            Margin = new Padding(0, 4, 0, 4),
            Visible = false
        };
        pairLayout.Controls.Add(_lblPairCode);

        _lblPairCountdown = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 6),
            Visible = false,
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblPairCountdown);
        pairLayout.Controls.Add(_lblPairCountdown);

        _pairHintPanel = CreateInfoPanel(VectorIconKind.Info, isWarning: false);
        pairLayout.Controls.Add(_pairHintPanel);

        _approvalBox = new Panel
        {
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            Padding = new Padding(14, 12, 14, 12),
            Margin = new Padding(0, 8, 0, 4),
            Visible = false
        };
        var appFlow = new FlowLayoutPanel
        {
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            BackColor = Color.Transparent
        };
        _lblApprovalPrompt = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.5f, FontStyle.Bold),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        var appBtns = new FlowLayoutPanel
        {
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            BackColor = Color.Transparent
        };
        _btnApprovePair = CreateCompactButton(FluentButtonKind.Primary);
        _btnApprovePair.Click += (_, _) => { _hostService.ApprovePendingPairing(); RefreshSnapshotNow(); };
        _btnRejectPair = CreateCompactButton(FluentButtonKind.Danger);
        _btnRejectPair.Click += (_, _) => { _hostService.RejectPendingPairing(); RefreshSnapshotNow(); };
        appBtns.Controls.Add(_btnApprovePair);
        appBtns.Controls.Add(_btnRejectPair);
        appFlow.Controls.Add(_lblApprovalPrompt);
        appFlow.Controls.Add(appBtns);
        _approvalBox.Controls.Add(appFlow);
        pairLayout.Controls.Add(_approvalBox);

        pairCard.Controls.Add(pairLayout);

        // Authorized devices card
        var devCard = CreateCard();
        var devLayout = CreateCardStack();
        _devicesHeading = CreateSectionHeading(VectorIconKind.Devices);
        devLayout.Controls.Add(_devicesHeading);

        var devRow = new TableLayoutPanel
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            ColumnCount = 2,
            RowCount = 1,
            BackColor = Color.Transparent
        };
        devRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        devRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

        _devicesListBorder = new Panel
        {
            Dock = DockStyle.Fill,
            Height = 112,
            Padding = new Padding(1),
            Margin = new Padding(0, 0, 10, 0)
        };
        _lstAuthorizedDevices = new ListBox
        {
            Dock = DockStyle.Fill,
            BorderStyle = BorderStyle.None,
            DrawMode = DrawMode.OwnerDrawFixed,
            ItemHeight = 32,
            IntegralHeight = false,
            Font = UiTypography.Create(9.5f, FontStyle.Regular),
            AccessibleName = "Lista de dispositivos autorizados"
        };
        _lstAuthorizedDevices.DrawItem += OnDrawAuthorizedDeviceItem;
        _lstAuthorizedDevices.SelectedIndexChanged += (_, _) => UpdateRevokeButtonState();
        _devicesListBorder.Controls.Add(_lstAuthorizedDevices);

        _btnRevokeDevice = CreateCompactButton(FluentButtonKind.Danger);
        _btnRevokeDevice.MinimumSize = new Size(106, 38);
        _btnRevokeDevice.Enabled = false;
        _btnRevokeDevice.Click += (_, _) => OnRevokeSelectedDevice();

        devRow.Controls.Add(_devicesListBorder, 0, 0);
        devRow.Controls.Add(_btnRevokeDevice, 1, 0);
        devLayout.Controls.Add(devRow);
        devCard.Controls.Add(devLayout);

        page.AddCard(pairCard);
        page.AddCard(devCard);
    }

    // ==================== PAGE 3: PERMISSIONS ====================
    private void BuildPermissionsPage()
    {
        var page = CreatePage(ConfigPage.Permissions);

        var elevCard = CreateCard();
        var elevLayout = CreateCardStack();

        _elevatedHeading = CreateSectionHeading(VectorIconKind.Permissions);
        _elevatedHeading.Dock = DockStyle.Top;
        _elevatedHeading.Margin = new Padding(0, 0, 0, 6);
        elevLayout.Controls.Add(_elevatedHeading);

        _elevatedStatePill = new FluentStatusPill
        {
            Font = UiTypography.Create(8.75f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 10)
        };
        elevLayout.Controls.Add(_elevatedStatePill);

        var grid = CreateKeyValueTable(3);
        (_lblElevatedStatusKey, _lblElevatedStatusVal) = AddKeyValueRow(grid, 0, monoValue: false);
        (_lblElevatedBackendKey, _lblElevatedBackendVal) = AddKeyValueRow(grid, 1, monoValue: false);
        (_lblElevatedRemainingKey, _lblElevatedRemainingVal) = AddKeyValueRow(grid, 2, monoValue: false);
        elevLayout.Controls.Add(grid);

        _lblElevatedModeKey = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.25f, FontStyle.Bold),
            Margin = new Padding(0, 10, 0, 4),
            BackColor = Color.Transparent
        };
        _primaryLabels.Add(_lblElevatedModeKey);
        elevLayout.Controls.Add(_lblElevatedModeKey);

        _elevatedModeSelector = new FluentSegmentedSelector();
        _elevatedModeSelector.SetOptions(new[]
        {
            ("15m", UiStrings.ElevatedMode15m(_language)),
            ("30m", UiStrings.ElevatedMode30m(_language)),
            ("60m", UiStrings.ElevatedMode60m(_language)),
            ("120m", UiStrings.ElevatedMode120m(_language)),
            ("session", UiStrings.ElevatedModeSession(_language)),
            ("permanent", UiStrings.ElevatedModePermanent(_language))
        });
        _elevatedModeSelector.SelectKey(_selectedElevatedMode, raiseEvent: false);
        _elevatedModeSelector.SelectionChanged += (_, modeKey) =>
        {
            _selectedElevatedMode = modeKey;
            // Only stores non-privileged UI selector preference — never enables or grants elevation!
            _hostService.SetPreferredElevatedMode(modeKey);
            UpdatePermissionsNoticeText();
        };
        _selectors.Add(_elevatedModeSelector);
        elevLayout.Controls.Add(_elevatedModeSelector);

        _tglElevatedOnStart = new FluentToggleSwitch
        {
            Width = 540,
            Checked = false,
            IsInteractive = false,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 4, 0, 8)
        };
        _toggles.Add(_tglElevatedOnStart);
        elevLayout.Controls.Add(_tglElevatedOnStart);

        var controlsFlow = new FlowLayoutPanel
        {
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            WrapContents = true,
            BackColor = Color.Transparent,
            Margin = new Padding(0, 4, 0, 6)
        };
        _btnActivateElevated = CreateCompactButton(FluentButtonKind.Primary, VectorIconKind.Permissions);
        _btnActivateElevated.Click += (_, _) =>
        {
            _hostService.RequestActivateElevatedControl();
            RefreshSnapshotNow();
            UpdatePermissionsNoticeText();
        };

        _btnDeactivateElevated = CreateCompactButton(FluentButtonKind.OutlineNeutral);
        _btnDeactivateElevated.Click += (_, _) =>
        {
            _hostService.RevokeElevatedControl();
            RefreshSnapshotNow();
            UpdatePermissionsNoticeText();
        };

        controlsFlow.Controls.Add(_btnActivateElevated);
        controlsFlow.Controls.Add(_btnDeactivateElevated);
        elevLayout.Controls.Add(controlsFlow);

        _elevatedModeNoticePanel = CreateInfoPanel(VectorIconKind.Warning, isWarning: true);
        elevLayout.Controls.Add(_elevatedModeNoticePanel);

        _elevatedLimitsPanel = CreateInfoPanel(VectorIconKind.Info, isWarning: false);
        elevLayout.Controls.Add(_elevatedLimitsPanel);

        elevCard.Controls.Add(elevLayout);
        page.AddCard(elevCard);
    }

    // ==================== PAGE 4: SETTINGS ====================
    private void BuildSettingsPage()
    {
        var page = CreatePage(ConfigPage.Settings);

        // Card 1: Appearance & Theme (Dark / Light / System)
        var appearanceCard = CreateCard();
        var appearanceLayout = CreateCardStack();
        _appearanceHeading = CreateSectionHeading(VectorIconKind.Settings);
        appearanceLayout.Controls.Add(_appearanceHeading);

        _lblAppearanceDesc = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 10),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblAppearanceDesc);
        appearanceLayout.Controls.Add(_lblAppearanceDesc);

        _themeSelector = new FluentSegmentedSelector();
        _themeSelector.SetOptions(new[]
        {
            ("dark", UiStrings.ThemeDark(_language)),
            ("light", UiStrings.ThemeLight(_language)),
            ("system", UiStrings.ThemeSystem(_language))
        });
        _themeSelector.SelectKey(ThemePalette.ToCode(_themeMode), raiseEvent: false);
        _themeSelector.SelectionChanged += (_, code) => SetThemeMode(ThemePalette.ParseMode(code), persist: true);
        _selectors.Add(_themeSelector);
        appearanceLayout.Controls.Add(_themeSelector);
        appearanceCard.Controls.Add(appearanceLayout);

        // Card 2: Language
        var langCard = CreateCard();
        var langLayout = CreateCardStack();
        _languageHeading = CreateSectionHeading(VectorIconKind.General);
        langLayout.Controls.Add(_languageHeading);

        _lblLanguageDesc = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 10),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblLanguageDesc);
        langLayout.Controls.Add(_lblLanguageDesc);

        _languageSelector = new FluentSegmentedSelector();
        _languageSelector.SetOptions(new[]
        {
            ("es", "Español"),
            ("en", "English")
        });
        _languageSelector.SelectKey(_language == UiLanguage.English ? "en" : "es", raiseEvent: false);
        _languageSelector.SelectionChanged += (_, code) => SetLanguage(code == "en" ? UiLanguage.English : UiLanguage.Spanish);
        _selectors.Add(_languageSelector);
        langLayout.Controls.Add(_languageSelector);
        langCard.Controls.Add(langLayout);

        // Card 3: Optional Windows sign-in auto-start (Phase D.5.1.1 Checkpoint E)
        var startupCard = CreateCard();
        var startupLayout = CreateCardStack();
        _startupHeading = CreateSectionHeading(VectorIconKind.Info);
        startupLayout.Controls.Add(_startupHeading);

        bool startupEnabled = _hostService.StartupManager.IsEnabled();
        bool startupMinimized = _hostService.StartupManager.IsMinimizedConfigured();

        _tglStartWithWindows = new FluentToggleSwitch
        {
            Width = 540,
            Checked = startupEnabled,
            IsInteractive = true,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 2, 0, 4)
        };
        _tglStartMinimized = new FluentToggleSwitch
        {
            Width = 540,
            Checked = startupMinimized,
            IsInteractive = startupEnabled,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 2, 0, 8)
        };
        _tglStartWithWindows.CheckedChanged += (_, _) => HandleStartupToggleChanged();
        _tglStartMinimized.CheckedChanged += (_, _) => HandleStartupToggleChanged();
        _toggles.Add(_tglStartWithWindows);
        _toggles.Add(_tglStartMinimized);

        _lblStartupHint = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(8.75f, FontStyle.Italic),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblStartupHint);

        startupLayout.Controls.Add(_tglStartWithWindows);
        startupLayout.Controls.Add(_tglStartMinimized);
        startupLayout.Controls.Add(_lblStartupHint);
        startupCard.Controls.Add(startupLayout);

        // Card 4: Optional Windows Internet Route Priority (Phase D.5.1.1 Checkpoint D)
        var usbRouteCard = CreateCard();
        var usbRouteLayout = CreateCardStack();
        _usbRouteHeading = CreateSectionHeading(VectorIconKind.Settings);
        usbRouteLayout.Controls.Add(_usbRouteHeading);

        _lblUsbRouteDesc = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(9.0f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblUsbRouteDesc);
        usbRouteLayout.Controls.Add(_lblUsbRouteDesc);

        _lblUsbRouteStatus = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(8.75f, FontStyle.Bold),
            Margin = new Padding(0, 0, 0, 10),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblUsbRouteStatus);
        usbRouteLayout.Controls.Add(_lblUsbRouteStatus);

        var usbRouteBtnRow = new FlowLayoutPanel
        {
            AutoSize = true,
            FlowDirection = FlowDirection.LeftToRight,
            WrapContents = true,
            BackColor = Color.Transparent,
            Margin = new Padding(0)
        };
        _btnApplyUsbRoute = new FluentButton
        {
            Kind = FluentButtonKind.Primary,
            AutoSize = true,
            MinimumSize = new Size(210, 34),
            Margin = new Padding(0, 0, 8, 4)
        };
        _btnApplyUsbRoute.Click += async (_, _) => await HandleApplyUsbRoutePriorityAsync();
        _buttons.Add(_btnApplyUsbRoute);

        _btnRestoreUsbRoute = new FluentButton
        {
            Kind = FluentButtonKind.Secondary,
            AutoSize = true,
            MinimumSize = new Size(190, 34),
            Margin = new Padding(0, 0, 0, 4)
        };
        _btnRestoreUsbRoute.Click += async (_, _) => await HandleRestoreUsbRoutePriorityAsync();
        _buttons.Add(_btnRestoreUsbRoute);

        usbRouteBtnRow.Controls.Add(_btnApplyUsbRoute);
        usbRouteBtnRow.Controls.Add(_btnRestoreUsbRoute);
        usbRouteLayout.Controls.Add(usbRouteBtnRow);
        usbRouteCard.Controls.Add(usbRouteLayout);

        // Card 5: Advanced Windows Control (UAC / Secure Desktop capability status — Phase D.5.1.2.2)
        var advControlCard = CreateCard();
        var advControlLayout = CreateCardStack();
        _advControlHeading = CreateSectionHeading(VectorIconKind.Security);
        advControlLayout.Controls.Add(_advControlHeading);

        _lblAdvControlDesc = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(9.0f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblAdvControlDesc);
        advControlLayout.Controls.Add(_lblAdvControlDesc);

        _lblAdvControlStatus = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(8.75f, FontStyle.Bold),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblAdvControlStatus);
        advControlLayout.Controls.Add(_lblAdvControlStatus);

        _btnRefreshAdvControl = new FluentButton
        {
            Kind = FluentButtonKind.Secondary,
            AutoSize = true,
            MinimumSize = new Size(160, 32),
            Margin = new Padding(0)
        };
        _btnRefreshAdvControl.Click += (_, _) => RefreshAdvancedControlStatusUi();
        _buttons.Add(_btnRefreshAdvControl);
        advControlLayout.Controls.Add(_btnRefreshAdvControl);
        advControlCard.Controls.Add(advControlLayout);

        page.AddCard(appearanceCard);
        page.AddCard(langCard);
        page.AddCard(startupCard);
        page.AddCard(usbRouteCard);
        page.AddCard(advControlCard);
        RefreshUsbRouteStatusUi();
        RefreshAdvancedControlStatusUi();
    }

    private void RefreshAdvancedControlStatusUi()
    {
        if (_lblAdvControlStatus is null) return;
        var svc = AndroidRemote.InputCore.Ipc.WindowsInputServiceStatus.QueryStatus();
        var cap = AndroidRemote.Receiver.Input.WindowsDesktopContextHelper.QueryCurrentProcessCapability(
            isServiceInstalledAndAuthorized: false);

        string svcState = (svc.IsInstalled, svc.IsRunning) switch
        {
            (true, true) => _language == UiLanguage.Spanish ? "Servicio instalado y en ejecución" : "Service installed and running",
            (true, false) => _language == UiLanguage.Spanish ? "Servicio instalado (detenido)" : "Service installed (stopped)",
            _ => _language == UiLanguage.Spanish ? "Servicio no instalado" : "Service not installed"
        };

        string secureDeskNote = svc.IsInstalled && svc.IsRunning
            ? (_language == UiLanguage.Spanish
                ? "Escritorio seguro UAC: servicio activo (pendiente de validación física)"
                : "UAC secure desktop: service active (physical validation required)")
            : (_language == UiLanguage.Spanish
                ? "Escritorio seguro UAC: no disponible"
                : "UAC secure desktop: unavailable");

        string desktop = string.IsNullOrWhiteSpace(cap.RawDesktopName) ? "Default" : cap.RawDesktopName;
        string elevatedLabel = cap.CanControlElevatedApps
            ? (_language == UiLanguage.Spanish ? "Apps elevadas: disponibles" : "Elevated apps: available")
            : (_language == UiLanguage.Spanish ? "Control estándar" : "Standard control");

        _lblAdvControlStatus.Text =
            $"{svcState} · {elevatedLabel} · {secureDeskNote} (Desktop: {desktop})";
    }

    private bool _updatingStartupToggles;

    private void HandleStartupToggleChanged()
    {
        if (_updatingStartupToggles) return;
        _updatingStartupToggles = true;
        try
        {
            bool enabled = _tglStartWithWindows.Checked;
            bool minimized = _tglStartMinimized.Checked;
            var (ok, err) = _hostService.StartupManager.SetEnabled(enabled, minimized);
            if (!ok)
            {
                _tglStartWithWindows.Checked = _hostService.StartupManager.IsEnabled();
                _tglStartMinimized.Checked = _hostService.StartupManager.IsMinimizedConfigured();
                MessageBox.Show(
                    this,
                    err ?? "No se pudo actualizar el inicio automático con Windows.",
                    "AndroidRemote",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Warning);
            }
            _tglStartMinimized.IsInteractive = _tglStartWithWindows.Checked;
        }
        finally
        {
            _updatingStartupToggles = false;
        }
    }

    private void RefreshUsbRouteStatusUi()
    {
        if (_lblUsbRouteStatus is null) return;
        RoutePolicyPlan plan = _hostService.InternetPriorityManager.BuildPolicyPlan();
        WindowsRouteBackupRecord? backup = _hostService.InternetPriorityManager.LoadBackup();

        _btnRestoreUsbRoute.Enabled = backup is not null;

        if (backup is not null)
        {
            _lblUsbRouteStatus.Text = _language == UiLanguage.Spanish
                ? $"Política aplicada: {backup.PrimaryAdapter.Name} preferido sobre {backup.UsbAdapter.Name}. Copia previa guardada."
                : $"Policy active: {backup.PrimaryAdapter.Name} preferred over {backup.UsbAdapter.Name}. Backup saved.";
        }
        else if (plan.CanApply && plan.PrimaryAdapter is not null && plan.UsbAdapter is not null)
        {
            _lblUsbRouteStatus.Text = _language == UiLanguage.Spanish
                ? $"Listo: Principal = {plan.PrimaryAdapter.Name} (idx {plan.PrimaryAdapter.Ipv4InterfaceIndex}) | USB = {plan.UsbAdapter.Name} (idx {plan.UsbAdapter.Ipv4InterfaceIndex})."
                : $"Ready: Primary = {plan.PrimaryAdapter.Name} (idx {plan.PrimaryAdapter.Ipv4InterfaceIndex}) | USB = {plan.UsbAdapter.Name} (idx {plan.UsbAdapter.Ipv4InterfaceIndex}).";
        }
        else
        {
            _lblUsbRouteStatus.Text = _language == UiLanguage.Spanish
                ? $"Sin cambios activos ({plan.ReasonCode}). Conecta el anclaje USB y tu Wi-Fi/Ethernet para aplicar."
                : $"No active changes ({plan.ReasonCode}). Connect USB tethering and home Wi-Fi/Ethernet to apply.";
        }
    }

    private async Task HandleApplyUsbRoutePriorityAsync()
    {
        RoutePolicyPlan plan = _hostService.InternetPriorityManager.BuildPolicyPlan();
        if (!plan.CanApply || plan.PrimaryAdapter is null || plan.UsbAdapter is null)
        {
            RefreshUsbRouteStatusUi();
            MessageBox.Show(
                this,
                _language == UiLanguage.Spanish
                    ? $"No se detectaron ambos adaptadores activos ({plan.ReasonCode}). La configuración de red permanece sin cambios."
                    : $"Both active adapters were not detected ({plan.ReasonCode}). Network configuration remains unchanged.",
                "AndroidRemote",
                MessageBoxButtons.OK,
                MessageBoxIcon.Information);
            return;
        }

        string confirmText = _language == UiLanguage.Spanish
            ? $"Se solicitará permiso de administrador (UAC) únicamente para ajustar la métrica IPv4 de:\n\n" +
              $"• Principal: {plan.PrimaryAdapter.Name} (índice {plan.PrimaryAdapter.Ipv4InterfaceIndex}) → métrica {plan.TargetPrimaryMetric}\n" +
              $"• Respaldo USB: {plan.UsbAdapter.Name} (índice {plan.UsbAdapter.Ipv4InterfaceIndex}) → métrica {plan.TargetUsbMetric}\n\n" +
              $"No se modificarán IPs, DNS, Firewall ni rutas VPN. Podrás restaurar los valores anteriores en cualquier momento.\n\n¿Deseas continuar?"
            : $"Windows administrator approval (UAC) will be requested solely to adjust the IPv4 metric of:\n\n" +
              $"• Primary: {plan.PrimaryAdapter.Name} (index {plan.PrimaryAdapter.Ipv4InterfaceIndex}) → metric {plan.TargetPrimaryMetric}\n" +
              $"• USB Backup: {plan.UsbAdapter.Name} (index {plan.UsbAdapter.Ipv4InterfaceIndex}) → metric {plan.TargetUsbMetric}\n\n" +
              $"IPs, DNS, Firewall and VPN routes will not be modified. You can restore the previous settings at any time.\n\nContinue?";

        if (MessageBox.Show(this, confirmText, "AndroidRemote", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes)
        {
            return;
        }

        _btnApplyUsbRoute.Enabled = false;
        _btnRestoreUsbRoute.Enabled = false;
        try
        {
            RouteOperationResult result = await _hostService.InternetPriorityManager.ApplyPreferHomeInternetAsync();
            RefreshUsbRouteStatusUi();
            MessageBox.Show(
                this,
                result.DetailMessage,
                "AndroidRemote",
                MessageBoxButtons.OK,
                result.Succeeded ? MessageBoxIcon.Information : MessageBoxIcon.Warning);
        }
        finally
        {
            _btnApplyUsbRoute.Enabled = true;
            RefreshUsbRouteStatusUi();
        }
    }

    private async Task HandleRestoreUsbRoutePriorityAsync()
    {
        _btnApplyUsbRoute.Enabled = false;
        _btnRestoreUsbRoute.Enabled = false;
        try
        {
            RouteOperationResult result = await _hostService.InternetPriorityManager.RestorePreviousPolicyAsync();
            RefreshUsbRouteStatusUi();
            MessageBox.Show(
                this,
                result.DetailMessage,
                "AndroidRemote",
                MessageBoxButtons.OK,
                result.Succeeded ? MessageBoxIcon.Information : MessageBoxIcon.Warning);
        }
        finally
        {
            _btnApplyUsbRoute.Enabled = true;
            RefreshUsbRouteStatusUi();
        }
    }

    // ==================== PAGE 5: DIAGNOSTICS ====================
    private void BuildDiagnosticsPage()
    {
        var page = CreatePage(ConfigPage.Diagnostics);

        var summaryCard = CreateCard();
        var summaryLayout = CreateCardStack();
        _diagSummaryHeading = CreateSectionHeading(VectorIconKind.Diagnostics);
        summaryLayout.Controls.Add(_diagSummaryHeading);

        var grid = CreateKeyValueTable(5);
        (_lblDiagTcpKey, _lblDiagTcpVal) = AddKeyValueRow(grid, 0, monoValue: false);
        (_lblDiagUdpKey, _lblDiagUdpVal) = AddKeyValueRow(grid, 1, monoValue: false);
        (_lblDiagTlsKey, _lblDiagTlsVal) = AddKeyValueRow(grid, 2, monoValue: true);
        (_lblDiagBackendKey, _lblDiagBackendVal) = AddKeyValueRow(grid, 3, monoValue: false);
        (_lblDiagRecoveryKey, _lblDiagRecoveryVal) = AddKeyValueRow(grid, 4, monoValue: false);
        summaryLayout.Controls.Add(grid);
        summaryCard.Controls.Add(summaryLayout);

        // ESP32-S3 opt-in serial discovery & experimental HID movement card (Phase D.5.2.3 Stages A & B)
        // Strictly opt-in: Standard mouse movement is default; never opens COM ports at startup.
        var esp32Card = CreateCard();
        var esp32Layout = CreateCardStack();
        _diagEsp32Heading = CreateSectionHeading(VectorIconKind.Diagnostics);
        esp32Layout.Controls.Add(_diagEsp32Heading);

        _lblDiagEsp32Desc = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(9.0f, FontStyle.Regular),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblDiagEsp32Desc);
        esp32Layout.Controls.Add(_lblDiagEsp32Desc);

        _lblDiagEsp32MoveStatus = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.Create(8.75f, FontStyle.Bold),
            Margin = new Padding(0, 0, 0, 8),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblDiagEsp32MoveStatus);
        esp32Layout.Controls.Add(_lblDiagEsp32MoveStatus);

        var esp32BtnFlow = new FlowLayoutPanel
        {
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            WrapContents = true,
            FlowDirection = FlowDirection.LeftToRight,
            Margin = new Padding(0, 0, 0, 8),
            Padding = new Padding(0),
            BackColor = Color.Transparent
        };

        _btnDiagEsp32EnableMove = new FluentButton
        {
            Kind = FluentButtonKind.Secondary,
            AutoSize = true,
            MinimumSize = new Size(210, 32),
            Margin = new Padding(0, 0, 8, 6)
        };
        _btnDiagEsp32EnableMove.Click += async (_, _) => await HandleEnableEsp32MovementAsync();
        _buttons.Add(_btnDiagEsp32EnableMove);
        esp32BtnFlow.Controls.Add(_btnDiagEsp32EnableMove);

        _btnDiagEsp32ReturnStandard = new FluentButton
        {
            Kind = FluentButtonKind.Secondary,
            AutoSize = true,
            MinimumSize = new Size(150, 32),
            Margin = new Padding(0, 0, 8, 6)
        };
        _btnDiagEsp32ReturnStandard.Click += (_, _) => HandleDisableEsp32Movement();
        _buttons.Add(_btnDiagEsp32ReturnStandard);
        esp32BtnFlow.Controls.Add(_btnDiagEsp32ReturnStandard);

        _btnDiagEsp32Probe = new FluentButton
        {
            Kind = FluentButtonKind.Secondary,
            AutoSize = true,
            MinimumSize = new Size(210, 32),
            Margin = new Padding(0, 0, 0, 6)
        };
        _btnDiagEsp32Probe.Click += async (_, _) => await HandleEsp32DiagnosticProbeAsync();
        _buttons.Add(_btnDiagEsp32Probe);
        esp32BtnFlow.Controls.Add(_btnDiagEsp32Probe);

        esp32Layout.Controls.Add(esp32BtnFlow);

        _lblDiagEsp32Result = new Label
        {
            AutoSize = true,
            MaximumSize = new Size(560, 0),
            Font = UiTypography.CreateMono(8.5f, FontStyle.Regular),
            Margin = new Padding(0),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(_lblDiagEsp32Result);
        esp32Layout.Controls.Add(_lblDiagEsp32Result);

        esp32Card.Controls.Add(esp32Layout);
        _hostService.Esp32MovementBackend.StatusChanged += OnEsp32MovementStatusChanged;

        // Build identity card (Phase D.2.6.2)
        var buildCard = CreateCard();
        var buildLayout = CreateCardStack();
        _diagBuildHeading = CreateSectionHeading(VectorIconKind.Info);
        buildLayout.Controls.Add(_diagBuildHeading);

        var buildGrid = CreateKeyValueTable(5);
        (_lblDiagVersionKey, _lblDiagVersionVal) = AddKeyValueRow(buildGrid, 0, monoValue: true);
        (_lblDiagPhaseKey, _lblDiagPhaseVal) = AddKeyValueRow(buildGrid, 1, monoValue: false);
        (_lblDiagBuildIdKey, _lblDiagBuildIdVal) = AddKeyValueRow(buildGrid, 2, monoValue: true);
        (_lblDiagBuildDateKey, _lblDiagBuildDateVal) = AddKeyValueRow(buildGrid, 3, monoValue: true);
        (_lblDiagExePathKey, _lblDiagExePathVal) = AddKeyValueRow(buildGrid, 4, monoValue: true);

        ReceiverBuildIdentity bid = BuildIdentity.Current;
        _lblDiagVersionVal.Text = bid.AppVersion;
        _lblDiagPhaseVal.Text = bid.Phase;
        _lblDiagBuildIdVal.Text = bid.BuildId;
        _lblDiagBuildDateVal.Text = bid.BuildDateLocal;
        _lblDiagExePathVal.Text = bid.ExecutablePath;
        _lblDiagExePathVal.MaximumSize = new Size(440, 0);

        buildLayout.Controls.Add(buildGrid);
        buildCard.Controls.Add(buildLayout);

        var logCard = CreateCard();
        var logLayout = CreateCardStack();
        _diagLogHeading = CreateSectionHeading(VectorIconKind.Info);
        logLayout.Controls.Add(_diagLogHeading);

        _logBoxBorder = new Panel
        {
            Dock = DockStyle.Top,
            Height = 250,
            Padding = new Padding(1)
        };
        _logBox = new TextBox
        {
            Dock = DockStyle.Fill,
            Multiline = true,
            ReadOnly = true,
            ScrollBars = ScrollBars.Vertical,
            BorderStyle = BorderStyle.None,
            Font = UiTypography.CreateMono(8.75f, FontStyle.Regular),
            AccessibleName = "Registro de diagnóstico reciente"
        };
        _logBoxBorder.Controls.Add(_logBox);
        logLayout.Controls.Add(_logBoxBorder);
        logCard.Controls.Add(logLayout);

        page.AddCard(summaryCard);
        page.AddCard(esp32Card);
        page.AddCard(buildCard);
        page.AddCard(logCard);
    }

    private void OnEsp32MovementStatusChanged(Esp32MovementBackendSnapshot snapshot)
    {
        if (IsDisposed || !IsHandleCreated) return;
        try
        {
            BeginInvoke(() => RefreshEsp32MovementUi(snapshot));
        }
        catch
        {
        }
    }

    private void RefreshEsp32MovementUi(Esp32MovementBackendSnapshot? snap = null)
    {
        if (IsDisposed || _lblDiagEsp32MoveStatus is null) return;
        Esp32MovementBackendSnapshot s = snap ?? _hostService.Esp32MovementBackend.GetSnapshot();

        string stateText = s.State switch
        {
            Esp32MovementBackendState.Disabled => _language == UiLanguage.Spanish
                ? "Estándar (predeterminado)"
                : "Standard (default)",
            Esp32MovementBackendState.Activating => _language == UiLanguage.Spanish
                ? "Activando ESP32-S3 HID..."
                : "Activating ESP32-S3 HID...",
            Esp32MovementBackendState.Active => _language == UiLanguage.Spanish
                ? $"ESP32-S3 HID experimental ACTIVO en {s.ActivePortName} (fw={s.FirmwareVersion}, UART ACK={s.UartAcknowledgedPackets})"
                : $"Experimental ESP32-S3 HID ACTIVE on {s.ActivePortName} (fw={s.FirmwareVersion}, UART ACK={s.UartAcknowledgedPackets})",
            Esp32MovementBackendState.FallbackToStandard => _language == UiLanguage.Spanish
                ? $"Estándar (respaldo automático) — {s.LastError}"
                : $"Standard (automatic fallback) — {s.LastError}",
            _ => "Estándar"
        };

        _lblDiagEsp32MoveStatus.Text = UiStrings.DiagEsp32MoveModeLabel(_language, stateText);
        _btnDiagEsp32EnableMove.Enabled = s.State is Esp32MovementBackendState.Disabled or Esp32MovementBackendState.FallbackToStandard;
        _btnDiagEsp32ReturnStandard.Enabled = s.State is Esp32MovementBackendState.Active or Esp32MovementBackendState.Activating;
    }

    private async Task HandleEnableEsp32MovementAsync()
    {
        if (IsDisposed) return;

        _esp32ProbeCts?.Cancel();
        _esp32ProbeCts?.Dispose();
        _esp32ProbeCts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        CancellationToken ct = _esp32ProbeCts.Token;

        _btnDiagEsp32EnableMove.Enabled = false;
        RefreshEsp32MovementUi();

        try
        {
            await _hostService.Esp32MovementBackend.EnableAsync(ct);
        }
        finally
        {
            if (!IsDisposed) RefreshEsp32MovementUi();
        }
    }

    private void HandleDisableEsp32Movement()
    {
        if (IsDisposed) return;
        _hostService.Esp32MovementBackend.Disable();
        RefreshEsp32MovementUi();
    }

    private async Task HandleEsp32DiagnosticProbeAsync()
    {
        if (IsDisposed) return;

        if (_hostService.Esp32MovementBackend.IsMovementActive)
        {
            Esp32MovementBackendSnapshot activeSnap = _hostService.Esp32MovementBackend.GetSnapshot();
            _esp32ProbeHasRun = true;
            _lblDiagEsp32Result.Text = _language == UiLanguage.Spanish
                ? $"Puerto {activeSnap.ActivePortName} en uso por el backend activo de movimiento ESP32-S3 (fw={activeSnap.FirmwareVersion}, UART ACK={activeSnap.UartAcknowledgedPackets}). Pulsa 'Volver a Estándar' para ejecutar un sondeo exclusivo."
                : $"Port {activeSnap.ActivePortName} is held by the active ESP32-S3 movement backend (fw={activeSnap.FirmwareVersion}, UART ACK={activeSnap.UartAcknowledgedPackets}). Click 'Return to Standard' to run an exclusive probe.";
            return;
        }

        _esp32ProbeCts?.Cancel();
        _esp32ProbeCts?.Dispose();
        _esp32ProbeCts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        CancellationToken ct = _esp32ProbeCts.Token;

        _btnDiagEsp32Probe.Enabled = false;
        _esp32ProbeHasRun = true;
        _lblDiagEsp32Result.Text = UiStrings.DiagEsp32Probing(_language);

        try
        {
            using var client = new Esp32DiagnosticClient();
            Esp32DiscoveryReport report = await client.DiscoverAndProbeAsync(ct);

            if (IsDisposed) return;

            var lines = new List<string> { report.Summary };
            foreach (Esp32PortProbeResult attempt in report.ProbeAttempts)
            {
                lines.Add($"• {attempt.PortName}: {attempt.Outcome} ({attempt.Elapsed.TotalMilliseconds:0} ms) — {attempt.Detail}");
            }

            _lblDiagEsp32Result.Text = string.Join(Environment.NewLine, lines);
        }
        catch (OperationCanceledException)
        {
            if (!IsDisposed)
                _lblDiagEsp32Result.Text = _language == UiLanguage.Spanish
                    ? "Diagnóstico cancelado o tiempo de espera agotado."
                    : "Diagnostic cancelled or timed out.";
        }
        catch (Exception ex)
        {
            if (!IsDisposed)
                _lblDiagEsp32Result.Text = $"Error: {ex.Message}";
        }
        finally
        {
            if (!IsDisposed)
                _btnDiagEsp32Probe.Enabled = true;
        }
    }

    // ==================== HELPERS ====================
    private ScrollablePagePanel CreatePage(ConfigPage key)
    {
        var page = new ScrollablePagePanel
        {
            Dock = DockStyle.Fill,
            Visible = false,
            Padding = new Padding(22, 18, 22, 18)
        };
        page.SizeChanged += (_, _) => UpdateResponsiveWrapping();
        _pages[key] = page;
        _contentHost.Controls.Add(page);
        return page;
    }

    private FluentCard CreateCard()
    {
        var card = new FluentCard();
        _cards.Add(card);
        return card;
    }

    private static TableLayoutPanel CreateCardStack()
    {
        var stack = new TableLayoutPanel
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            ColumnCount = 1,
            BackColor = Color.Transparent,
            Margin = new Padding(0),
            Padding = new Padding(0)
        };
        stack.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        return stack;
    }

    private FluentSectionHeading CreateSectionHeading(VectorIconKind icon)
    {
        var heading = new FluentSectionHeading
        {
            Dock = DockStyle.Top,
            IconKind = icon,
            Font = UiTypography.Create(10.75f, FontStyle.Bold)
        };
        _headings.Add(heading);
        return heading;
    }

    private FluentInfoPanel CreateInfoPanel(VectorIconKind icon, bool isWarning)
    {
        var panel = new FluentInfoPanel
        {
            IconKind = icon,
            IsWarning = isWarning,
            Dock = DockStyle.Top
        };
        _infoPanels.Add(panel);
        return panel;
    }

    private static TableLayoutPanel CreateKeyValueTable(int rows)
    {
        var table = new TableLayoutPanel
        {
            Dock = DockStyle.Top,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            ColumnCount = 2,
            RowCount = rows,
            BackColor = Color.Transparent,
            Margin = new Padding(0, 2, 0, 2)
        };
        table.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 172));
        table.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        return table;
    }

    private (Label Key, Label Value) AddKeyValueRow(TableLayoutPanel table, int row, bool monoValue)
    {
        var key = new Label
        {
            AutoSize = true,
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 4, 12, 4),
            BackColor = Color.Transparent
        };
        var val = new Label
        {
            AutoSize = true,
            Font = monoValue ? UiTypography.CreateMono(9.25f, FontStyle.Regular) : UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 4, 0, 4),
            BackColor = Color.Transparent
        };
        _secondaryLabels.Add(key);
        if (monoValue) _monoLabels.Add(val);
        else _primaryLabels.Add(val);

        table.Controls.Add(key, 0, row);
        table.Controls.Add(val, 1, row);
        return (key, val);
    }

    private FluentButton CreateActionButton(FluentButtonKind kind)
    {
        var btn = new FluentButton
        {
            Kind = kind,
            Dock = DockStyle.Fill,
            Height = 42,
            Font = UiTypography.Create(9.5f, FontStyle.Regular),
            Margin = new Padding(4, 4, 6, 6)
        };
        _buttons.Add(btn);
        return btn;
    }

    private FluentButton CreateCompactButton(FluentButtonKind kind, VectorIconKind icon = VectorIconKind.None)
    {
        var btn = new FluentButton
        {
            Kind = kind,
            IconKind = icon,
            AutoSize = true,
            MinimumSize = new Size(104, 38),
            Padding = new Padding(10, 0, 10, 0),
            Font = UiTypography.Create(9.25f, FontStyle.Regular),
            Margin = new Padding(0, 0, 8, 6)
        };
        _buttons.Add(btn);
        return btn;
    }

    private void UpdateResponsiveWrapping()
    {
        int availW = Math.Max(260, _contentHost.ClientSize.Width - 104);
        foreach (FluentInfoPanel p in _infoPanels)
        {
            p.SetMaxTextWidth(availW);
        }
        int toggleW = Math.Max(240, availW);
        foreach (FluentToggleSwitch t in _toggles)
        {
            t.SetMaxTextWidth(toggleW);
        }
        if (_lblDiagExePathVal is not null)
        {
            _lblDiagExePathVal.MaximumSize = new Size(Math.Max(200, availW - 180), 0);
        }
        _lblAppearanceDesc.MaximumSize = new Size(availW, 0);
        _lblLanguageDesc.MaximumSize = new Size(availW, 0);
        _lblStartupHint.MaximumSize = new Size(availW, 0);
        _lblDiagEsp32Desc.MaximumSize = new Size(availW, 0);
        _lblDiagEsp32MoveStatus.MaximumSize = new Size(availW, 0);
        _lblDiagEsp32Result.MaximumSize = new Size(availW, 0);
        _lblApprovalPrompt.MaximumSize = new Size(Math.Max(220, availW - 28), 0);
    }

    private void ApplyThemePalette(ThemePalette p)
    {
        SuspendLayout();

        BackColor = p.AppBackground;
        ForeColor = p.PrimaryText;

        _headerPanel.BackColor = p.HeaderBackground;
        _headerLeftFlow.BackColor = p.HeaderBackground;
        _headerRightFlow.BackColor = p.HeaderBackground;
        _headerDivider.BackColor = p.SubtleBorder;
        _footerPanel.BackColor = p.FooterBackground;
        _footerDivider.BackColor = p.SubtleBorder;
        _sidebarPanel.BackColor = p.SidebarBackground;
        _navStack.BackColor = p.SidebarBackground;
        _sidebarDivider.BackColor = p.SubtleBorder;
        _contentHost.BackColor = p.AppBackground;

        _versionBadge.BackColor = p.SecondaryControl;
        _versionBadge.ForeColor = p.SecondaryText;

        _headerStatusPill.ApplyTheme(p);
        _elevatedStatePill.ApplyTheme(p);

        foreach (var nav in _navButtons.Values) nav.ApplyTheme(p);
        foreach (var pg in _pages.Values) pg.ApplyTheme(p);
        foreach (var card in _cards)
        {
            card.ApplyTheme(p);
            ApplyOpaqueCardContainerBackgrounds(card, p.CardBackground);
        }
        foreach (var heading in _headings) heading.ApplyTheme(p);
        foreach (var btn in _buttons) btn.ApplyTheme(p);
        foreach (var info in _infoPanels) info.ApplyTheme(p);
        foreach (var sel in _selectors) sel.ApplyTheme(p);
        foreach (var tgl in _toggles) tgl.ApplyTheme(p);
        foreach (var lbl in _primaryLabels) lbl.ForeColor = p.PrimaryText;
        foreach (var lbl in _secondaryLabels) lbl.ForeColor = p.SecondaryText;
        foreach (var lbl in _monoLabels) lbl.ForeColor = p.PrimaryText;

        _cboPairingDuration.ApplyTheme(p);

        _lblPairCode.BackColor = p.LogBackground;
        _lblPairCode.ForeColor = p.PrimaryAccent;

        _approvalBox.BackColor = p.WarningBackground;
        _lblApprovalPrompt.ForeColor = p.Warning;

        _devicesListBorder.BackColor = p.SubtleBorder;
        _lstAuthorizedDevices.BackColor = p.LogBackground;
        _lstAuthorizedDevices.ForeColor = p.PrimaryText;
        _lstAuthorizedDevices.Invalidate();

        _logBoxBorder.BackColor = p.SubtleBorder;
        _logBox.BackColor = p.LogBackground;
        _logBox.ForeColor = p.PrimaryText;

        ResumeLayout(true);
        Invalidate(true);
    }

    private void ApplyOpaqueCardContainerBackgrounds(Control root, Color cardBg)
    {
        foreach (Control c in root.Controls)
        {
            if (c is FluentInfoPanel or FluentToggleSwitch or FluentButton or FluentStatusPill or FluentComboBox or ListBox or TextBox)
            {
                continue;
            }
            if (c is TableLayoutPanel or FlowLayoutPanel)
            {
                c.BackColor = cardBg;
                ApplyOpaqueCardContainerBackgrounds(c, cardBg);
            }
            else if (c is Label lbl && !ReferenceEquals(lbl, _lblPairCode) && !ReferenceEquals(lbl, _lblApprovalPrompt))
            {
                lbl.BackColor = cardBg;
            }
        }
    }

    private void ApplyLocalization()
    {
        Text = UiStrings.WindowTitle(_language);

        _navButtons[ConfigPage.General].Text = UiStrings.NavGeneral(_language);
        _navButtons[ConfigPage.Security].Text = UiStrings.NavSecurity(_language);
        _navButtons[ConfigPage.Permissions].Text = UiStrings.NavPermissions(_language);
        _navButtons[ConfigPage.Settings].Text = UiStrings.NavSettings(_language);
        _navButtons[ConfigPage.Diagnostics].Text = UiStrings.NavDiagnostics(_language);
        foreach (var kv in _navButtons) kv.Value.AccessibleName = kv.Value.Text;

        _pendingPairingAlertBtn.Text = UiStrings.PairingPendingAlertBadge(_language);
        _pendingPairingAlertBtn.AccessibleName = _pendingPairingAlertBtn.Text;

        // Page 1: General
        _statusHeading.Text = UiStrings.StatusSectionTitle(_language);
        _actionsHeading.Text = UiStrings.ActionsSectionTitle(_language);
        _lblReceiverKey.Text = UiStrings.LabelReceiverState(_language);
        _lblConnectionKey.Text = UiStrings.LabelConnectionState(_language);
        _lblDeviceNameKey.Text = UiStrings.LabelDeviceName(_language);
        _lblLocalIpKey.Text = UiStrings.LabelLocalIps(_language);
        _lblDeviceIpKey.Text = UiStrings.LabelDeviceIp(_language);
        _lblPortsKey.Text = UiStrings.LabelPorts(_language);
        _lblDurationKey.Text = UiStrings.LabelDuration(_language);
        _btnStart.Text = UiStrings.ButtonStart(_language);
        _btnStop.Text = UiStrings.ButtonStop(_language);
        _btnDisconnect.Text = UiStrings.ButtonDisconnect(_language);
        _btnMinimizeTray.Text = UiStrings.ButtonMinimizeTray(_language);

        // Page 2: Security
        _securityHeading.Text = UiStrings.SecuritySectionTitle(_language);
        _lblTlsKey.Text = UiStrings.SecurityTlsStatusLabel(_language);
        _btnPairNew.Text = UiStrings.ButtonPairNewDevice(_language);
        _btnCancelPair.Text = UiStrings.ButtonCancelPairing(_language);
        _btnApprovePair.Text = UiStrings.ButtonAuthorize(_language);
        _btnRejectPair.Text = UiStrings.ButtonReject(_language);
        _devicesHeading.Text = UiStrings.AuthorizedDevicesTitle(_language);
        _btnRevokeDevice.Text = UiStrings.ButtonRevoke(_language);

        // Page 3: Permissions
        _elevatedHeading.Text = UiStrings.ElevatedSectionTitle(_language);
        _lblElevatedStatusKey.Text = UiStrings.ElevatedStatusLabel(_language);
        _lblElevatedBackendKey.Text = UiStrings.ElevatedBackendLabel(_language);
        _lblElevatedRemainingKey.Text = UiStrings.ElevatedRemainingLabel(_language);
        _lblElevatedModeKey.Text = UiStrings.ElevatedModeLabel(_language);
        _elevatedModeSelector.UpdateLabels(key => key switch
        {
            "15m" => UiStrings.ElevatedMode15m(_language),
            "30m" => UiStrings.ElevatedMode30m(_language),
            "60m" => UiStrings.ElevatedMode60m(_language),
            "120m" => UiStrings.ElevatedMode120m(_language),
            "session" => UiStrings.ElevatedModeSession(_language),
            "permanent" => UiStrings.ElevatedModePermanent(_language),
            _ => key
        });
        _tglElevatedOnStart.Text = UiStrings.ElevatedStartupPrefLabel(_language);
        _tglElevatedOnStart.AccessibleName = _tglElevatedOnStart.Text;
        _btnActivateElevated.Text = UiStrings.ButtonActivateElevated(_language);
        _btnDeactivateElevated.Text = UiStrings.ButtonDeactivateElevated(_language);
        _elevatedLimitsPanel.Message = UiStrings.ElevatedLimitationsNote(_language);
        UpdatePermissionsNoticeText();

        // Page 4: Settings
        _appearanceHeading.Text = UiStrings.SettingsAppearanceTitle(_language);
        _lblAppearanceDesc.Text = UiStrings.SettingsAppearanceDesc(_language);
        _themeSelector.UpdateLabels(key => key switch
        {
            "dark" => UiStrings.ThemeDark(_language),
            "light" => UiStrings.ThemeLight(_language),
            _ => UiStrings.ThemeSystem(_language)
        });

        _languageHeading.Text = UiStrings.SettingsLanguageTitle(_language);
        _lblLanguageDesc.Text = UiStrings.SettingsLanguageDesc(_language);
        _languageSelector.SelectKey(_language == UiLanguage.English ? "en" : "es", raiseEvent: false);

        _startupHeading.Text = UiStrings.SettingsStartupTitle(_language);
        _tglStartWithWindows.Text = UiStrings.SettingsStartWithWindows(_language);
        _tglStartWithWindows.AccessibleName = _tglStartWithWindows.Text;
        _tglStartMinimized.Text = UiStrings.SettingsStartMinimized(_language);
        _tglStartMinimized.AccessibleName = _tglStartMinimized.Text;
        _lblStartupHint.Text = UiStrings.SettingsStartupHint(_language);

        _usbRouteHeading.Text = UiStrings.SettingsUsbRouteTitle(_language);
        _lblUsbRouteDesc.Text = UiStrings.SettingsUsbRouteDesc(_language);
        _btnApplyUsbRoute.Text = UiStrings.SettingsUsbRouteApplyBtn(_language);
        _btnRestoreUsbRoute.Text = UiStrings.SettingsUsbRouteRestoreBtn(_language);
        _advControlHeading.Text = UiStrings.SettingsAdvancedControlTitle(_language);
        _lblAdvControlDesc.Text = UiStrings.SettingsAdvancedControlDesc(_language);
        _btnRefreshAdvControl.Text = UiStrings.SettingsAdvancedControlRefreshBtn(_language);
        RefreshUsbRouteStatusUi();
        RefreshAdvancedControlStatusUi();

        // Page 5: Diagnostics
        _diagSummaryHeading.Text = UiStrings.DiagSummaryTitle(_language);
        _diagEsp32Heading.Text = UiStrings.DiagEsp32Title(_language);
        _lblDiagEsp32Desc.Text = UiStrings.DiagEsp32Desc(_language);
        _btnDiagEsp32Probe.Text = UiStrings.DiagEsp32ProbeBtn(_language);
        _btnDiagEsp32EnableMove.Text = UiStrings.DiagEsp32EnableMoveBtn(_language);
        _btnDiagEsp32ReturnStandard.Text = UiStrings.DiagEsp32ReturnStandardBtn(_language);
        RefreshEsp32MovementUi();
        if (!_esp32ProbeHasRun)
        {
            _lblDiagEsp32Result.Text = UiStrings.DiagEsp32IdleStatus(_language);
        }
        _diagBuildHeading.Text = UiStrings.DiagBuildIdentityTitle(_language);
        _diagLogHeading.Text = UiStrings.DiagnosticsSectionTitle(_language);
        _lblDiagTcpKey.Text = UiStrings.DiagTcpLabel(_language);
        _lblDiagUdpKey.Text = UiStrings.DiagUdpLabel(_language);
        _lblDiagTlsKey.Text = UiStrings.DiagTlsLabel(_language);
        _lblDiagBackendKey.Text = UiStrings.ElevatedBackendLabel(_language);
        _lblDiagRecoveryKey.Text = UiStrings.DiagRecoveryLabel(_language);
        _lblDiagVersionKey.Text = UiStrings.DiagAppVersionLabel(_language);
        _lblDiagPhaseKey.Text = UiStrings.DiagPhaseLabel(_language);
        _lblDiagBuildIdKey.Text = UiStrings.DiagBuildIdLabel(_language);
        _lblDiagBuildDateKey.Text = UiStrings.DiagBuildDateLabel(_language);
        _lblDiagExePathKey.Text = UiStrings.DiagExePathLabel(_language);

        foreach (FluentButton b in _buttons)
        {
            b.AccessibleName = b.Text;
        }
        UpdateResponsiveWrapping();
    }

    private void UpdatePermissionsNoticeText()
    {
        _elevatedModeNoticePanel.Message = UiStrings.ElevatedModeUnavailableNotice(_language, _selectedElevatedMode);
    }

    public void RefreshSnapshotNow()
    {
        if (IsDisposed) return;

        ReceiverStatusSnapshot snap = _hostService.GetStatusSnapshot();

        // Header status pill
        if (snap.IsClientConnected)
        {
            string devSuffix = !string.IsNullOrWhiteSpace(snap.ConnectedDeviceName) ? $" — {snap.ConnectedDeviceName}" : string.Empty;
            _headerStatusPill.Tone = PillTone.Success;
            _headerStatusPill.Text = UiStrings.ConnectionConnected(_language) + devSuffix;
        }
        else if (snap.IsRunning)
        {
            _headerStatusPill.Tone = PillTone.Warning;
            _headerStatusPill.Text = UiStrings.ConnectionWaiting(_language);
        }
        else
        {
            _headerStatusPill.Tone = PillTone.Danger;
            _headerStatusPill.Text = UiStrings.StateStopped(_language);
        }

        // General page
        _lblReceiverVal.Text = snap.IsRunning ? UiStrings.StateRunning(_language) : UiStrings.StateStopped(_language);
        _lblReceiverVal.ForeColor = snap.IsRunning ? _palette.PrimaryAccent : _palette.Danger;

        _lblConnectionVal.Text = !snap.IsRunning
            ? UiStrings.ConnectionInactive(_language)
            : snap.IsClientConnected
                ? UiStrings.ConnectionConnected(_language)
                : UiStrings.ConnectionWaiting(_language);
        _lblConnectionVal.ForeColor = snap.IsClientConnected
            ? _palette.PrimaryAccent
            : snap.IsRunning ? _palette.Warning : _palette.SecondaryText;

        _lblDeviceNameVal.Text = snap.IsClientConnected && !string.IsNullOrWhiteSpace(snap.ConnectedDeviceName)
            ? snap.ConnectedDeviceName : "—";
        _lblLocalIpVal.Text = snap.LocalIps.Count > 0 ? string.Join("  |  ", snap.LocalIps) : "—";
        _lblDeviceIpVal.Text = snap.IsClientConnected && !string.IsNullOrWhiteSpace(snap.ConnectedIp)
            ? snap.ConnectedIp : "—";
        _lblPortsVal.Text = $"TCP {snap.TcpPort}  |  UDP {snap.UdpDiscoveryPort}";
        _lblDurationVal.Text = snap.IsClientConnected && snap.ConnectedSinceUtc.HasValue
            ? FormatDuration(DateTimeOffset.UtcNow - snap.ConnectedSinceUtc.Value) : "—";

        _btnStart.Enabled = !_busy && !snap.IsRunning;
        _btnStop.Enabled = !_busy && snap.IsRunning;
        _btnDisconnect.Enabled = !_busy && snap.IsClientConnected;

        // Security page
        string tlsText = UiStrings.SecurityTlsActiveValue(_language, snap.SecurityFingerprintShort);
        _lblTlsVal.Text = tlsText;
        _lblTlsVal.ForeColor = _palette.PrimaryAccent;

        PairingStatusSnapshot p = snap.PairingStatus;
        bool isPendingApproval = p.State == PairingUiState.PendingLocalApproval;
        bool isPairingActive = p.State is PairingUiState.WaitingForClient or PairingUiState.PendingLocalApproval;
        _pendingPairingAlertBtn.Visible = isPendingApproval && _currentPage != ConfigPage.Security;

        bool hasActiveCode = isPairingActive && !string.IsNullOrEmpty(p.ActiveCode);
        _btnCancelPair.Visible = isPairingActive;
        _btnPairNew.Text = isPairingActive ? UiStrings.ButtonNewCode(_language) : UiStrings.ButtonPairNewDevice(_language);
        _lblPairCode.Visible = hasActiveCode;
        _lblPairCountdown.Visible = hasActiveCode;

        if (hasActiveCode)
        {
            _lblPairCode.Text = string.Join(" ", p.ActiveCode!.ToCharArray());
            _lblPairCountdown.Text = UiStrings.PairingCountdown(_language, p.RemainingSeconds, p.AttemptsRemaining);
            _pairHintPanel.Visible = false;
        }
        else
        {
            _pairHintPanel.Visible = true;
            _pairHintPanel.IsWarning = p.State == PairingUiState.Expired || p.AttemptsRemaining <= 0 && p.State == PairingUiState.Cancelled;
            _pairHintPanel.IconKind = _pairHintPanel.IsWarning ? VectorIconKind.Warning : VectorIconKind.Info;
            _pairHintPanel.Message = p.State switch
            {
                PairingUiState.Committed => UiStrings.PairingCommittedMsg(_language, p.PendingDeviceName ?? "Android"),
                PairingUiState.Expired => UiStrings.PairingExpiredMsg(_language),
                PairingUiState.Cancelled when !string.IsNullOrWhiteSpace(p.StatusMessage) => p.StatusMessage!,
                _ => UiStrings.PairingHintInactive(_language)
            };
        }

        _approvalBox.Visible = isPendingApproval;
        if (isPendingApproval)
        {
            _lblApprovalPrompt.Text = UiStrings.PairingApprovalPrompt(_language, p.PendingDeviceName ?? "Android");
        }

        RefreshAuthorizedDevicesList(snap.AuthorizedDevices);

        // Permissions page (real runtime states only)
        ElevatedControlSnapshot elev = snap.ElevatedControl;
        InputRecoveryDiagnosticSnapshot rec = snap.InputRecovery;

        if (elev.IsAuthorized && elev.CurrentBackend == ActiveInputBackend.ElevatedBroker)
        {
            bool expiringSoon = elev.RemainingSeconds is > 0 and <= 120;
            _elevatedStatePill.Tone = expiringSoon ? PillTone.Warning : PillTone.Success;
            _elevatedStatePill.Text = expiringSoon
                ? UiStrings.ElevatedStatePillExpiring(_language)
                : UiStrings.ElevatedStatePillActive(_language);
            _lblElevatedStatusVal.Text = UiStrings.ElevatedStatusActive(_language);
            _lblElevatedStatusVal.ForeColor = _palette.PrimaryAccent;
            _lblElevatedRemainingVal.Text = FormatDuration(TimeSpan.FromSeconds(Math.Max(0, elev.RemainingSeconds)));
            _btnDeactivateElevated.Kind = FluentButtonKind.Danger;
            _btnDeactivateElevated.Enabled = true;
        }
        else if (rec.PendingMouseReleases > 0 || rec.PendingKeyReleases > 0)
        {
            _elevatedStatePill.Tone = PillTone.Warning;
            _elevatedStatePill.Text = UiStrings.ElevatedStatePillRecovering(_language);
            _lblElevatedStatusVal.Text = UiStrings.ElevatedStatusDisabled(_language);
            _lblElevatedStatusVal.ForeColor = _palette.Warning;
            _lblElevatedRemainingVal.Text = "—";
            _btnDeactivateElevated.Kind = FluentButtonKind.OutlineNeutral;
            _btnDeactivateElevated.Enabled = false;
        }
        else
        {
            _elevatedStatePill.Tone = elev.IsProtectedInstallReady ? PillTone.Neutral : PillTone.Warning;
            _elevatedStatePill.Text = elev.IsProtectedInstallReady
                ? UiStrings.ElevatedStatePillDisabled(_language)
                : UiStrings.ElevatedStatePillRestricted(_language);
            _lblElevatedStatusVal.Text = UiStrings.ElevatedStatusDisabled(_language);
            _lblElevatedStatusVal.ForeColor = _palette.SecondaryText;
            _lblElevatedRemainingVal.Text = "—";
            _btnDeactivateElevated.Kind = FluentButtonKind.OutlineNeutral;
            _btnDeactivateElevated.Enabled = false;
        }

        string backendText = elev.CurrentBackend == ActiveInputBackend.ElevatedBroker
            ? UiStrings.ElevatedBackendBroker(_language)
            : UiStrings.ElevatedBackendStandard(_language);
        _lblElevatedBackendVal.Text = backendText;
        _lblElevatedBackendVal.ForeColor = elev.CurrentBackend == ActiveInputBackend.ElevatedBroker
            ? _palette.Warning : _palette.PrimaryAccent;

        // Diagnostics page
        _lblDiagTcpVal.Text = snap.IsRunning ? $"{UiStrings.StateRunning(_language)} (:{snap.TcpPort})" : UiStrings.StateStopped(_language);
        _lblDiagUdpVal.Text = snap.IsRunning ? $"{UiStrings.StateRunning(_language)} (:{snap.UdpDiscoveryPort})" : UiStrings.StateStopped(_language);
        _lblDiagTlsVal.Text = tlsText;
        _lblDiagBackendVal.Text = backendText;
        _lblDiagRecoveryVal.Text = UiStrings.DiagRecoveryValue(_language, rec.PendingMouseReleases, rec.PendingKeyReleases, rec.TotalRecoveredReleases);
        RefreshEsp32MovementUi();

        if (_hostService.Logs.TryGetTextIfChanged(_lastRenderedLogVersion, out long newLogVersion, out string logText))
        {
            _lastRenderedLogVersion = newLogVersion;
            _logBox.Text = logText;
            _logBox.SelectionStart = _logBox.TextLength;
            _logBox.ScrollToCaret();
        }

        // Footer
        string connShort = snap.IsClientConnected
            ? (string.IsNullOrWhiteSpace(snap.ConnectedDeviceName)
                ? UiStrings.ConnectionConnected(_language)
                : $"{UiStrings.ConnectionConnected(_language)} ({snap.ConnectedDeviceName})")
            : snap.IsRunning
                ? UiStrings.ConnectionWaiting(_language)
                : UiStrings.StateStopped(_language);
        string ipShort = snap.LocalIps.Count > 0 ? snap.LocalIps[0] : "—";
        _footerStatusLabel.Text = $"{connShort}   •   {ipShort}   •   {backendText}";
    }

    private void OnDrawAuthorizedDeviceItem(object? sender, DrawItemEventArgs e)
    {
        if (e.Index < 0 || e.Index >= _lstAuthorizedDevices.Items.Count) return;
        bool selected = (e.State & DrawItemState.Selected) == DrawItemState.Selected;

        using (var bg = new SolidBrush(_palette.LogBackground))
        {
            e.Graphics.FillRectangle(bg, e.Bounds);
        }

        RectangleF rowRect = new(e.Bounds.X + 4, e.Bounds.Y + 2, e.Bounds.Width - 9, e.Bounds.Height - 5);
        using GraphicsPath path = FluentDrawing.CreateRoundedRectPath(rowRect, 7f);
        Color rowFill = selected ? _palette.NavSelectedBackground : _palette.CardBackground;
        Color rowBorder = selected ? _palette.PrimaryAccent : _palette.SubtleBorder;
        using (var fill = new SolidBrush(rowFill)) e.Graphics.FillPath(fill, path);
        using (var pen = new Pen(rowBorder, 1f)) e.Graphics.DrawPath(pen, path);

        string text = _lstAuthorizedDevices.Items[e.Index]?.ToString() ?? string.Empty;
        Rectangle textRect = new(e.Bounds.X + 12, e.Bounds.Y + 2, Math.Max(10, e.Bounds.Width - 24), e.Bounds.Height - 4);
        Color fg = selected ? _palette.PrimaryText : _palette.SecondaryText;
        TextRenderer.DrawText(e.Graphics, text, _lstAuthorizedDevices.Font, textRect, fg, TextFormatFlags.VerticalCenter | TextFormatFlags.Left | TextFormatFlags.EndEllipsis);
    }

    private void RefreshAuthorizedDevicesList(IReadOnlyList<AuthorizedDeviceRecord> devices)
    {
        string sig = string.Join(";", devices.Select(d => $"{d.DeviceId}:{d.DeviceName}:{d.LastConnectedUtc.ToUnixTimeSeconds()}"));
        if (sig == _lastDeviceListSignature) return;
        _lastDeviceListSignature = sig;

        string? selectedId = _lstAuthorizedDevices.SelectedIndex >= 0 && _lstAuthorizedDevices.SelectedIndex < _renderedDevices.Count
            ? _renderedDevices[_lstAuthorizedDevices.SelectedIndex].DeviceId
            : null;

        _renderedDevices = devices.ToList();
        _lstAuthorizedDevices.BeginUpdate();
        _lstAuthorizedDevices.Items.Clear();
        if (_renderedDevices.Count == 0)
        {
            _lstAuthorizedDevices.Items.Add(UiStrings.NoAuthorizedDevices(_language));
        }
        else
        {
            foreach (AuthorizedDeviceRecord d in _renderedDevices)
            {
                string shortId = d.DeviceId.Length > 8 ? d.DeviceId[..8] : d.DeviceId;
                _lstAuthorizedDevices.Items.Add($"{d.DeviceName}  [{shortId}]");
            }
            if (selectedId is not null)
            {
                int idx = _renderedDevices.FindIndex(d => d.DeviceId == selectedId);
                if (idx >= 0) _lstAuthorizedDevices.SelectedIndex = idx;
            }
        }
        _lstAuthorizedDevices.EndUpdate();
        UpdateRevokeButtonState();
    }

    private void UpdateRevokeButtonState()
    {
        _btnRevokeDevice.Enabled = _renderedDevices.Count > 0 &&
            _lstAuthorizedDevices.SelectedIndex >= 0 &&
            _lstAuthorizedDevices.SelectedIndex < _renderedDevices.Count;
    }

    private void OnRevokeSelectedDevice()
    {
        int idx = _lstAuthorizedDevices.SelectedIndex;
        if (idx < 0 || idx >= _renderedDevices.Count) return;
        AuthorizedDeviceRecord target = _renderedDevices[idx];

        DialogResult confirm = MessageBox.Show(
            this,
            UiStrings.RevokeConfirmBody(_language, target.DeviceName),
            UiStrings.RevokeConfirmTitle(_language),
            MessageBoxButtons.YesNo,
            MessageBoxIcon.Warning,
            MessageBoxDefaultButton.Button2);

        if (confirm == DialogResult.Yes)
        {
            _hostService.RevokeAuthorizedDevice(target.DeviceId);
            _lastDeviceListSignature = string.Empty;
            RefreshSnapshotNow();
        }
    }

    private async Task RunActionAsync(Func<Task> action)
    {
        if (_busy) return;
        _busy = true;
        RefreshSnapshotNow();
        try { await action(); }
        finally { _busy = false; RefreshSnapshotNow(); }
    }

    private static string FormatDuration(TimeSpan elapsed)
    {
        if (elapsed < TimeSpan.Zero) elapsed = TimeSpan.Zero;
        return elapsed.TotalHours >= 1
            ? $"{(int)elapsed.TotalHours:D2}:{elapsed.Minutes:D2}:{elapsed.Seconds:D2}"
            : $"{elapsed.Minutes:D2}:{elapsed.Seconds:D2}";
    }

    // ==================== DPI-SAFE WINDOW BOUNDS & RECOVERY ====================
    public static bool IsWindowRectVisibleOnAnyScreen(Rectangle rect)
    {
        foreach (Screen scr in Screen.AllScreens)
        {
            Rectangle intersection = Rectangle.Intersect(scr.WorkingArea, rect);
            if (intersection.Width >= 120 && intersection.Height >= 80) return true;
        }
        return false;
    }

    private void ApplySavedOrAdaptiveWindowBounds(ReceiverUiPreferences prefs)
    {
        Rectangle workArea = Screen.PrimaryScreen?.WorkingArea ?? new Rectangle(0, 0, 1280, 720);
        int defaultW = Math.Min(920, Math.Max(640, workArea.Width - 60));
        int defaultH = Math.Min(640, Math.Max(460, workArea.Height - 60));

        int w = prefs.WindowWidth.HasValue ? Math.Clamp(prefs.WindowWidth.Value, 640, workArea.Width) : defaultW;
        int h = prefs.WindowHeight.HasValue ? Math.Clamp(prefs.WindowHeight.Value, 460, workArea.Height) : defaultH;
        ClientSize = new Size(w, h);

        if (prefs.WindowX.HasValue && prefs.WindowY.HasValue)
        {
            var candidate = new Rectangle(prefs.WindowX.Value, prefs.WindowY.Value, w, h);
            if (IsWindowRectVisibleOnAnyScreen(candidate))
            {
                StartPosition = FormStartPosition.Manual;
                Location = new Point(prefs.WindowX.Value, prefs.WindowY.Value);
                return;
            }
        }
        StartPosition = FormStartPosition.CenterScreen;
    }

    private void SaveCurrentWindowBounds()
    {
        if (_isInitializing || WindowState != FormWindowState.Normal) return;
        var rect = new Rectangle(Location, ClientSize);
        if (!IsWindowRectVisibleOnAnyScreen(rect)) return;
        _hostService.UpdateUiPreferences(p => p with
        {
            WindowWidth = ClientSize.Width,
            WindowHeight = ClientSize.Height,
            WindowX = Location.X,
            WindowY = Location.Y
        });
    }

    protected override void OnResizeEnd(EventArgs e)
    {
        base.OnResizeEnd(e);
        SaveCurrentWindowBounds();
    }

    protected override void OnSizeChanged(EventArgs e)
    {
        base.OnSizeChanged(e);
        if (!_isInitializing)
        {
            UpdateResponsiveWrapping();
            if (_pages.TryGetValue(_currentPage, out var active))
            {
                active.SyncCardWidths();
            }
        }
    }

    // ==================== MOUSE WHEEL & KEYBOARD SCROLLING ====================
    public bool PreFilterMessage(ref Message m)
    {
        if (m.Msg != WmMouseWheel || !Visible || IsDisposed) return false;
        Control? target = Control.FromHandle(m.HWnd);
        if (target is null || !ReferenceEquals(target.FindForm(), this)) return false;
        if (target is TextBox or ListBox or ComboBox) return false;

        int wheelDelta = (short)((m.WParam.ToInt64() >> 16) & 0xFFFF);
        if (wheelDelta != 0 && _pages.TryGetValue(_currentPage, out var page))
        {
            page.ScrollByWheelDelta(wheelDelta);
            return true;
        }
        return false;
    }

    protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
    {
        if (ActiveControl is not (TextBox or ListBox or ComboBox) &&
            _pages.TryGetValue(_currentPage, out var page))
        {
            switch (keyData)
            {
                case Keys.Down: page.ScrollByPixels(48); return true;
                case Keys.Up: page.ScrollByPixels(-48); return true;
                case Keys.PageDown: page.ScrollByPixels(Math.Max(120, page.ClientSize.Height - 48)); return true;
                case Keys.PageUp: page.ScrollByPixels(-Math.Max(120, page.ClientSize.Height - 48)); return true;
            }
        }
        return base.ProcessCmdKey(ref msg, keyData);
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        SaveCurrentWindowBounds();
        if (!_allowRealClose && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            return;
        }
        base.OnFormClosing(e);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _hostService.Esp32MovementBackend.StatusChanged -= OnEsp32MovementStatusChanged;
            _esp32ProbeCts?.Cancel();
            _esp32ProbeCts?.Dispose();
            _esp32ProbeCts = null;
            Application.RemoveMessageFilter(this);
            SystemEvents.UserPreferenceChanged -= OnSystemUserPreferenceChanged;
            _refreshTimer.Stop();
            _refreshTimer.Dispose();
        }
        base.Dispose(disposing);
    }
}

/// <summary>
/// Independent vertically scrollable page container with card width synchronization.
/// Preserves Phase D.2.4 initialization safeguards (no early OnLayout NRE, no GrowAndShrink width collapse).
/// </summary>
public sealed class ScrollablePagePanel : Panel
{
    private readonly FlowLayoutPanel _stack;

    public ScrollablePagePanel()
    {
        SuspendLayout();
        DoubleBuffered = true;
        AutoScroll = true;
        AutoScrollMargin = new Size(0, 22);
        HorizontalScroll.Enabled = false;
        HorizontalScroll.Visible = false;

        _stack = new FlowLayoutPanel
        {
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            Location = new Point(0, 0),
            Margin = new Padding(0),
            Padding = new Padding(0)
        };
        Controls.Add(_stack);
        ResumeLayout(true);
        SyncCardWidths();
    }

    public void ApplyTheme(ThemePalette palette)
    {
        BackColor = palette.AppBackground;
        _stack.BackColor = palette.AppBackground;
    }

    public void AddCard(Control card)
    {
        _stack.Controls.Add(card);
        SyncCardWidths();
    }

    public void ScrollByWheelDelta(int wheelDelta)
    {
        int pixels = -(wheelDelta / 120) * 64;
        if (pixels == 0) pixels = wheelDelta > 0 ? -48 : 48;
        ScrollByPixels(pixels);
    }

    public void ScrollByPixels(int deltaY)
    {
        int currentY = -AutoScrollPosition.Y;
        int maxY = Math.Max(0, DisplayRectangle.Height - ClientSize.Height);
        int nextY = Math.Clamp(currentY + deltaY, 0, maxY);
        AutoScrollPosition = new Point(0, nextY);
    }

    public void SyncCardWidths()
    {
        if (_stack is null) return;
        int scrollbarReserve = VerticalScroll.Visible ? SystemInformation.VerticalScrollBarWidth + 4 : 6;
        int targetW = Math.Max(260, ClientSize.Width - Padding.Horizontal - scrollbarReserve);
        _stack.Location = new Point(Padding.Left, Padding.Top + AutoScrollPosition.Y);
        _stack.MaximumSize = new Size(targetW, 0);
        foreach (Control c in _stack.Controls)
        {
            if (c.MinimumSize.Width != targetW || c.MaximumSize.Width != targetW)
            {
                c.MinimumSize = new Size(targetW, 0);
                c.MaximumSize = new Size(targetW, 0);
            }
        }
    }

    protected override void OnLayout(LayoutEventArgs levent)
    {
        base.OnLayout(levent);
        SyncCardWidths();
    }

    protected override void OnSizeChanged(EventArgs e)
    {
        base.OnSizeChanged(e);
        SyncCardWidths();
    }
}
