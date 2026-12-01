using System.Collections.Concurrent;

namespace AndroidRemote.Receiver.Input;

/// <summary>
/// Windowless dedicated-thread IInputInjector wrapper for an installed NT AUTHORITY\SYSTEM
/// Windows Input Service (Phase D.5.1.2.3).
/// - Executes every strictly allowlisted SendInput operation on a single dedicated worker thread
///   that owns zero windows and zero hooks (strict Win32 prerequisite for SetThreadDesktop).
/// - Dynamically attaches to the currently active Windows input desktop (WinSta0\Default or
///   WinSta0\Winlogon during UAC) via WindowsDesktopContextHelper.TryExecuteOnActiveInputDesktop.
/// - Never disables UAC, never auto-approves consent prompts, and cleanly falls back to standard
///   injection if desktop switching is unavailable.
/// </summary>
public sealed class DesktopSwitchingInputInjector : IInputInjector, IDisposable
{
    private sealed record WorkItem(Func<InputInjectionResult> Operation, ManualResetEventSlim Done)
    {
        public InputInjectionResult Result { get; set; }
    }

    private readonly IInputInjector _inner;
    private readonly BlockingCollection<WorkItem> _queue = new(boundedCapacity: 256);
    private readonly Thread _workerThread;
    private volatile bool _disposed;

    public DesktopSwitchingInputInjector(IInputInjector? inner = null)
    {
        _inner = inner ?? Win32InputInjector.Instance;
        _workerThread = new Thread(WorkerLoop)
        {
            IsBackground = true,
            Name = "AndroidRemote.DesktopSwitchInputWorker"
        };
        _workerThread.Start();
    }

    public InputInjectionResult MoveCursorRelative(int dx, int dy) =>
        RunOnInputDesktop(() => _inner.MoveCursorRelative(dx, dy));

    public InputInjectionResult SetMouseButton(MouseButton button, bool down) =>
        RunOnInputDesktop(() => _inner.SetMouseButton(button, down));

    public InputInjectionResult ScrollVertical(int wheelDelta) =>
        RunOnInputDesktop(() => _inner.ScrollVertical(wheelDelta));

    public InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps)
    {
        KeyStrokeStep[] copy = steps.ToArray();
        return RunOnInputDesktop(() => _inner.SendKeySteps(copy));
    }

    public InputInjectionResult SendUnicodeText(string text) =>
        RunOnInputDesktop(() => _inner.SendUnicodeText(text));

    private InputInjectionResult RunOnInputDesktop(Func<InputInjectionResult> op)
    {
        if (_disposed)
        {
            return new InputInjectionResult(0, 1, 5); // ERROR_ACCESS_DENIED
        }

        using var done = new ManualResetEventSlim(false);
        var item = new WorkItem(op, done);
        try
        {
            _queue.Add(item);
        }
        catch (InvalidOperationException)
        {
            return new InputInjectionResult(0, 1, 5);
        }

        if (!done.Wait(TimeSpan.FromMilliseconds(1500)))
        {
            return new InputInjectionResult(0, 1, 1460); // ERROR_TIMEOUT
        }
        return item.Result;
    }

    private void WorkerLoop()
    {
        foreach (WorkItem item in _queue.GetConsumingEnumerable())
        {
            try
            {
                InputInjectionResult result = default;
                bool switched = WindowsDesktopContextHelper.TryExecuteOnActiveInputDesktop(() =>
                {
                    result = item.Operation();
                }, out int switchErr);

                if (!switched)
                {
                    // Fallback to current thread desktop if OpenInputDesktop failed (e.g. non-SYSTEM context)
                    result = item.Operation();
                    if (!result.FullSuccess && result.Win32Error == 0 && switchErr != 0)
                    {
                        result = new InputInjectionResult(result.AcceptedCount, result.ExpectedCount, switchErr);
                    }
                }
                item.Result = result;
            }
            catch
            {
                item.Result = new InputInjectionResult(0, 1, 5);
            }
            finally
            {
                item.Done.Set();
            }
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _queue.CompleteAdding();
        try { _workerThread.Join(TimeSpan.FromSeconds(1)); } catch { }
        _queue.Dispose();
    }
}
