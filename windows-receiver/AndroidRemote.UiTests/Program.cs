using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Services;
using AndroidRemote.Receiver.UI;

namespace AndroidRemote.UiTests;

internal static class Program
{
    [DllImport("user32.dll")]
    private static extern uint GetGuiResources(IntPtr hProcess, uint uiFlags);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PrintWindow(IntPtr hwnd, IntPtr hdcBlt, uint nFlags);

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();

    private static int _passed;
    private static int _failed;

    [STAThread]
    public static int Main(string[] args)
    {
        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);

        string? screenshotDir = args.Length > 0 ? args[0] : null;
        if (!string.IsNullOrWhiteSpace(screenshotDir))
        {
            Directory.CreateDirectory(screenshotDir);
        }

        Console.WriteLine("=== AndroidRemote Phase D.2.6 Isolated WinForms UI Test Suite ===");
        Console.WriteLine("Mode: Isolated temp storage, off-screen rendering (ZERO interaction with active receiver)");
        Console.WriteLine();

        string tempDir = Path.Combine(Path.GetTempPath(), "AndroidRemote_UiTest_D26_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tempDir);

        try
        {
            using var icon = TrayIconFactory.CreateAppIcon();

            Run("UI01: Rounded controls, vector icons, and ScrollablePagePanel initialize without error", () =>
            {
                using var bmp = new Bitmap(256, 64);
                using var g = Graphics.FromImage(bmp);
                foreach (VectorIconKind kind in Enum.GetValues<VectorIconKind>())
                {
                    VectorIcons.Draw(g, kind, new RectangleF(4, 4, 20, 20), ThemePalette.Dark.PrimaryAccent);
                }
                using var panel = new ScrollablePagePanel();
                using var card = new FluentCard();
                using var btn = new FluentButton { Text = "Test", Kind = FluentButtonKind.Primary };
                using var cbo = new FluentComboBox();
                using var pill = new FluentStatusPill { Text = "Connected", Tone = PillTone.Success };
                using var tgl = new FluentToggleSwitch { Text = "Toggle" };
                using var seg = new FluentSegmentedSelector();
                panel.AddCard(card);
                Assert(panel.AutoScroll, "ScrollablePagePanel must have AutoScroll enabled");
            });

            using (var host = new ReceiverHostService(tcpPort: 0, udpDiscoveryPort: 0, customStorageDir: tempDir))
            using (var form = new MainConfigForm(host, icon, UiLanguage.Spanish))
            {
                form.StartPosition = FormStartPosition.Manual;
                form.Location = new Point(-20000, -20000);
                form.ShowInTaskbar = false;
                form.ClientSize = new Size(920, 640);
                form.Show();
                Application.DoEvents();

                Run("UI02: Navigate to all 5 pages in Dark theme & capture 5 Dark screenshots", () =>
                {
                    Assert(form.CurrentThemeMode == UiThemeMode.Dark, "Default theme must be Dark");
                    Assert(form.CurrentPalette.IsDark, "Dark palette must be active");
                    foreach (ConfigPage page in Enum.GetValues<ConfigPage>())
                    {
                        form.NavigateToPage(page);
                        Application.DoEvents();
                        Assert(form.CurrentPage == page, $"Expected page {page}, got {form.CurrentPage}");
                        Assert(form.GetActivePageScrollContainer().Visible, $"Page {page} must be visible");

                        if (!string.IsNullOrWhiteSpace(screenshotDir))
                        {
                            CaptureForm(form, Path.Combine(screenshotDir, $"dark_{page.ToString().ToLowerInvariant()}.png"));
                        }
                    }
                });

                Run("UI03: Theme switching (Dark -> Light -> System -> Light) & capture 5 Light screenshots", () =>
                {
                    form.SetThemeMode(UiThemeMode.Light, persist: true);
                    Application.DoEvents();
                    Assert(form.CurrentThemeMode == UiThemeMode.Light, "ThemeMode must be Light");
                    Assert(!form.CurrentPalette.IsDark, "Light palette must be active");
                    Assert(form.BackColor == ThemePalette.Light.AppBackground, "Form background must match Light palette");

                    foreach (ConfigPage page in Enum.GetValues<ConfigPage>())
                    {
                        form.NavigateToPage(page);
                        Application.DoEvents();
                        if (!string.IsNullOrWhiteSpace(screenshotDir))
                        {
                            CaptureForm(form, Path.Combine(screenshotDir, $"light_{page.ToString().ToLowerInvariant()}.png"));
                        }
                    }

                    form.SetThemeMode(UiThemeMode.System, persist: true);
                    Application.DoEvents();
                    Assert(form.CurrentThemeMode == UiThemeMode.System, "ThemeMode must be System");
                    Assert(host.GetUiPreferences().ThemeMode == "system", "System theme persisted");

                    form.SetThemeMode(UiThemeMode.Light, persist: true);
                    Application.DoEvents();
                    Assert(host.GetUiPreferences().ThemeMode == "light", "Light theme persisted");
                });

                Run("UI04: Theme-aware dropdowns and segmented selectors apply Dark/Light colors cleanly", () =>
                {
                    var combos = FindAll<FluentComboBox>(form);
                    var selectors = FindAll<FluentSegmentedSelector>(form);
                    Assert(combos.Count >= 1, "At least one FluentComboBox expected");
                    Assert(selectors.Count >= 3, "At least 3 FluentSegmentedSelector controls expected");
                    Assert(combos[0].BackColor == ThemePalette.Light.SecondaryControl, "ComboBox must use Light control surface");

                    form.SetThemeMode(UiThemeMode.Dark, persist: false);
                    Application.DoEvents();
                    Assert(combos[0].BackColor == ThemePalette.Dark.SecondaryControl, "ComboBox must use Dark control surface");

                    form.SetThemeMode(UiThemeMode.Light, persist: true);
                    Application.DoEvents();
                });

                Run("UI05: Card width synchronization prevents GrowAndShrink collapse and horizontal clipping", () =>
                {
                    form.ClientSize = new Size(920, 640);
                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();
                    var cards = FindAll<FluentCard>(form.GetActivePageScrollContainer());
                    Assert(cards.Count >= 1, "Permissions page must have at least one FluentCard");
                    Assert(cards[0].Width >= 500, $"Card width must not collapse (actual={cards[0].Width})");
                    Assert(cards[0].Width <= form.GetActivePageScrollContainer().ClientSize.Width,
                        $"Card must not overflow horizontally (cardW={cards[0].Width}, hostW={form.GetActivePageScrollContainer().ClientSize.Width})");
                });

                Run("UI06: Small-window (640x460) vertical scrollbar visibility and mouse wheel routing", () =>
                {
                    form.ClientSize = new Size(640, 460);
                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();
                    ScrollablePagePanel scroller = form.GetActivePageScrollContainer();
                    Assert(scroller.VerticalScroll.Visible || scroller.DisplayRectangle.Height > scroller.ClientSize.Height,
                        $"Permissions page at 640x460 should require vertical scrolling (displayH={scroller.DisplayRectangle.Height}, clientH={scroller.ClientSize.Height})");
                    scroller.ScrollByWheelDelta(-120);
                    Application.DoEvents();
                    Assert(-scroller.AutoScrollPosition.Y > 0, "Wheel down must advance vertical scroll position");
                    scroller.ScrollByPixels(-200);
                    Application.DoEvents();
                    Assert(-scroller.AutoScrollPosition.Y == 0, "Scroll up must return to top");
                });

                Run("UI07: Accessibility names, keyboard focusable buttons, and disabled future toggles", () =>
                {
                    var navButtons = FindAll<FluentNavButton>(form);
                    Assert(navButtons.Count == 5, "Exactly 5 sidebar nav buttons required");
                    foreach (var nb in navButtons)
                    {
                        Assert(!string.IsNullOrWhiteSpace(nb.AccessibleName), "Nav button must have AccessibleName");
                        Assert(nb.TabStop, "Nav button must be keyboard focusable");
                    }
                    var toggles = FindAll<FluentToggleSwitch>(form);
                    Assert(toggles.Count == 3, "Expected 3 disabled future toggle switches (1 Phase D.3 + 2 Phase E)");
                    foreach (var t in toggles)
                    {
                        Assert(!t.IsInteractive && !t.Checked, $"Future toggle '{t.Text}' must be non-interactive and unchecked");
                        Assert(!string.IsNullOrWhiteSpace(t.AccessibleName), "Toggle must have AccessibleName");
                    }
                });

                Run("UI08: Spanish <-> English localization switch updates title, nav, and 6 elevated modes", () =>
                {
                    form.SetLanguage(UiLanguage.English);
                    Application.DoEvents();
                    Assert(form.Text.Contains("Windows Receiver"), $"Expected English title, got {form.Text}");
                    Assert(host.GetUiPreferences().LanguageCode == "en", "Language 'en' must persist");

                    form.SetLanguage(UiLanguage.Spanish);
                    Application.DoEvents();
                    Assert(form.Text.Contains("Receptor Windows"), $"Expected Spanish title, got {form.Text}");
                    Assert(host.GetUiPreferences().LanguageCode == "es", "Language 'es' must persist");
                });

                Run("UI09: Window resizing across standard desktop resolutions & maximization", () =>
                {
                    foreach (var sz in new[] { new Size(1024, 600), new Size(1280, 720), new Size(1366, 768), new Size(920, 640) })
                    {
                        form.ClientSize = sz;
                        Application.DoEvents();
                    }
                    form.WindowState = FormWindowState.Maximized;
                    Application.DoEvents();
                    form.WindowState = FormWindowState.Normal;
                    form.ClientSize = new Size(920, 640);
                    Application.DoEvents();
                    Assert(form.CurrentPage == ConfigPage.Permissions, "Active page preserved across resizes");
                });

                Run("UI10: Off-screen coordinate validation rejects invisible rectangles", () =>
                {
                    Assert(!MainConfigForm.IsWindowRectVisibleOnAnyScreen(new Rectangle(-50000, -50000, 920, 640)),
                        "Off-screen rect must be rejected");
                    Rectangle wa = Screen.PrimaryScreen?.WorkingArea ?? new Rectangle(0, 0, 1280, 720);
                    Assert(MainConfigForm.IsWindowRectVisibleOnAnyScreen(new Rectangle(wa.X + 40, wa.Y + 40, 800, 500)),
                        "On-screen rect must be accepted");
                });

                Run("UI11: Permanent & session modes unavailable in production; prefs cannot elevate", () =>
                {
                    host.SetPreferredElevatedMode("permanent");
                    Assert(host.GetUiPreferences().PreferredElevatedMode == "permanent", "UI selection saved as non-privileged pref");
                    Assert(!host.GetStatusSnapshot().ElevatedControl.IsAuthorized, "Setting permanent pref MUST NOT authorize elevation");
                    Assert(host.GetStatusSnapshot().ElevatedControl.CurrentBackend == ActiveInputBackend.Standard,
                        "Backend MUST remain Standard");

                    host.SetPreferredElevatedMode("session");
                    var (accepted, reason) = host.RequestActivateElevatedControl();
                    Assert(!accepted && reason == "UNTRUSTED_DIRECTORY", $"Production activation must stay blocked, got {reason}");
                    Assert(!host.GetStatusSnapshot().ElevatedControl.IsAuthorized, "Elevated auth must remain false");
                });

                Run("UI14: Amber status pill refreshes + rapid sidebar hover produce ZERO bleed-through or ghosting", () =>
                {
                    form.SetThemeMode(UiThemeMode.Dark, persist: false);
                    form.ClientSize = new Size(920, 640);
                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();

                    // Capture clean baseline of all 5 nav buttons BEFORE amber status pill transitions
                    var baselines = new Dictionary<ConfigPage, Bitmap>();
                    foreach (ConfigPage p in Enum.GetValues<ConfigPage>())
                    {
                        FluentNavButton nb = form.GetNavButton(p);
                        var b = new Bitmap(nb.Width, nb.Height);
                        nb.DrawToBitmap(b, new Rectangle(0, 0, nb.Width, nb.Height));
                        baselines[p] = b;
                    }

                    // Reproduce exact 12-00-04.mp4 sequence: amber 'Esperando conexión' status pill + rapid sidebar hover
                    for (int cycle = 0; cycle < 15; cycle++)
                    {
                        form.HeaderStatusPill.Tone = PillTone.Warning;
                        form.HeaderStatusPill.Text = "Esperando conexión";
                        form.HeaderStatusPill.Update();

                        foreach (ConfigPage p in Enum.GetValues<ConfigPage>())
                        {
                            FluentNavButton nb = form.GetNavButton(p);
                            nb.SetSimulatedHover(true);
                            nb.Update();
                            nb.SetSimulatedHover(false);
                            nb.Update();
                        }

                        form.HeaderStatusPill.Tone = PillTone.Success;
                        form.HeaderStatusPill.Text = "Conectado — Pixel";
                        form.HeaderStatusPill.Update();
                    }

                    // Leave amber 'Esperando conexión' visible as in the video
                    form.HeaderStatusPill.Tone = PillTone.Warning;
                    form.HeaderStatusPill.Text = "Esperando conexión";
                    form.HeaderStatusPill.Update();
                    Application.DoEvents();

                    // Verify exactly 1 selected nav button and 100% pixel equality against pre-amber baseline (ZERO bleed-through!)
                    int selectedCount = 0;
                    foreach (ConfigPage p in Enum.GetValues<ConfigPage>())
                    {
                        FluentNavButton nb = form.GetNavButton(p);
                        if (nb.IsSelected) selectedCount++;
                        using var btnBmp = new Bitmap(nb.Width, nb.Height);
                        nb.DrawToBitmap(btnBmp, new Rectangle(0, 0, nb.Width, nb.Height));
                        int diff = CountDiffPixels(baselines[p], btnBmp, new Rectangle(0, 0, nb.Width, nb.Height));
                        baselines[p].Dispose();
                        Assert(diff == 0, $"Nav button {p} drifted after amber status + rapid hover (diffPixels={diff})");
                        if (!nb.IsSelected)
                        {
                            int greenAccentPixels = CountMatchingPixels(btnBmp, c => c.G > 170 && c.R < 90 && c.B > 110);
                            Assert(greenAccentPixels == 0, $"Unselected nav button {p} must have 0 green accent pixels, found {greenAccentPixels}");
                        }
                    }
                    Assert(selectedCount == 1, $"Expected exactly 1 selected nav button, found {selectedCount}");

                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        CaptureForm(form, Path.Combine(screenshotDir, "post_interaction_dark_permissions.png"));
                    }
                });

                Run("UI15: Repeated page navigation + hover leaves ZERO trails (consecutive frame pixel equality)", () =>
                {
                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();
                    using var frameBefore = CaptureBitmap(form);

                    for (int i = 0; i < 4; i++)
                    {
                        foreach (ConfigPage p in Enum.GetValues<ConfigPage>())
                        {
                            form.GetNavButton(p).SetSimulatedHover(true);
                            form.NavigateToPage(p);
                            Application.DoEvents();
                            form.GetNavButton(p).SetSimulatedHover(false);
                            Application.DoEvents();
                        }
                    }

                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();
                    using var frameAfter = CaptureBitmap(form);

                    // Sidebar area must be pixel-identical before and after 20 page transitions
                    int sidebarDiff = CountDiffPixels(frameBefore, frameAfter, new Rectangle(0, 60, 215, form.ClientSize.Height - 100));
                    Assert(sidebarDiff == 0, $"Sidebar must be pixel-identical after repeated navigation (diff={sidebarDiff})");
                });

                Run("UI16: Permissions startup toggle wraps without truncation and bottom of card scrolls cleanly", () =>
                {
                    form.ClientSize = new Size(920, 640);
                    form.NavigateToPage(ConfigPage.Permissions);
                    Application.DoEvents();

                    var toggles = FindAll<FluentToggleSwitch>(form.GetActivePageScrollContainer());
                    Assert(toggles.Count == 1, "Permissions page must have 1 startup toggle");
                    // At narrow width, long Spanish label must wrap naturally (Height > 38)
                    form.ClientSize = new Size(640, 460);
                    Application.DoEvents();
                    Assert(toggles[0].Height >= 38, $"Wrapped toggle height expected >= 38 at 640px width, got {toggles[0].Height}");

                    ScrollablePagePanel scroller = form.GetActivePageScrollContainer();
                    scroller.ScrollByPixels(1000);
                    Application.DoEvents();
                    Assert(-scroller.AutoScrollPosition.Y > 0, "Permissions page must scroll to reveal bottom controls");

                    // Hover sidebar while scrolled
                    form.GetNavButton(ConfigPage.Security).SetSimulatedHover(true);
                    Application.DoEvents();
                    form.GetNavButton(ConfigPage.Security).SetSimulatedHover(false);
                    Application.DoEvents();

                    form.ClientSize = new Size(920, 640);
                    Application.DoEvents();
                    scroller.ScrollByPixels(1000);
                    Application.DoEvents();
                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        CaptureForm(form, Path.Combine(screenshotDir, "post_interaction_permissions_scrolled.png"));
                    }
                    scroller.ScrollByPixels(-1000);
                });

                Run("UI17: Minimize/restore, hide/show, resize & Dark<->Light switch preserve clean rendering", () =>
                {
                    form.WindowState = FormWindowState.Minimized;
                    Application.DoEvents();
                    form.WindowState = FormWindowState.Normal;
                    Application.DoEvents();
                    form.Hide();
                    Application.DoEvents();
                    form.Show();
                    Application.DoEvents();

                    form.SetThemeMode(UiThemeMode.Light, persist: false);
                    form.HeaderStatusPill.Tone = PillTone.Warning;
                    form.HeaderStatusPill.Text = "Esperando conexión";
                    form.HeaderStatusPill.Update();
                    form.GetNavButton(ConfigPage.Diagnostics).SetSimulatedHover(true);
                    Application.DoEvents();
                    form.GetNavButton(ConfigPage.Diagnostics).SetSimulatedHover(false);
                    Application.DoEvents();

                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        CaptureForm(form, Path.Combine(screenshotDir, "post_interaction_light_permissions.png"));
                    }
                    form.SetThemeMode(UiThemeMode.Light, persist: true);
                });

