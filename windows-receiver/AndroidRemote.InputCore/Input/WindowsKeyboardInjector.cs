using System.Runtime.InteropServices;

namespace AndroidRemote.Receiver.Input;

/// <summary>
/// Inyector nativo de atajos de teclado para Windows mediante la API Win32 SendInput (KEYBDINPUT).
/// Envía la secuencia completa (Modificador DOWN -> Tecla DOWN -> Tecla UP -> Modificador UP)
/// en una sola llamada atómica a SendInput para evitar modificadores atascados.
/// </summary>
public static class WindowsKeyboardInjector
{
    private const uint INPUT_KEYBOARD = 1;
    private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    private const uint KEYEVENTF_KEYUP = 0x0002;
    private const uint KEYEVENTF_UNICODE = 0x0004;

    private const int MOD_CTRL = 1 << 0;
    private const int MOD_ALT = 1 << 1;
    private const int MOD_SHIFT = 1 << 2;
    private const int MOD_WIN = 1 << 3;

    private const ushort VK_BACK = 0x08;
    private const ushort VK_TAB = 0x09;
    private const ushort VK_RETURN = 0x0D;
    private const ushort VK_SHIFT = 0x10;
    private const ushort VK_CONTROL = 0x11;
    private const ushort VK_MENU = 0x12; // Alt
    private const ushort VK_PAUSE = 0x13;
    private const ushort VK_ESCAPE = 0x1B;
    private const ushort VK_SPACE = 0x20;
    private const ushort VK_PRIOR = 0x21; // Page Up
    private const ushort VK_NEXT = 0x22;  // Page Down
    private const ushort VK_END = 0x23;
    private const ushort VK_HOME = 0x24;
    private const ushort VK_LEFT = 0x25;
    private const ushort VK_UP = 0x26;
    private const ushort VK_RIGHT = 0x27;
    private const ushort VK_DOWN = 0x28;
    private const ushort VK_SNAPSHOT = 0x2C; // Print Screen
    private const ushort VK_INSERT = 0x2D;
    private const ushort VK_DELETE = 0x2E;
    private const ushort VK_C = 0x43;
    private const ushort VK_V = 0x56;
    private const ushort VK_X = 0x58;
    private const ushort VK_LWIN = 0x5B;
    private const ushort VK_APPS = 0x5D; // Menu / Context
    private const ushort VK_NUMPAD0 = 0x60;
    private const ushort VK_MULTIPLY = 0x6A;
    private const ushort VK_ADD = 0x6B;
    private const ushort VK_SUBTRACT = 0x6D;
    private const ushort VK_DECIMAL = 0x6E;
    private const ushort VK_DIVIDE = 0x6F;
    private const ushort VK_F1 = 0x70;
    private const ushort VK_NUMLOCK = 0x90;
    private const ushort VK_SCROLL = 0x91;

