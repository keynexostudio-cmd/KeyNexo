using AndroidRemote.InputCore.Input;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputCore.Ipc;

public enum ActiveInputBackend
{
    Standard,
    ElevatedBroker
}

public enum RemoteInputStatus
{
    NORMAL,
    RESTRICTED,
    ELEVATED_ACTIVE,
    RECOVERING
}

/// <summary>
/// Adaptador seguro de respaldo (fallback) del lado del receptor para alternar entre el inyector estándar
/// (Medium) y el InputBroker local autorizado (High). Desarrollado y validado en aislamiento durante
/// Fase D.2.2; NO activado aún en el receptor de producción.
/// Garantías:
/// - Nunca inyecta simultáneamente por ambos backends (_backendGate).
/// - Nunca reenvía a ciegas un comando por el backend estándar tras un AmbiguousTimeout del broker.
/// - Mantiene un único propietario autoritativo del estado sintético activo en cada momento.
/// - Conserva obligaciones de reconciliación si el broker falla durante un arrastre o atajo activo.
/// </summary>
public sealed class BrokerFallbackInputAdapter : IDisposable
{
    private readonly InputRecoveryCoordinator _standardCoordinator;
    private readonly IEsp32MouseMovementRouter? _esp32MovementRouter;
    private readonly Action<string>? _logSink;
    private readonly object _backendGate = new();

    private IBrokerInputClient? _brokerClient;
    private ActiveInputBackend _activeBackend = ActiveInputBackend.Standard;
    private long _activeSessionId;
    private string _activeDeviceId = string.Empty;

    private readonly HashSet<MouseButton> _brokerTrackedHeldButtons = new();
    private bool _hasUnresolvedElevatedCleanup;
    private bool _disposed;

    public BrokerFallbackInputAdapter(
        IInputInjector? standardInjector = null,
        Action<string>? logSink = null,
        IEsp32MouseMovementRouter? esp32MovementRouter = null)
    {
        _standardCoordinator = new InputRecoveryCoordinator(standardInjector ?? Win32InputInjector.Instance, logSink);
        _esp32MovementRouter = esp32MovementRouter;
        _logSink = logSink;
    }

    public ActiveInputBackend ActiveBackend
    {
        get { lock (_backendGate) return _activeBackend; }
    }

    public bool HasUnresolvedElevatedCleanup
    {
        get { lock (_backendGate) return _hasUnresolvedElevatedCleanup; }
    }

    public InputRecoveryCoordinator StandardCoordinator => _standardCoordinator;

    /// <summary>
    /// Activa el backend del broker previa reconciliación limpia del estado del backend estándar.
    /// </summary>
    public bool TryAttachBroker(IBrokerInputClient brokerClient)
    {
        lock (_backendGate)
        {
            if (_disposed || !brokerClient.IsConnected)
            {
                return false;
            }

            // Reconciliar estado del backend estándar antes de transferir autoridad al broker
            if (_activeSessionId > 0)
            {
                _standardCoordinator.EndSession(_activeSessionId);
            }
            if (_standardCoordinator.HasPendingCleanup)
            {
                _standardCoordinator.TryFlushPendingReleases("transición a broker");
                if (_standardCoordinator.HasPendingCleanup)
                {
                    _logSink?.Invoke("[FALLBACK] Transición al broker pospuesta: existen liberaciones estándar pendientes.");
                    return false;
                }
            }

            _brokerClient = brokerClient;
            _activeBackend = ActiveInputBackend.ElevatedBroker;
            _hasUnresolvedElevatedCleanup = false;
            _brokerTrackedHeldButtons.Clear();

            if (_activeSessionId > 0)
            {
                BrokerCallResult res = brokerClient.BeginSession(_activeSessionId, _activeDeviceId);
                if (res.Outcome != BrokerCallOutcome.Succeeded)
                {
                    FallbackToStandardLocked("fallo al iniciar sesión en broker", unresolvedCleanup: false);
                    return false;
                }
            }

            return true;
        }
    }

    /// <summary>
    /// Desacopla limpiamente el broker liberando antes botones/modificadores retenidos.
    /// </summary>
    public void DetachBrokerCleanly()
    {
        lock (_backendGate)
        {
            if (_activeBackend != ActiveInputBackend.ElevatedBroker || _brokerClient is null)
            {
                return;
            }

            bool unresolved = false;
            if (_brokerTrackedHeldButtons.Count > 0 || _activeSessionId > 0)
            {
                BrokerCallResult rel = _brokerClient.ReleaseAll(_activeSessionId);
                if (rel.Outcome != BrokerCallOutcome.Succeeded)
                {
                    unresolved = true;
                }
            }

            FallbackToStandardLocked("desacople explícito", unresolvedCleanup: unresolved);
        }
    }