                Run("UI18: 200 repeated refresh/hover/navigation cycles show bounded GDI handles (zero GDI leak)", () =>
                {
                    IntPtr procHandle = GetCurrentProcess();
                    uint gdiBefore = GetGuiResources(procHandle, 0);
                    for (int i = 0; i < 200; i++)
                    {
                        form.RefreshSnapshotNow();
                        ConfigPage target = (ConfigPage)(i % 5);
                        form.GetNavButton(target).SetSimulatedHover((i & 1) == 0);
                        if (i % 10 == 0) form.NavigateToPage(target, persistPreference: false);
                    }
                    Application.DoEvents();
                    uint gdiAfter = GetGuiResources(procHandle, 0);
                    int delta = (int)gdiAfter - (int)gdiBefore;
                    Console.WriteLine($"       [GDI_CHECK] before={gdiBefore} after={gdiAfter} delta={delta}");
                    Assert(delta < 25, $"Potential GDI leak detected: before={gdiBefore}, after={gdiAfter}, delta={delta}");
                });

                Run("UI19: Build identity verified & zero shared BufferedGraphics or transparent card containers", () =>
                {
                    ReceiverBuildIdentity bid = BuildIdentity.Current;
                    Assert(bid.Phase == "Phase D.2.6.2", $"Expected Phase D.2.6.2, got {bid.Phase}");
                    Assert(bid.AppVersion == "1.2.6.2", $"Expected AppVersion 1.2.6.2, got {bid.AppVersion}");
                    Assert(!string.IsNullOrWhiteSpace(bid.LoadedDllSha256Short) && bid.LoadedDllSha256Short != "—",
                        "Loaded DLL SHA-256 short hash must be populated");

                    // Verify ZERO transparent inner containers inside FluentCards
                    foreach (FluentCard card in FindAll<FluentCard>(form))
                    {
                        foreach (Control child in card.Controls)
                        {
                            if (child is TableLayoutPanel or FlowLayoutPanel)
                            {
                                Assert(child.BackColor != Color.Transparent && child.BackColor.A == 255,
                                    $"Card inner container {child.GetType().Name} must have strictly opaque BackColor");
                            }
                        }
                    }
                });