    private const int MaxUnicodeChunkChars = 64;

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        [FieldOffset(0)]
        public MOUSEINPUT mi;
        [FieldOffset(0)]
        public KEYBDINPUT ki;
        [FieldOffset(0)]
        public HARDWAREINPUT hi;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, [In] INPUT[] pInputs, int cbSize);

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKeyW(uint uCode, uint uMapType);

    private const uint MAPVK_VK_TO_VSC = 0;

    private static readonly int InputStructSize = Marshal.SizeOf<INPUT>();

    public static bool SendCopy(out uint acceptedCount, out int win32Error) =>
        SendShortcut(VK_CONTROL, VK_C, "COPY (Ctrl+C)", out acceptedCount, out win32Error);

    public static bool SendCut(out uint acceptedCount, out int win32Error) =>
        SendShortcut(VK_CONTROL, VK_X, "CUT (Ctrl+X)", out acceptedCount, out win32Error);

    public static bool SendPaste(out uint acceptedCount, out int win32Error) =>
        SendShortcut(VK_CONTROL, VK_V, "PASTE (Ctrl+V)", out acceptedCount, out win32Error);

    public static bool SendSwitchWindow(out uint acceptedCount, out int win32Error) =>
        SendShortcut(VK_MENU, VK_TAB, "SWITCH_WINDOW (Alt+Tab)", out acceptedCount, out win32Error);

    public static bool SendTaskView(out uint acceptedCount, out int win32Error) =>
        SendShortcut(VK_LWIN, VK_TAB, "TASK_VIEW (Win+Tab)", out acceptedCount, out win32Error, modifierExtended: true);

    public static bool TryBuildActionSteps(string actionCode, out KeyStrokeStep[] steps, out string label)
    {
        switch (actionCode.ToUpperInvariant())
        {
            case "COPY":
                steps = BuildShortcutSteps(VK_CONTROL, VK_C, modifierExtended: false);
                label = "COPY (Ctrl+C)";
                return true;
            case "CUT":
                steps = BuildShortcutSteps(VK_CONTROL, VK_X, modifierExtended: false);
                label = "CUT (Ctrl+X)";
                return true;
            case "PASTE":
                steps = BuildShortcutSteps(VK_CONTROL, VK_V, modifierExtended: false);
                label = "PASTE (Ctrl+V)";
                return true;
            case "SWITCH_WINDOW":
                steps = BuildShortcutSteps(VK_MENU, VK_TAB, modifierExtended: false);
                label = "SWITCH_WINDOW (Alt+Tab)";
                return true;
            case "TASK_VIEW":
                steps = BuildShortcutSteps(VK_LWIN, VK_TAB, modifierExtended: true);
                label = "TASK_VIEW (Win+Tab)";
                return true;
            default:
                steps = Array.Empty<KeyStrokeStep>();
                label = string.Empty;
                return false;
        }
    }

    public static KeyStrokeStep[] BuildShortcutSteps(ushort modifierVk, ushort mainKeyVk, bool modifierExtended = false) =>
        new[]
        {
            new KeyStrokeStep(modifierVk, KeyUp: false, Extended: modifierExtended),
            new KeyStrokeStep(mainKeyVk, KeyUp: false, Extended: false),
            new KeyStrokeStep(mainKeyVk, KeyUp: true, Extended: false),
            new KeyStrokeStep(modifierVk, KeyUp: true, Extended: modifierExtended)
        };

    public static bool TryBuildVirtualKeySteps(string keyCode, int modifierMask, out KeyStrokeStep[] steps)
    {
        if (!TryResolveVirtualKey(keyCode, out ushort vk, out bool extended))
        {
            steps = Array.Empty<KeyStrokeStep>();
            return false;
        }

        var modifiers = new List<(ushort vk, bool extended)>(4);
        if ((modifierMask & MOD_CTRL) != 0 && vk != VK_CONTROL)
            modifiers.Add((VK_CONTROL, false));
        if ((modifierMask & MOD_ALT) != 0 && vk != VK_MENU)
            modifiers.Add((VK_MENU, false));
        if ((modifierMask & MOD_SHIFT) != 0 && vk != VK_SHIFT)
            modifiers.Add((VK_SHIFT, false));
        if ((modifierMask & MOD_WIN) != 0 && vk != VK_LWIN)
            modifiers.Add((VK_LWIN, true));

        int modCount = modifiers.Count;
        steps = new KeyStrokeStep[(modCount * 2) + 2];
        int idx = 0;

        for (int i = 0; i < modCount; i++)
            steps[idx++] = new KeyStrokeStep(modifiers[i].vk, KeyUp: false, Extended: modifiers[i].extended);

        steps[idx++] = new KeyStrokeStep(vk, KeyUp: false, Extended: extended);
        steps[idx++] = new KeyStrokeStep(vk, KeyUp: true, Extended: extended);

        for (int i = modCount - 1; i >= 0; i--)
            steps[idx++] = new KeyStrokeStep(modifiers[i].vk, KeyUp: true, Extended: modifiers[i].extended);

        return true;
    }

    public static (int Bit, ushort VirtualKey, bool Extended)[] GetModifierKeysForMask(int modifierMask)
    {
        var list = new List<(int Bit, ushort VirtualKey, bool Extended)>(4);
        if ((modifierMask & MOD_CTRL) != 0) list.Add((MOD_CTRL, VK_CONTROL, false));
        if ((modifierMask & MOD_ALT) != 0) list.Add((MOD_ALT, VK_MENU, false));
        if ((modifierMask & MOD_SHIFT) != 0) list.Add((MOD_SHIFT, VK_SHIFT, false));
        if ((modifierMask & MOD_WIN) != 0) list.Add((MOD_WIN, VK_LWIN, true));
        return list.ToArray();
    }

    /// <summary>
    /// Builds minimal differential KEY_DOWN / KEY_UP steps to transition Windows physical
    /// modifier state from [previousMask] to [targetMask] without duplicate presses or releases.
    /// </summary>
    public static KeyStrokeStep[] BuildModifierTransitionSteps(int previousMask, int targetMask)
    {
        int prev = previousMask & 0x0F;
        int next = targetMask & 0x0F;
        int toPress = next & ~prev;
        int toRelease = prev & ~next;
        if (toPress == 0 && toRelease == 0)
        {
            return Array.Empty<KeyStrokeStep>();
        }

        var steps = new List<KeyStrokeStep>(4);
        foreach (var (_, vk, ext) in GetModifierKeysForMask(toPress))
        {
            steps.Add(new KeyStrokeStep(vk, KeyUp: false, Extended: ext));
        }
        var releaseKeys = GetModifierKeysForMask(toRelease);
        for (int i = releaseKeys.Length - 1; i >= 0; i--)
        {
            steps.Add(new KeyStrokeStep(releaseKeys[i].VirtualKey, KeyUp: true, Extended: releaseKeys[i].Extended));
        }
        return steps.ToArray();
    }

    public static bool SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps, out uint acceptedCount, out int win32Error)
    {
        if (steps.IsEmpty)
        {
            acceptedCount = 0;
            win32Error = 0;
            return true;
        }

        INPUT[] inputs = new INPUT[steps.Length];
        for (int i = 0; i < steps.Length; i++)
        {
            inputs[i] = CreateKeyInput(steps[i].VirtualKey, steps[i].KeyUp, steps[i].Extended);
        }

        uint sent = SendInput((uint)inputs.Length, inputs, InputStructSize);
        acceptedCount = sent;
        win32Error = sent == inputs.Length ? 0 : Marshal.GetLastWin32Error();
        return sent == inputs.Length;
    }

    /// <summary>
    /// Envía los 4 eventos de un atajo (Mod DOWN, Key DOWN, Key UP, Mod UP) en una única llamada a SendInput.
    /// Comprueba el número real de eventos aceptados y, ante un fallo parcial, intenta liberar cualquier
    /// tecla que haya podido quedar pulsada para prevenir modificadores atascados.
    /// </summary>
    public static bool SendShortcut(
        ushort modifierVk,
        ushort mainKeyVk,
        string actionLabel,
        out uint acceptedCount,
        out int win32Error,
        bool modifierExtended = false)
    {
        INPUT[] inputs =
        {
            CreateKeyInput(modifierVk, keyUp: false, extended: modifierExtended),
            CreateKeyInput(mainKeyVk, keyUp: false),
            CreateKeyInput(mainKeyVk, keyUp: true),
            CreateKeyInput(modifierVk, keyUp: true, extended: modifierExtended)
        };

        uint sent = SendInput((uint)inputs.Length, inputs, InputStructSize);
        acceptedCount = sent;

        if (sent == inputs.Length)
        {
            win32Error = 0;
            Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_KEY_OK] action={actionLabel} accepted={sent}/4");
            return true;
        }

        win32Error = Marshal.GetLastWin32Error();
        Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_KEY_FAIL] action={actionLabel} accepted={sent}/4 err={win32Error}");

        // Red de seguridad: si el modificador o la tecla principal quedaron pulsados por un envío parcial,
        // emitir su liberación inmediata para evitar teclas Ctrl, Alt o Win atascadas.
        if (sent >= 1 && sent < inputs.Length)
        {
            INPUT[] releaseInputs = sent >= 2
                ? new[]
                {
                    CreateKeyInput(mainKeyVk, keyUp: true),
                    CreateKeyInput(modifierVk, keyUp: true, extended: modifierExtended)
                }
                : new[]
                {
                    CreateKeyInput(modifierVk, keyUp: true, extended: modifierExtended)
                };

            uint released = SendInput((uint)releaseInputs.Length, releaseInputs, InputStructSize);
            Console.WriteLine(
                $"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_KEY_RECOVERY] action={actionLabel} recoveryAccepted={released}/{releaseInputs.Length}");
        }

        return false;
    }

    /// <summary>
    /// Inserta texto Unicode (español, tildes, ñ, ¿, ¡, símbolos) usando KEYEVENTF_UNICODE,
    /// completamente independiente del idioma/distribución de teclado activo en Windows.
    /// </summary>
    public static bool SendUnicodeText(
        string text,
        out uint acceptedCount,
        out uint expectedCount,
        out int win32Error)
    {
        acceptedCount = 0;
        expectedCount = 0;
        win32Error = 0;

        if (string.IsNullOrEmpty(text))
        {
            return true;
        }

        expectedCount = (uint)(text.Length * 2);
        int offset = 0;

        while (offset < text.Length)
        {
            int chunkLen = Math.Min(MaxUnicodeChunkChars, text.Length - offset);
            INPUT[] inputs = new INPUT[chunkLen * 2];

            for (int i = 0; i < chunkLen; i++)
            {
                ushort scan = text[offset + i];
                inputs[i * 2] = CreateUnicodeInput(scan, keyUp: false);
                inputs[i * 2 + 1] = CreateUnicodeInput(scan, keyUp: true);
            }

            uint sent = SendInput((uint)inputs.Length, inputs, InputStructSize);
            acceptedCount += sent;

            if (sent != inputs.Length)
            {
                win32Error = Marshal.GetLastWin32Error();
                Console.WriteLine(
                    $"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_UNICODE_FAIL] accepted={acceptedCount}/{expectedCount} err={win32Error}");
                return false;
            }

            offset += chunkLen;
        }

        return true;
    }

    /// <summary>
    /// Inyecta una tecla virtual física con máscara opcional de modificadores (Ctrl, Alt, Shift, Win)
    /// en una sola llamada atómica a SendInput, con recuperación automática de KEYUP ante fallos parciales.
    /// </summary>
    public static bool SendVirtualKey(
        string keyCode,
        int modifierMask,
        out uint acceptedCount,
        out uint expectedCount,
        out int win32Error)
    {
        acceptedCount = 0;
        expectedCount = 0;
        win32Error = 0;

        if (!TryResolveVirtualKey(keyCode, out ushort vk, out bool extended))
        {
            return false;
        }

        var modifiers = new List<(ushort vk, bool extended)>(4);
        if ((modifierMask & MOD_CTRL) != 0 && vk != VK_CONTROL)
            modifiers.Add((VK_CONTROL, false));
        if ((modifierMask & MOD_ALT) != 0 && vk != VK_MENU)
            modifiers.Add((VK_MENU, false));
        if ((modifierMask & MOD_SHIFT) != 0 && vk != VK_SHIFT)
            modifiers.Add((VK_SHIFT, false));
        if ((modifierMask & MOD_WIN) != 0 && vk != VK_LWIN)
            modifiers.Add((VK_LWIN, true));

        int modCount = modifiers.Count;
        int totalEvents = (modCount * 2) + 2;
        expectedCount = (uint)totalEvents;

        INPUT[] inputs = new INPUT[totalEvents];
        int idx = 0;

        // 1) Modificadores DOWN
        for (int i = 0; i < modCount; i++)
        {
            inputs[idx++] = CreateKeyInput(modifiers[i].vk, keyUp: false, extended: modifiers[i].extended);
        }

        // 2) Tecla principal DOWN y UP
        inputs[idx++] = CreateKeyInput(vk, keyUp: false, extended: extended);
        inputs[idx++] = CreateKeyInput(vk, keyUp: true, extended: extended);

        // 3) Modificadores UP en orden inverso
        for (int i = modCount - 1; i >= 0; i--)
        {
            inputs[idx++] = CreateKeyInput(modifiers[i].vk, keyUp: true, extended: modifiers[i].extended);
        }

        uint sent = SendInput((uint)inputs.Length, inputs, InputStructSize);
        acceptedCount = sent;

        if (sent == inputs.Length)
        {
            return true;
        }

        win32Error = Marshal.GetLastWin32Error();
        Console.WriteLine(
            $"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_VK_FAIL] key={keyCode} modMask={modifierMask} accepted={sent}/{totalEvents} err={win32Error}");

        // Recuperación ante fallo parcial: liberar en orden inverso cualquier tecla o modificador que haya quedado DOWN
        if (sent > 0 && sent < totalEvents)
        {
            var recovery = new List<INPUT>(modCount + 1);
            // Si la tecla principal recibió DOWN (índice modCount) pero no UP (índice modCount + 1)
            if (sent == modCount + 1)
            {
                recovery.Add(CreateKeyInput(vk, keyUp: true, extended: extended));
            }
            // Cualquier modificador que recibió DOWN (índice < sent) y aún no recibió UP
            for (int i = modCount - 1; i >= 0; i--)
            {
                int upIndex = (modCount + 2) + (modCount - 1 - i);
                if (sent > i && sent <= upIndex)
                {
                    recovery.Add(CreateKeyInput(modifiers[i].vk, keyUp: true, extended: modifiers[i].extended));
                }
            }

            if (recovery.Count > 0)
            {
                INPUT[] recArr = recovery.ToArray();
                uint recSent = SendInput((uint)recArr.Length, recArr, InputStructSize);
                Console.WriteLine(
                    $"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_VK_RECOVERY] key={keyCode} recoveryAccepted={recSent}/{recArr.Length}");
            }
        }

        return false;
    }

    public static bool TryResolveVirtualKey(string keyCode, out ushort vk, out bool extended)
    {
        vk = 0;
        extended = false;
        if (string.IsNullOrWhiteSpace(keyCode))
        {
            return false;
        }

        string code = keyCode.Trim().ToUpperInvariant();

        // Letras ASCII A-Z (para atajos con Ctrl/Alt/Win)
        if (code.Length == 1 && code[0] >= 'A' && code[0] <= 'Z')
        {
            vk = code[0];
            return true;
        }

        // Dígitos fila superior 0-9
        if (code.Length == 1 && code[0] >= '0' && code[0] <= '9')
        {
            vk = code[0];
            return true;
        }

        // Teclas de función F1-F12
        if (code.Length is 2 or 3 && code[0] == 'F' &&
            int.TryParse(code.AsSpan(1), out int fNum) && fNum is >= 1 and <= 12)
        {
            vk = (ushort)(VK_F1 + (fNum - 1));
            return true;
        }

        // Dígitos del teclado numérico NUMPAD0-NUMPAD9
        if (code.Length == 7 && code.StartsWith("NUMPAD", StringComparison.Ordinal) &&
            code[6] >= '0' && code[6] <= '9')
        {
            vk = (ushort)(VK_NUMPAD0 + (code[6] - '0'));
            return true;
        }

        switch (code)
        {
            case "ENTER":
                vk = VK_RETURN;
                return true;
            case "NUMPAD_ENTER":
                vk = VK_RETURN;
                extended = true;
                return true;
            case "BACKSPACE":
                vk = VK_BACK;
                return true;
            case "TAB":
                vk = VK_TAB;
                return true;
            case "ESC":
                vk = VK_ESCAPE;
                return true;
            case "SPACE":
                vk = VK_SPACE;
                return true;
            case "DELETE":
                vk = VK_DELETE;
                extended = true;
                return true;
            case "INSERT":
                vk = VK_INSERT;
                extended = true;
                return true;
            case "HOME":
                vk = VK_HOME;
                extended = true;
                return true;
            case "END":
                vk = VK_END;
                extended = true;
                return true;
            case "PAGEUP":
                vk = VK_PRIOR;
                extended = true;
                return true;
            case "PAGEDOWN":
                vk = VK_NEXT;
                extended = true;
                return true;
            case "LEFT":
                vk = VK_LEFT;
                extended = true;
                return true;
            case "UP":
                vk = VK_UP;
                extended = true;
                return true;
            case "RIGHT":
                vk = VK_RIGHT;
                extended = true;
                return true;
            case "DOWN":
                vk = VK_DOWN;
                extended = true;
                return true;
            case "PRINTSCREEN":
                vk = VK_SNAPSHOT;
                extended = true;
                return true;
            case "SCROLLLOCK":
                vk = VK_SCROLL;
                return true;
            case "PAUSE":
                vk = VK_PAUSE;
                return true;
            case "NUMLOCK":
                vk = VK_NUMLOCK;
                extended = true;
                return true;
            case "APPS":
                vk = VK_APPS;
                extended = true;
                return true;
            case "WIN":
                vk = VK_LWIN;
                extended = true;
                return true;
            case "NUMPAD_DIV":
                vk = VK_DIVIDE;
                extended = true;
                return true;
            case "NUMPAD_MUL":
                vk = VK_MULTIPLY;
                return true;
            case "NUMPAD_SUB":
                vk = VK_SUBTRACT;
                return true;
            case "NUMPAD_ADD":
                vk = VK_ADD;
                return true;
            case "NUMPAD_DEC":
                vk = VK_DECIMAL;
                return true;
            default:
                return false;
        }
    }

    private static INPUT CreateKeyInput(ushort vk, bool keyUp, bool extended = false)
    {
        uint flags = (keyUp ? KEYEVENTF_KEYUP : 0u) | (extended ? KEYEVENTF_EXTENDEDKEY : 0u);
        ushort scanCode = (ushort)MapVirtualKeyW(vk, MAPVK_VK_TO_VSC);
        return new INPUT
        {
            type = INPUT_KEYBOARD,
            U = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = vk,
                    wScan = scanCode,
                    dwFlags = flags,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
    }

    private static INPUT CreateUnicodeInput(ushort scanCode, bool keyUp)
    {
        return new INPUT
        {
            type = INPUT_KEYBOARD,
            U = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = 0,
                    wScan = scanCode,
                    dwFlags = keyUp ? (KEYEVENTF_UNICODE | KEYEVENTF_KEYUP) : KEYEVENTF_UNICODE,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
    }
}
