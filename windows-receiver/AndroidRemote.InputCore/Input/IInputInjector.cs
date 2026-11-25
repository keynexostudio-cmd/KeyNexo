namespace AndroidRemote.Receiver.Input;

/// <summary>
/// Representa un evento individual de teclado (KEYBDINPUT) para inyección atómica y recuperación parcial.
/// </summary>
public readonly record struct KeyStrokeStep(ushort VirtualKey, bool KeyUp, bool Extended);

/// <summary>
/// Resultado exacto de una operación de inyección de entrada (SendInput o inyector simulado).
/// Un retorno exitoso confirma la inserción en el flujo de entrada de Windows, no necesariamente
/// el estado final observado por una aplicación específica.
/// </summary>
public readonly record struct InputInjectionResult(uint AcceptedCount, uint ExpectedCount, int Win32Error)
{
    public bool FullSuccess => AcceptedCount == ExpectedCount;
    public bool PartialSuccess => AcceptedCount > 0 && AcceptedCount < ExpectedCount;
    public bool CompleteFailure => ExpectedCount > 0 && AcceptedCount == 0;
}

/// <summary>
/// Abstracción mínima de inyección de entrada de Windows (Fase D.2.1).
/// Permite pruebas deterministas sin afectar el escritorio real y prepara la futura separación
/// de privilegios (InputBroker en Fase D.2.2) sin alterar el protocolo de red.
/// </summary>
public interface IInputInjector
{
    InputInjectionResult MoveCursorRelative(int dx, int dy);
    InputInjectionResult ScrollVertical(int wheelDelta);
    InputInjectionResult SetMouseButton(MouseButton button, bool down);
    InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps);
    InputInjectionResult SendUnicodeText(string text);
}

/// <summary>
/// Implementación de producción basada en la API Win32 SendInput (user32.dll).
/// </summary>
public sealed class Win32InputInjector : IInputInjector
{
    public static Win32InputInjector Instance { get; } = new();

    public InputInjectionResult MoveCursorRelative(int dx, int dy)
    {
        if (dx == 0 && dy == 0)
        {
            return new InputInjectionResult(0, 0, 0);
        }

        bool ok = WindowsMouseInjector.MoveCursorRelative(dx, dy, out int err);
        return new InputInjectionResult(ok ? 1u : 0u, 1u, err);
    }

    public InputInjectionResult ScrollVertical(int wheelDelta)
    {
        if (wheelDelta == 0)
        {
            return new InputInjectionResult(0, 0, 0);
        }

        bool ok = WindowsMouseInjector.ScrollVertical(wheelDelta, out int err);
        return new InputInjectionResult(ok ? 1u : 0u, 1u, err);
    }

    public InputInjectionResult SetMouseButton(MouseButton button, bool down)
    {
        bool ok = WindowsMouseInjector.SetButton(button, down, out int err);
        return new InputInjectionResult(ok ? 1u : 0u, 1u, err);
    }

    public InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps)
    {
        if (steps.IsEmpty)
        {
            return new InputInjectionResult(0, 0, 0);
        }

        WindowsKeyboardInjector.SendKeySteps(steps, out uint accepted, out int err);
        return new InputInjectionResult(accepted, (uint)steps.Length, err);
    }

    public InputInjectionResult SendUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            return new InputInjectionResult(0, 0, 0);
        }

        WindowsKeyboardInjector.SendUnicodeText(text, out uint accepted, out uint expected, out int err);
        return new InputInjectionResult(accepted, expected, err);
    }
}