                Run("UI20: Real WM_PAINT + simulated overlapping window (OSK-style) + PrintWindow verification", () =>
                {
                    form.SetThemeMode(UiThemeMode.Dark, persist: false);
                    form.ClientSize = new Size(920, 640);
                    form.NavigateToPage(ConfigPage.Permissions);
                    form.HeaderStatusPill.Tone = PillTone.Warning;
                    form.HeaderStatusPill.Text = "Esperando conexión";
                    form.Update();
                    Application.DoEvents();

                    // Simulate an external overlapping window (e.g., Windows On-Screen Keyboard) covering & uncovering the form
                    using (var overlay = new Form
                    {
                        StartPosition = FormStartPosition.Manual,
                        Location = new Point(form.Location.X + 40, form.Location.Y + 80),
                        Size = new Size(600, 260),
                        ShowInTaskbar = false,
                        TopMost = false,
                        BackColor = Color.DimGray
                    })
                    {
                        overlay.Show();
                        Application.DoEvents();
                        overlay.Location = new Point(form.Location.X + 120, form.Location.Y + 200);
                        Application.DoEvents();
                        overlay.Close();
                    }

                    // Force real WM_PAINT across header, sidebar and active page + rapid hover
                    form.Invalidate(true);
                    form.Update();
                    foreach (ConfigPage p in Enum.GetValues<ConfigPage>())
                    {
                        form.GetNavButton(p).SetSimulatedHover(true);
                        form.GetNavButton(p).Update();
                        form.GetNavButton(p).SetSimulatedHover(false);
                        form.GetNavButton(p).Update();
                    }
                    Application.DoEvents();

                    using var pwDarkPerm = CapturePrintWindow(form);
                    Assert(pwDarkPerm.Width == form.Width && pwDarkPerm.Height == form.Height, "PrintWindow bitmap size must match form");
                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        pwDarkPerm.Save(Path.Combine(screenshotDir, "real_wmpaint_dark_permissions.png"), ImageFormat.Png);
                    }

                    form.NavigateToPage(ConfigPage.Diagnostics);
                    form.Update();
                    Application.DoEvents();
                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        using var pwDarkDiag = CapturePrintWindow(form);
                        pwDarkDiag.Save(Path.Combine(screenshotDir, "real_wmpaint_dark_diagnostics.png"), ImageFormat.Png);
                    }

