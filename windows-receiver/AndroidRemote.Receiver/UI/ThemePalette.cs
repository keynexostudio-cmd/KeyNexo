using System.Drawing;
using System.Drawing.Text;
using Microsoft.Win32;

namespace AndroidRemote.Receiver.UI;

public enum UiThemeMode
{
    Dark,
    Light,
    System
}

public static class UiTypography
{
    private static readonly string PrimaryFamilyName = ResolvePrimaryFontFamily();
    private static readonly string MonoFamilyName = ResolveMonoFontFamily();

    public static string PrimaryFamily => PrimaryFamilyName;
    public static string MonoFamily => MonoFamilyName;

    public static Font Create(float sizePt, FontStyle style = FontStyle.Regular) =>
        new(PrimaryFamilyName, sizePt, style, GraphicsUnit.Point);

    public static Font CreateMono(float sizePt, FontStyle style = FontStyle.Regular) =>
        new(MonoFamilyName, sizePt, style, GraphicsUnit.Point);

    private static string ResolvePrimaryFontFamily()
    {
        try
        {
            using var installed = new InstalledFontCollection();
            foreach (FontFamily fam in installed.Families)
            {
                if (string.Equals(fam.Name, "Segoe UI Variable Text", StringComparison.OrdinalIgnoreCase))
                    return "Segoe UI Variable Text";
            }
            foreach (FontFamily fam in installed.Families)
            {
                if (string.Equals(fam.Name, "Segoe UI Variable", StringComparison.OrdinalIgnoreCase))
                    return "Segoe UI Variable";
            }
        }
        catch
        {
        }
        return "Segoe UI";
    }

    private static string ResolveMonoFontFamily()
    {
        try
        {
            using var installed = new InstalledFontCollection();
            foreach (FontFamily fam in installed.Families)
            {
                if (string.Equals(fam.Name, "Cascadia Mono", StringComparison.OrdinalIgnoreCase))
                    return "Cascadia Mono";
            }
        }
        catch
        {
        }
        return "Consolas";
    }
}

public sealed class ThemePalette
{
    public bool IsDark { get; init; }

    public Color AppBackground { get; init; }
    public Color SidebarBackground { get; init; }
    public Color HeaderBackground { get; init; }
    public Color FooterBackground { get; init; }
    public Color CardBackground { get; init; }
    public Color SecondaryControl { get; init; }
    public Color SecondaryControlHover { get; init; }
    public Color SecondaryControlPressed { get; init; }
    public Color PrimaryAccent { get; init; }
    public Color PrimaryAccentHover { get; init; }
    public Color PrimaryAccentPressed { get; init; }
    public Color PrimaryAccentForeground { get; init; }
    public Color PrimaryText { get; init; }
    public Color SecondaryText { get; init; }
    public Color SubtleBorder { get; init; }
    public Color Warning { get; init; }
    public Color WarningBackground { get; init; }
    public Color WarningBorder { get; init; }
    public Color Danger { get; init; }
    public Color DangerHover { get; init; }
    public Color DangerPressed { get; init; }
    public Color DangerForeground { get; init; }
    public Color InfoBackground { get; init; }
    public Color InfoBorder { get; init; }
    public Color NavSelectedBackground { get; init; }
    public Color NavHoverBackground { get; init; }
    public Color PillSuccessBackground { get; init; }
    public Color PillSuccessBorder { get; init; }
    public Color PillWarningBackground { get; init; }
    public Color PillWarningBorder { get; init; }
    public Color PillDangerBackground { get; init; }
    public Color PillDangerBorder { get; init; }
    public Color PillNeutralBackground { get; init; }
    public Color PillNeutralBorder { get; init; }
    public Color LogBackground { get; init; }
    public Color FocusRing { get; init; }
    public Color DisabledBackground { get; init; }
    public Color DisabledText { get; init; }
    public Color SegmentSelectedBackground { get; init; }
    public Color SegmentSelectedBorder { get; init; }
    public Color SegmentSelectedText { get; init; }

