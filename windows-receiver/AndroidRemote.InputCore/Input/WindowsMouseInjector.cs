using System.Runtime.InteropServices;

namespace AndroidRemote.Receiver.Input;

/// <summary>
/// Inyector nativo de entrada de mouse para Windows mediante la API Win32 SendInput (user32.dll).
/// </summary>
public static class WindowsMouseInjector
{
    private const uint INPUT_MOUSE = 0;
    private const uint MOUSEEVENTF_MOVE = 0x0001;
    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;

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

    private static readonly int InputStructSize = Marshal.SizeOf<INPUT>();

    /// <summary>
    /// Mueve el cursor de Windows de forma relativa (dx, dy en píxeles).
    /// Si ambos valores son 0, no realiza ninguna llamada al sistema.
    /// Devuelve true si SendInput aceptó el evento; en caso contrario devuelve false y el error Win32.
    /// </summary>
    public static bool MoveCursorRelative(int dx, int dy, out int win32Error)
    {
        win32Error = 0;
        if (dx == 0 && dy == 0)
        {
            return true;
        }

        return SendMouseFlags(MOUSEEVENTF_MOVE, dx, dy, out win32Error);
    }

    /// <summary>
    /// Desplaza verticalmente la rueda del mouse en Windows mediante SendInput (MOUSEEVENTF_WHEEL).
    /// Valores positivos desplazan hacia arriba; negativos hacia abajo (120 = 1 muesca estándar).
    /// </summary>
    public static bool ScrollVertical(int wheelDelta, out int win32Error)
    {
        win32Error = 0;
        if (wheelDelta == 0)
        {
            return true;
        }

        return SendMouseFlags(MOUSEEVENTF_WHEEL, 0, 0, unchecked((uint)wheelDelta), out win32Error);
    }

    /// <summary>
    /// Pulsa (down=true) o suelta (down=false) un botón del mouse con SendInput.
    /// Devuelve true si SendInput inyectó el evento correctamente (sent == 1).
    /// </summary>
    public static bool SetButton(MouseButton button, bool down) =>
        SetButton(button, down, out _);

    /// <summary>
    /// Pulsa (down=true) o suelta (down=false) un botón del mouse con SendInput devolviendo el error Win32.
    /// </summary>
    public static bool SetButton(MouseButton button, bool down, out int win32Error)
    {
        uint flags = (button, down) switch
        {
            (MouseButton.Left, true) => MOUSEEVENTF_LEFTDOWN,
            (MouseButton.Left, false) => MOUSEEVENTF_LEFTUP,
            (MouseButton.Right, true) => MOUSEEVENTF_RIGHTDOWN,
            (MouseButton.Right, false) => MOUSEEVENTF_RIGHTUP,
            (MouseButton.Middle, true) => MOUSEEVENTF_MIDDLEDOWN,
            _ => MOUSEEVENTF_MIDDLEUP
        };

        return SendMouseFlags(flags, 0, 0, 0, out win32Error);
    }

    private static bool SendMouseFlags(uint flags, int dx, int dy, out int win32Error)
    {
        return SendMouseFlags(flags, dx, dy, 0, out win32Error);
    }