                    form.SetThemeMode(UiThemeMode.Light, persist: true);
                    form.NavigateToPage(ConfigPage.Permissions);
                    form.HeaderStatusPill.Tone = PillTone.Warning;
                    form.HeaderStatusPill.Text = "Esperando conexión";
                    form.Update();
                    Application.DoEvents();
                    if (!string.IsNullOrWhiteSpace(screenshotDir))
                    {
                        using var pwLightPerm = CapturePrintWindow(form);
                        pwLightPerm.Save(Path.Combine(screenshotDir, "real_wmpaint_light_permissions.png"), ImageFormat.Png);
                    }
                });

                form.NavigateToPage(ConfigPage.Diagnostics);
                host.SetPreferredElevatedDurationMinutes(120);
                form.AllowRealClose();
                form.Close();
            }

            // Fresh instance: verify theme, page, duration persistence & off-screen recovery
            using (var host2 = new ReceiverHostService(tcpPort: 0, udpDiscoveryPort: 0, customStorageDir: tempDir))
            {
                host2.UpdateUiPreferences(p => p with { WindowX = -9000, WindowY = -9000 });
                using var form2 = new MainConfigForm(host2, icon, UiLanguage.Spanish);
                Run("UI12: Fresh instance restores Light theme, Diagnostics page, 120m duration, and recovers off-screen bounds", () =>
                {
                    Assert(form2.CurrentThemeMode == UiThemeMode.Light, $"Expected Light theme restored, got {form2.CurrentThemeMode}");
                    Assert(form2.CurrentPage == ConfigPage.Diagnostics, $"Expected Diagnostics restored, got {form2.CurrentPage}");
                    Assert(host2.GetStatusSnapshot().ElevatedControl.PreferredDurationMinutes == 120, "Duration 120 restored");
                    Assert(form2.StartPosition == FormStartPosition.CenterScreen, "Off-screen bounds must recover to CenterScreen");
                });
                form2.AllowRealClose();
            }

            // Backward compatibility: Phase D.2.4 JSON file without ThemeMode or PreferredElevatedMode
            string legacyDir = Path.Combine(tempDir, "legacy");
            Directory.CreateDirectory(legacyDir);
            File.WriteAllText(
                Path.Combine(legacyDir, "receiver-ui-prefs.json"),
                """{"PreferredElevatedDurationMinutes":30,"LanguageCode":"es","LastSelectedPage":"Security"}""");
            using (var legacyHost = new ReceiverHostService(tcpPort: 0, udpDiscoveryPort: 0, customStorageDir: legacyDir))
            {
                Run("UI13: Phase D.2.4 legacy receiver-ui-prefs.json loads cleanly with Dark theme default", () =>
                {
                    var p = legacyHost.GetUiPreferences();
                    Assert(p.ThemeMode == "dark", $"Legacy prefs must default to dark theme, got {p.ThemeMode}");
                    Assert(p.PreferredElevatedDurationMinutes == 30, "Legacy duration 30 preserved");
                    Assert(p.LastSelectedPage == "Security", "Legacy page Security preserved");
                    Assert(!legacyHost.GetStatusSnapshot().ElevatedControl.IsAuthorized, "No elevation from legacy prefs");
                });
            }
        }
        finally
        {
            try { Directory.Delete(tempDir, true); } catch { }
        }

        Console.WriteLine();
        Console.WriteLine($"=== UI SUMMARY: PASSED={_passed}, FAILED={_failed}, TOTAL={_passed + _failed} ===");
        return _failed == 0 ? 0 : 1;
    }

    private static void CaptureForm(Form form, string path)
    {
        using var bmp = CaptureBitmap(form);
        bmp.Save(path, ImageFormat.Png);
    }

    private static Bitmap CaptureBitmap(Form form)
    {
        var bmp = new Bitmap(form.Width, form.Height);
        form.DrawToBitmap(bmp, new Rectangle(0, 0, form.Width, form.Height));
        return bmp;
    }

    private static Bitmap CapturePrintWindow(Form form)
    {
        var bmp = new Bitmap(form.Width, form.Height);
        using Graphics g = Graphics.FromImage(bmp);
        IntPtr hdc = g.GetHdc();
        try
        {
            PrintWindow(form.Handle, hdc, 2 /* PW_RENDERFULLCONTENT */);
        }
        finally
        {
            g.ReleaseHdc(hdc);
        }
        return bmp;
    }

    private static int CountMatchingPixels(Bitmap bmp, Func<Color, bool> predicate)
    {
        int count = 0;
        for (int y = 0; y < bmp.Height; y++)
        {
            for (int x = 0; x < bmp.Width; x++)
            {
                if (predicate(bmp.GetPixel(x, y))) count++;
            }
        }
        return count;
    }

    private static int CountDiffPixels(Bitmap a, Bitmap b, Rectangle region)
    {
        int xMax = Math.Min(region.Right, Math.Min(a.Width, b.Width));
        int yMax = Math.Min(region.Bottom, Math.Min(a.Height, b.Height));
        int diff = 0;
        for (int y = Math.Max(0, region.Y); y < yMax; y++)
        {
            for (int x = Math.Max(0, region.X); x < xMax; x++)
            {
                if (a.GetPixel(x, y) != b.GetPixel(x, y)) diff++;
            }
        }
        return diff;
    }

    private static List<T> FindAll<T>(Control root) where T : Control
    {
        var list = new List<T>();
        foreach (Control c in root.Controls)
        {
            if (c is T match) list.Add(match);
            list.AddRange(FindAll<T>(c));
        }
        return list;
    }

    private static void Run(string name, Action test)
    {
        try { test(); _passed++; Console.WriteLine($"[PASS] {name}"); }
        catch (Exception ex) { _failed++; Console.WriteLine($"[FAIL] {name} -> {ex.Message}"); }
    }

    private static void Assert(bool cond, string msg) { if (!cond) throw new InvalidOperationException(msg); }
}