    public static readonly ThemePalette Dark = new()
    {
        IsDark = true,
        AppBackground = Color.FromArgb(0x10, 0x14, 0x1C),
        SidebarBackground = Color.FromArgb(0x14, 0x19, 0x23),
        HeaderBackground = Color.FromArgb(0x14, 0x19, 0x23),
        FooterBackground = Color.FromArgb(0x14, 0x19, 0x23),
        CardBackground = Color.FromArgb(0x1B, 0x23, 0x30),
        SecondaryControl = Color.FromArgb(0x29, 0x33, 0x42),
        SecondaryControlHover = Color.FromArgb(0x32, 0x3F, 0x52),
        SecondaryControlPressed = Color.FromArgb(0x22, 0x2B, 0x38),
        PrimaryAccent = Color.FromArgb(0x35, 0xC9, 0x93),
        PrimaryAccentHover = Color.FromArgb(0x46, 0xD6, 0xA2),
        PrimaryAccentPressed = Color.FromArgb(0x2A, 0xB3, 0x81),
        PrimaryAccentForeground = Color.FromArgb(0x0B, 0x18, 0x14),
        PrimaryText = Color.FromArgb(0xE5, 0xEA, 0xF1),
        SecondaryText = Color.FromArgb(0xA6, 0xB4, 0xC7),
        SubtleBorder = Color.FromArgb(0x30, 0x3A, 0x49),
        Warning = Color.FromArgb(0xE4, 0xB6, 0x6C),
        WarningBackground = Color.FromArgb(0x2A, 0x23, 0x17),
        WarningBorder = Color.FromArgb(0x5A, 0x48, 0x2A),
        Danger = Color.FromArgb(0xC9, 0x56, 0x5E),
        DangerHover = Color.FromArgb(0xD8, 0x66, 0x6E),
        DangerPressed = Color.FromArgb(0xB0, 0x47, 0x4F),
        DangerForeground = Color.FromArgb(0xFF, 0xFF, 0xFF),
        InfoBackground = Color.FromArgb(0x17, 0x25, 0x34),
        InfoBorder = Color.FromArgb(0x2B, 0x41, 0x59),
        NavSelectedBackground = Color.FromArgb(0x1D, 0x2E, 0x30),
        NavHoverBackground = Color.FromArgb(0x1C, 0x23, 0x31),
        PillSuccessBackground = Color.FromArgb(0x16, 0x2F, 0x28),
        PillSuccessBorder = Color.FromArgb(0x27, 0x66, 0x51),
        PillWarningBackground = Color.FromArgb(0x2E, 0x25, 0x17),
        PillWarningBorder = Color.FromArgb(0x6B, 0x54, 0x2D),
        PillDangerBackground = Color.FromArgb(0x33, 0x1C, 0x20),
        PillDangerBorder = Color.FromArgb(0x6D, 0x32, 0x38),
        PillNeutralBackground = Color.FromArgb(0x22, 0x2A, 0x37),
        PillNeutralBorder = Color.FromArgb(0x37, 0x43, 0x55),
        LogBackground = Color.FromArgb(0x0D, 0x11, 0x18),
        FocusRing = Color.FromArgb(0x58, 0xE0, 0xAF),
        DisabledBackground = Color.FromArgb(0x1F, 0x26, 0x33),
        DisabledText = Color.FromArgb(0x6B, 0x7A, 0x8F),
        SegmentSelectedBackground = Color.FromArgb(0x19, 0x38, 0x30),
        SegmentSelectedBorder = Color.FromArgb(0x35, 0xC9, 0x93),
        SegmentSelectedText = Color.FromArgb(0x9C, 0xF0, 0xCE)
    };