    public void BeginSession(long sessionId, string deviceId)
    {
        lock (_backendGate)
        {
            _activeSessionId = sessionId;
            _activeDeviceId = deviceId;

            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is { IsConnected: true })
            {
                BrokerCallResult res = _brokerClient.BeginSession(sessionId, deviceId);
                if (res.Outcome == BrokerCallOutcome.Succeeded)
                {
                    _brokerTrackedHeldButtons.Clear();
                    return;
                }
                FallbackToStandardLocked("error BeginSession en broker", unresolvedCleanup: _brokerTrackedHeldButtons.Count > 0);
            }

            _standardCoordinator.BeginSession(sessionId);
        }
    }

    public void EndSession(long sessionId)
    {
        lock (_backendGate)
        {
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is { IsConnected: true })
            {
                BrokerCallResult res = _brokerClient.EndSession(sessionId);
                bool unresolved = res.Outcome != BrokerCallOutcome.Succeeded && _brokerTrackedHeldButtons.Count > 0;
                _brokerTrackedHeldButtons.Clear();
                if (unresolved)
                {
                    _hasUnresolvedElevatedCleanup = true;
                }
            }
            else
            {
                _standardCoordinator.EndSession(sessionId);
            }

            if (_activeSessionId == sessionId)
            {
                _activeSessionId = 0;
                _activeDeviceId = string.Empty;
            }

            _esp32MovementRouter?.ResetPendingMovement();
        }
    }

    public void AcknowledgeReconciliation()
    {
        lock (_backendGate)
        {
            _hasUnresolvedElevatedCleanup = false;
            _brokerTrackedHeldButtons.Clear();
        }
    }

    public InputInjectionResult MoveCursorRelative(long sessionId, int dx, int dy) =>
        MoveCursorRelative(sessionId, (double)dx, (double)dy);

    public InputInjectionResult MoveCursorRelative(long sessionId, double dx, double dy)
    {
        lock (_backendGate)
        {
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                int intDx = (int)Math.Truncate(dx);
                int intDy = (int)Math.Truncate(dy);
                BrokerCallResult res = _brokerClient.MoveCursorRelative(sessionId, intDx, intDy);
                if (res.Outcome == BrokerCallOutcome.Succeeded)
                    return new InputInjectionResult(res.AcceptedCount, res.ExpectedCount, 0);
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected)
                    return new InputInjectionResult(res.AcceptedCount, res.ExpectedCount, res.Win32Error);

                // BrokerUnavailable -> fallback limpio; AmbiguousTimeout -> transición sin reenviar este delta
                FallbackToStandardLocked($"MOVE {res.Outcome}", unresolvedCleanup: _brokerTrackedHeldButtons.Count > 0);
                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout)
                    return new InputInjectionResult(0, 1, 0);
            }

            // Optional Phase D.5.2.3 Stage B: exclusive ESP32-S3 physical HID mouse movement routing.
            // If accepted by the active ESP32 backend, Standard SendInput is NOT called (zero duplicate movement).
            // If inactive or in fallback, immediately falls through to Standard (zero dropped movement).
            if (_esp32MovementRouter is not null && _esp32MovementRouter.TryEnqueueMove(dx, dy))
            {
                return new InputInjectionResult(1, 1, 0);
            }

            return _standardCoordinator.MoveCursorRelative(sessionId, (int)Math.Truncate(dx), (int)Math.Truncate(dy));
        }
    }

    public InputInjectionResult ScrollVertical(long sessionId, int wheelDelta)
    {
        lock (_backendGate)
        {
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.ScrollVertical(sessionId, wheelDelta);
                if (res.Outcome == BrokerCallOutcome.Succeeded)
                    return new InputInjectionResult(res.AcceptedCount, res.ExpectedCount, 0);
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected)
                    return new InputInjectionResult(res.AcceptedCount, res.ExpectedCount, res.Win32Error);

                FallbackToStandardLocked($"SCROLL {res.Outcome}", unresolvedCleanup: _brokerTrackedHeldButtons.Count > 0);
                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout)
                    return new InputInjectionResult(0, 1, 0);
            }

            return _standardCoordinator.ScrollVertical(sessionId, wheelDelta);
        }
    }

    public bool MouseButtonOperation(long sessionId, MouseButton button, BrokerButtonOp op, out int win32Error)
    {
        lock (_backendGate)
        {
            win32Error = 0;

            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.MouseButtonOp(sessionId, button, op);
                win32Error = res.Win32Error;

                if (res.Outcome == BrokerCallOutcome.Succeeded)
                {
                    if (op == BrokerButtonOp.Down) _brokerTrackedHeldButtons.Add(button);
                    else if (op == BrokerButtonOp.Up) _brokerTrackedHeldButtons.Remove(button);
                    else _brokerTrackedHeldButtons.Clear();
                    return true;
                }

                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected)
                {
                    return false;
                }

                // AmbiguousTimeout o caída del broker:
                // NUNCA reenviar un Click o Down al backend estándar tras resultado ambiguo (evita clics duplicados)
                bool mayHaveLeftHeld = _brokerTrackedHeldButtons.Count > 0 || op is BrokerButtonOp.Down or BrokerButtonOp.Click;
                FallbackToStandardLocked($"BTN {button} {op} -> {res.Outcome}", unresolvedCleanup: mayHaveLeftHeld);

                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout)
                {
                    return false;
                }
            }

            // Si existe limpieza elevada sin reconciliar, bloquear nuevos DOWN/CLICK conflictivos hasta reconciliar
            if (_hasUnresolvedElevatedCleanup && op is BrokerButtonOp.Down or BrokerButtonOp.Click)
            {
                _logSink?.Invoke($"[FALLBACK] Operación {button} {op} bloqueada hasta reconciliar estado previo del broker.");
                return false;
            }

            return op switch
            {
                BrokerButtonOp.Down => _standardCoordinator.PressMouseButton(sessionId, button, out win32Error),
                BrokerButtonOp.Up => _standardCoordinator.ReleaseMouseButton(sessionId, button, out win32Error),
                _ => _standardCoordinator.ClickMouseButton(sessionId, button, out win32Error)
            };
        }
    }

    public bool SendAction(long sessionId, string actionCode, out uint accepted, out uint expected, out int win32Error)
    {
        lock (_backendGate)
        {
            accepted = 0;
            expected = 4;
            win32Error = 0;

            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.SendAction(sessionId, actionCode);
                accepted = res.AcceptedCount;
                expected = res.ExpectedCount;
                win32Error = res.Win32Error;
                if (res.Outcome == BrokerCallOutcome.Succeeded) return true;
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected) return false;

                FallbackToStandardLocked($"ACTION {actionCode} -> {res.Outcome}", unresolvedCleanup: true);
                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout) return false;
            }

            if (!WindowsKeyboardInjector.TryBuildActionSteps(actionCode, out KeyStrokeStep[] steps, out string label))
                return false;

            expected = (uint)steps.Length;
            return _standardCoordinator.SendKeySequence(sessionId, steps, label, out accepted, out expected, out win32Error);
        }
    }

    public bool SendVirtualKey(long sessionId, string keyCode, int modifierMask, out int win32Error)
    {
        lock (_backendGate)
        {
            win32Error = 0;
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.SendVirtualKey(sessionId, keyCode, modifierMask);
                win32Error = res.Win32Error;
                if (res.Outcome == BrokerCallOutcome.Succeeded) return true;
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected) return false;

                FallbackToStandardLocked($"KEY {keyCode} -> {res.Outcome}", unresolvedCleanup: modifierMask != 0 || _brokerTrackedHeldButtons.Count > 0);
                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout)
                {
                    return false; // Nunca duplicar pulsación de tecla tras resultado ambiguo
                }
            }

            return _standardCoordinator.SendVirtualKeyWithHeldAwareness(sessionId, keyCode, modifierMask, out win32Error);
        }
    }

    public bool SetHeldModifiers(long sessionId, int modifierMask, out int win32Error)
    {
        lock (_backendGate)
        {
            win32Error = 0;
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.SetHeldModifiers(sessionId, modifierMask);
                win32Error = res.Win32Error;
                if (res.Outcome == BrokerCallOutcome.Succeeded) return true;
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected) return false;
                FallbackToStandardLocked($"MOD {modifierMask} -> {res.Outcome}", unresolvedCleanup: modifierMask != 0 || _brokerTrackedHeldButtons.Count > 0);
            }
            return _standardCoordinator.SetHeldModifiers(sessionId, modifierMask, out win32Error);
        }
    }

    public bool SendUnicodeText(long sessionId, string text, out int win32Error)
    {
        lock (_backendGate)
        {
            win32Error = 0;
            if (_activeBackend == ActiveInputBackend.ElevatedBroker && _brokerClient is not null)
            {
                BrokerCallResult res = _brokerClient.SendUnicodeText(sessionId, text);
                win32Error = res.Win32Error;
                if (res.Outcome == BrokerCallOutcome.Succeeded) return true;
                if (res.Outcome == BrokerCallOutcome.ConfirmedRejected) return false;

                FallbackToStandardLocked($"TEXT -> {res.Outcome}", unresolvedCleanup: _brokerTrackedHeldButtons.Count > 0);
                if (res.Outcome == BrokerCallOutcome.AmbiguousTimeout)
                {
                    return false; // Nunca duplicar texto tras resultado ambiguo
                }
            }

            return _standardCoordinator.SendUnicodeText(sessionId, text, out _, out _, out win32Error);
        }
    }

    private void FallbackToStandardLocked(string reason, bool unresolvedCleanup)
    {
        _activeBackend = ActiveInputBackend.Standard;
        _brokerClient = null;
        if (unresolvedCleanup)
        {
            _hasUnresolvedElevatedCleanup = true;
        }
        _brokerTrackedHeldButtons.Clear();

        if (_activeSessionId > 0)
        {
            _standardCoordinator.BeginSession(_activeSessionId);
        }

        _logSink?.Invoke($"[FALLBACK] Cambio a backend estándar ({reason}). Limpieza elevada pendiente={_hasUnresolvedElevatedCleanup}.");
    }

    public void Dispose()
    {
        lock (_backendGate)
        {
            if (_disposed) return;
            _disposed = true;
            _brokerClient = null;
            _standardCoordinator.Dispose();
        }
    }
}