    private static bool SendMouseFlags(uint flags, int dx, int dy, uint mouseData, out int win32Error)
    {
        INPUT[] inputs = new INPUT[1];
        inputs[0].type = INPUT_MOUSE;
        inputs[0].U.mi = new MOUSEINPUT
        {
            dx = dx,
            dy = dy,
            mouseData = mouseData,
            dwFlags = flags,
            time = 0,
            dwExtraInfo = IntPtr.Zero
        };

        uint sent = SendInput(1, inputs, InputStructSize);
        win32Error = sent == 1 ? 0 : Marshal.GetLastWin32Error();

        if (flags != MOUSEEVENTF_MOVE && flags != MOUSEEVENTF_WHEEL)
        {
            string eventName = flags switch
            {
                MOUSEEVENTF_LEFTDOWN => "MOUSEEVENTF_LEFTDOWN",
                MOUSEEVENTF_LEFTUP => "MOUSEEVENTF_LEFTUP",
                MOUSEEVENTF_RIGHTDOWN => "MOUSEEVENTF_RIGHTDOWN",
                MOUSEEVENTF_RIGHTUP => "MOUSEEVENTF_RIGHTUP",
                MOUSEEVENTF_MIDDLEDOWN => "MOUSEEVENTF_MIDDLEDOWN",
                MOUSEEVENTF_MIDDLEUP => "MOUSEEVENTF_MIDDLEUP",
                _ => $"FLAGS_0x{flags:X4}"
            };

            if (sent == 1)
            {
                Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_OK] event={eventName} (0x{flags:X4}) accepted={sent}/1");
            }
            else
            {
                Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [SENDINPUT_FAIL] event={eventName} (0x{flags:X4}) accepted={sent}/1 err={win32Error}");
            }
        }
        return sent == 1;
    }
}

public enum MouseButton
{
    Left,
    Right,
    Middle
}

/// <summary>
/// Lleva la cuenta de los botones del mouse que están pulsados para poder soltarlos
/// si la conexión se pierde o se cierra (evita botones "pegados" en Windows).
/// Garantiza además exclusividad mutua en el receptor: solo un botón puede estar retenido a la vez.
/// </summary>
public sealed class MouseButtonTracker
{
    private readonly object _gate = new();
    private readonly HashSet<MouseButton> _held = new();

    public bool IsHeld(MouseButton button)
    {
        lock (_gate)
        {
            return _held.Contains(button);
        }
    }

    public void Press(MouseButton button)
    {
        lock (_gate)
        {
            Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_PRESS_REQ] button={button} heldBefore=[{string.Join(",", _held)}]");

            // Exclusividad mutua en Windows: soltar cualquier otro botón retenido antes de pulsar el nuevo
            foreach (MouseButton heldBtn in _held.ToArray())
            {
                if (heldBtn != button)
                {
                    _held.Remove(heldBtn);
                    Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_AUTO_RELEASE] releasing {heldBtn} before pressing {button}");
                    WindowsMouseInjector.SetButton(heldBtn, down: false);
                }
            }

            _held.Add(button);
            WindowsMouseInjector.SetButton(button, down: true);
            Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_PRESS_DONE] button={button} heldAfter=[{string.Join(",", _held)}]");
        }
    }

    public void Release(MouseButton button)
    {
        lock (_gate)
        {
            bool wasInHeld = _held.Remove(button);
            Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_RELEASE_REQ] button={button} wasInHeld={wasInHeld} heldRemaining=[{string.Join(",", _held)}]");
            WindowsMouseInjector.SetButton(button, down: false);
        }
    }

    public void Click(MouseButton button)
    {
        lock (_gate)
        {
            Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_CLICK_REQ] button={button} heldBefore=[{string.Join(",", _held)}]");

            // Si cualquier botón estaba retenido (este u otro), liberarlo primero
            if (_held.Count > 0)
            {
                foreach (MouseButton heldBtn in _held.ToArray())
                {
                    _held.Remove(heldBtn);
                    Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_CLICK_RELEASE_HELD] releasing held {heldBtn}");
                    WindowsMouseInjector.SetButton(heldBtn, down: false);
                }
            }

            WindowsMouseInjector.SetButton(button, down: true);
            WindowsMouseInjector.SetButton(button, down: false);
        }
    }

    /// <summary>Suelta todos los botones retenidos. Devuelve cuántos liberó.</summary>
    public int ReleaseAll()
    {
        lock (_gate)
        {
            int count = _held.Count;
            if (count > 0)
            {
                Console.WriteLine($"[{DateTime.Now:HH:mm:ss.fff}] [TRACKER_RELEASE_ALL] releasing [{string.Join(",", _held)}]");
            }
            foreach (MouseButton button in _held)
            {
                WindowsMouseInjector.SetButton(button, down: false);
            }

            _held.Clear();
            return count;
        }
    }
}