    public static readonly ThemePalette Light = new()
    {
        IsDark = false,
        AppBackground = Color.FromArgb(0xF4, 0xF6, 0xF9),
        SidebarBackground = Color.FromArgb(0xE9, 0xED, 0xF3),
        HeaderBackground = Color.FromArgb(0xFF, 0xFF, 0xFF),
        FooterBackground = Color.FromArgb(0xE9, 0xED, 0xF3),
        CardBackground = Color.FromArgb(0xFF, 0xFF, 0xFF),
        SecondaryControl = Color.FromArgb(0xE5, 0xEA, 0xF0),
        SecondaryControlHover = Color.FromArgb(0xD7, 0xDF, 0xE9),
        SecondaryControlPressed = Color.FromArgb(0xC8, 0xD2, 0xDF),
        PrimaryAccent = Color.FromArgb(0x08, 0x7F, 0x5B),
        PrimaryAccentHover = Color.FromArgb(0x0A, 0x92, 0x69),
        PrimaryAccentPressed = Color.FromArgb(0x06, 0x6C, 0x4D),
        PrimaryAccentForeground = Color.FromArgb(0xFF, 0xFF, 0xFF),
        PrimaryText = Color.FromArgb(0x17, 0x21, 0x2E),
        SecondaryText = Color.FromArgb(0x52, 0x61, 0x74),
        SubtleBorder = Color.FromArgb(0xD8, 0xE0, 0xE9),
        Warning = Color.FromArgb(0x9E, 0x64, 0x0A),
        WarningBackground = Color.FromArgb(0xFE, 0xF7, 0xE6),
        WarningBorder = Color.FromArgb(0xE8, 0xCE, 0x96),
        Danger = Color.FromArgb(0xC2, 0x41, 0x49),
        DangerHover = Color.FromArgb(0xAE, 0x35, 0x3D),
        DangerPressed = Color.FromArgb(0x96, 0x2B, 0x32),
        DangerForeground = Color.FromArgb(0xFF, 0xFF, 0xFF),
        InfoBackground = Color.FromArgb(0xEE, 0xF4, 0xFB),
        InfoBorder = Color.FromArgb(0xC8, 0xDB, 0xEE),
        NavSelectedBackground = Color.FromArgb(0xD7, 0xE9, 0xE3),
        NavHoverBackground = Color.FromArgb(0xDF, 0xE5, 0xEE),
        PillSuccessBackground = Color.FromArgb(0xE2, 0xF4, 0xEC),
        PillSuccessBorder = Color.FromArgb(0x97, 0xD5, 0xBC),
        PillWarningBackground = Color.FromArgb(0xFE, 0xF4, 0xDC),
        PillWarningBorder = Color.FromArgb(0xE3, 0xC2, 0x7D),
        PillDangerBackground = Color.FromArgb(0xFC, 0xE8, 0xE9),
        PillDangerBorder = Color.FromArgb(0xE7, 0xAD, 0xB1),
        PillNeutralBackground = Color.FromArgb(0xE9, 0xEE, 0xF4),
        PillNeutralBorder = Color.FromArgb(0xCD, 0xD6, 0xE1),
        LogBackground = Color.FromArgb(0xF8, 0xFA, 0xFC),
        FocusRing = Color.FromArgb(0x08, 0x7F, 0x5B),
        DisabledBackground = Color.FromArgb(0xEB, 0xEF, 0xF4),
        DisabledText = Color.FromArgb(0x88, 0x95, 0xA6),
        SegmentSelectedBackground = Color.FromArgb(0xE1, 0xF3, 0xEC),
        SegmentSelectedBorder = Color.FromArgb(0x08, 0x7F, 0x5B),
        SegmentSelectedText = Color.FromArgb(0x06, 0x62, 0x46)
    };

    public static ThemePalette Resolve(UiThemeMode mode) => mode switch
    {
        UiThemeMode.Light => Light,
        UiThemeMode.Dark => Dark,
        UiThemeMode.System => IsWindowsLightThemeEnabled() ? Light : Dark,
        _ => Dark
    };

    public static bool IsWindowsLightThemeEnabled()
    {
        try
        {
            using RegistryKey? key = Registry.CurrentUser.OpenSubKey(
                @"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
                writable: false);
            if (key?.GetValue("AppsUseLightTheme") is int val)
            {
                return val != 0;
            }
        }
        catch
        {
        }
        return false;
    }

    public static UiThemeMode ParseMode(string? code) => code?.Trim().ToLowerInvariant() switch
    {
        "light" => UiThemeMode.Light,
        "system" => UiThemeMode.System,
        _ => UiThemeMode.Dark
    };

    public static string ToCode(UiThemeMode mode) => mode switch
    {
        UiThemeMode.Light => "light",
        UiThemeMode.System => "system",
        _ => "dark"
    };
}
