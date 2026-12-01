using System.Diagnostics;

namespace AndroidRemote.Receiver.Input;

/// <summary>
/// Clave única de una tecla o modificador sintético pendiente de liberación (KEYUP).
/// </summary>
public readonly record struct PendingKeyRelease(ushort VirtualKey, bool Extended);

/// <summary>
/// Instantánea de solo lectura del estado de seguimiento y recuperación de entrada.
/// </summary>
public readonly record struct InputRecoverySnapshot(
    long ActiveSessionId,
    int DesiredHeldMouseCount,
    int SubmittedHeldMouseCount,
    int PendingMouseReleaseCount,
    int PendingKeyReleaseCount,
    bool IsRecoveryWorkerRunning,
    int TotalRecoveryAttempts,
    int TotalRecoveredReleases);

/// <summary>
/// Coordinador serializado de estado de entrada sintética y recuperación diferida (Fase D.2.1).
/// - Distingue estado remoto deseado, eventos sintéticos aceptados por SendInput y obligaciones
///   pendientes de liberación (UP / KEYUP).
/// - Nunca reenvía DOWN fallidos, clics obsoletos, arrastres previos ni texto fallido.
/// - Solo libera botones/teclas sintéticos efectivamente enviados por AndroidRemote.
/// - Evita bucles activos (busy loops) y trabajadores duplicados mediante reintentos acotados
///   con retroceso exponencial más recuperación oportunista tras cualquier SendInput exitoso.
/// </summary>
public sealed class InputRecoveryCoordinator : IDisposable
{
    public const int DefaultMaxRecoveryAttempts = 12;

    private static readonly TimeSpan[] DefaultRetryBackoff =
    {
        TimeSpan.FromMilliseconds(150),
        TimeSpan.FromMilliseconds(250),
        TimeSpan.FromMilliseconds(400),
        TimeSpan.FromMilliseconds(750),
        TimeSpan.FromMilliseconds(1000)
    };

    private readonly IInputInjector _injector;
    private readonly Action<string>? _logSink;
    private readonly TimeSpan[] _retryBackoff;
    private readonly int _maxRecoveryAttempts;
    private readonly object _stateGate = new();

    private readonly HashSet<MouseButton> _desiredHeldButtons = new();
    private readonly HashSet<MouseButton> _submittedHeldButtons = new();
    private readonly HashSet<MouseButton> _pendingMouseReleases = new();
    private readonly List<PendingKeyRelease> _pendingKeyReleases = new();
    private int _submittedHeldModifierMask;

    private long _activeSessionId;
    private bool _recoveryWorkerRunning;
    private int _recoveryAttemptsInCurrentBurst;
    private int _totalRecoveryAttempts;
    private int _totalRecoveredReleases;
    private bool _disposed;
    private readonly CancellationTokenSource _disposeCts = new();

    // Limitador de logs diagnósticos para evitar saturar la GUI
    private long _lastDiagLogTicks;
    private static readonly long MinDiagLogIntervalTicks = Stopwatch.Frequency / 4; // 250 ms

    public InputRecoveryCoordinator(
        IInputInjector? injector = null,
        Action<string>? logSink = null,
        TimeSpan[]? retryBackoff = null,
        int maxRecoveryAttempts = DefaultMaxRecoveryAttempts)
    {
        _injector = injector ?? Win32InputInjector.Instance;
        _logSink = logSink;
        _retryBackoff = (retryBackoff is { Length: > 0 }) ? retryBackoff : DefaultRetryBackoff;
        _maxRecoveryAttempts = Math.Max(1, maxRecoveryAttempts);
    }

    public bool IsMouseButtonSubmittedHeld(MouseButton button)
    {
        lock (_stateGate)
        {
            return _submittedHeldButtons.Contains(button);
        }
    }

    public bool IsMouseButtonDesiredHeld(MouseButton button)
    {
        lock (_stateGate)
        {
            return _desiredHeldButtons.Contains(button);
        }
    }

    public bool HasPendingMouseRelease(MouseButton button)
    {
        lock (_stateGate)
        {
            return _pendingMouseReleases.Contains(button);
        }
    }

    public int SubmittedHeldModifierMask
    {
        get
        {
            lock (_stateGate)
            {
                return _submittedHeldModifierMask;
            }
        }
    }

    public bool HasPendingCleanup
    {
        get
        {
            lock (_stateGate)
            {
                return _pendingMouseReleases.Count > 0 || _pendingKeyReleases.Count > 0;
            }
        }
    }

    public InputRecoverySnapshot GetSnapshot()
    {
        lock (_stateGate)
        {
            return new InputRecoverySnapshot(
                ActiveSessionId: _activeSessionId,
                DesiredHeldMouseCount: _desiredHeldButtons.Count,
                SubmittedHeldMouseCount: _submittedHeldButtons.Count,
                PendingMouseReleaseCount: _pendingMouseReleases.Count,
                PendingKeyReleaseCount: _pendingKeyReleases.Count,
                IsRecoveryWorkerRunning: _recoveryWorkerRunning,
                TotalRecoveryAttempts: _totalRecoveryAttempts,
                TotalRecoveredReleases: _totalRecoveredReleases);
        }
    }

    /// <summary>
    /// Inicia una nueva sesión autenticada exclusiva. Limpia el estado deseado anterior e intenta
    /// resolver liberaciones pendientes heredadas sin recrear arrastres ni clics previos.
    /// </summary>
    public void BeginSession(long sessionId)
    {
        lock (_stateGate)
        {
            if (_disposed) return;
            _activeSessionId = sessionId;
            _desiredHeldButtons.Clear();

            // Si quedaron botones retenidos de una sesión previa cerrada abruptamente, pasarlos a liberación pendiente
            foreach (MouseButton leftover in _submittedHeldButtons)
            {
                _pendingMouseReleases.Add(leftover);
            }
            _submittedHeldButtons.Clear();

            if (_submittedHeldModifierMask != 0)
            {
                foreach (var (_, vk, ext) in WindowsKeyboardInjector.GetModifierKeysForMask(_submittedHeldModifierMask))
                {
                    AddPendingKeyReleaseLocked(new PendingKeyRelease(vk, ext));
                }
                _submittedHeldModifierMask = 0;
            }

            FlushPendingReleasesLocked(triggerLabel: "inicio de sesión");
            EnsureRecoveryWorkerLocked();
        }
    }

    /// <summary>
    /// Libera todos los botones sintéticos retenidos de la sesión indicada.
    /// Si otra sesión ya asumió la propiedad exclusiva, la limpieza tardía se ignora por seguridad.
    /// </summary>
    public int EndSession(long sessionId)
    {
        lock (_stateGate)
        {
            if (sessionId != 0 && _activeSessionId != 0 && sessionId != _activeSessionId)
            {
                return 0;
            }

            _desiredHeldButtons.Clear();
            int releasedCount = 0;

            foreach (MouseButton held in _submittedHeldButtons.ToArray())
            {
                _submittedHeldButtons.Remove(held);
                InputInjectionResult res = _injector.SetMouseButton(held, down: false);
                if (res.FullSuccess)
                {
                    _pendingMouseReleases.Remove(held);
                    releasedCount++;
                }
                else
                {
                    _pendingMouseReleases.Add(held);
                    LogBounded($"[ENTRADA] No se pudo liberar botón {held} al cerrar sesión (err={res.Win32Error}); queda pendiente de recuperación.");
                }
            }

            if (_submittedHeldModifierMask != 0)
            {
                int leftoverMask = _submittedHeldModifierMask;
                _submittedHeldModifierMask = 0;
                KeyStrokeStep[] releaseSteps = WindowsKeyboardInjector.BuildModifierTransitionSteps(leftoverMask, 0);
                if (releaseSteps.Length > 0)
                {
                    InputInjectionResult modRes = _injector.SendKeySteps(releaseSteps);
                    int accepted = (int)Math.Min(modRes.AcceptedCount, (uint)releaseSteps.Length);
                    releasedCount += accepted;
                    for (int i = accepted; i < releaseSteps.Length; i++)
                    {
                        AddPendingKeyReleaseLocked(new PendingKeyRelease(releaseSteps[i].VirtualKey, releaseSteps[i].Extended));
                    }
                }
            }

            releasedCount += FlushPendingReleasesLocked(triggerLabel: "cierre de sesión");

            if (_activeSessionId == sessionId)
            {
                _activeSessionId = 0;
            }

            EnsureRecoveryWorkerLocked();
            return releasedCount;
        }
    }

    /// <summary>
    /// Movimiento relativo del cursor. Si hay éxito y existen liberaciones pendientes previas,
    /// aprovecha la ventana desbloqueada para drenar las liberaciones pendientes.
    /// </summary>
    public InputInjectionResult MoveCursorRelative(long sessionId, int dx, int dy)
    {
        if (dx == 0 && dy == 0)
        {
            return new InputInjectionResult(0, 0, 0);
        }

        // Ruta rápida sin bloqueo innecesario cuando no hay liberaciones pendientes
        InputInjectionResult result = _injector.MoveCursorRelative(dx, dy);
        if (result.FullSuccess && HasPendingCleanup)
        {
            lock (_stateGate)
            {
                if (!_disposed && (_activeSessionId == 0 || sessionId == _activeSessionId))
                {
                    FlushPendingReleasesLocked(triggerLabel: "actividad de puntero");
                }
            }
        }
        return result;
    }

    /// <summary>
    /// Desplazamiento vertical de rueda.
    /// </summary>
    public InputInjectionResult ScrollVertical(long sessionId, int wheelDelta)
    {
        if (wheelDelta == 0)
        {
            return new InputInjectionResult(0, 0, 0);
        }

        InputInjectionResult result = _injector.ScrollVertical(wheelDelta);
        if (result.FullSuccess && HasPendingCleanup)
        {
            lock (_stateGate)
            {
                if (!_disposed && (_activeSessionId == 0 || sessionId == _activeSessionId))
                {
                    FlushPendingReleasesLocked(triggerLabel: "actividad de desplazamiento");
                }
            }
        }
        return result;
    }

    /// <summary>
    /// Pulsa un botón sintético del mouse. Si DOWN falla, NO se marca como retenido ni se reenvía luego.
    /// </summary>
    public bool PressMouseButton(long sessionId, MouseButton button, out int win32Error)
    {
        lock (_stateGate)
        {
            win32Error = 0;
            if (_disposed || !IsSessionAuthorizedLocked(sessionId))
            {
                return false;
            }

            // Resolver liberaciones pendientes antes de iniciar una nueva pulsación sintética
            FlushPendingReleasesLocked(triggerLabel: "pre-pulsación");

            // Exclusividad mutua: liberar cualquier otro botón retenido antes de pulsar el nuevo
            foreach (MouseButton other in _submittedHeldButtons.ToArray())
            {
                if (other == button) continue;
                _submittedHeldButtons.Remove(other);
                _desiredHeldButtons.Remove(other);
                InputInjectionResult relRes = _injector.SetMouseButton(other, down: false);
                if (!relRes.FullSuccess)
                {
                    _pendingMouseReleases.Add(other);
                    LogBounded($"[ENTRADA] Fallo al liberar botón previo {other} antes de pulsar {button} (err={relRes.Win32Error}); queda pendiente.");
                }
            }

            // Si este mismo botón todavía tiene un UP pendiente sin resolver, no emitir un DOWN conflictivo
            if (_pendingMouseReleases.Contains(button))
            {
                EnsureRecoveryWorkerLocked();
                LogBounded($"[ENTRADA] Pulsación {button} omitida: aún existe liberación UP pendiente sin confirmar.");
                return false;
            }

            _desiredHeldButtons.Add(button);
            InputInjectionResult downRes = _injector.SetMouseButton(button, down: true);
            win32Error = downRes.Win32Error;

            if (downRes.FullSuccess)
            {
                _submittedHeldButtons.Add(button);
                return true;
            }

            // DOWN falló: no marcar como enviado en Windows ni reintentar automáticamente el DOWN
            _desiredHeldButtons.Remove(button);
            _submittedHeldButtons.Remove(button);
            LogBounded($"[ENTRADA] Fallo al inyectar botón {button} DOWN (accepted={downRes.AcceptedCount}/1, err={downRes.Win32Error}).");
            return false;
        }
    }

    /// <summary>
    /// Suelta un botón sintético del mouse. Si UP falla tras un DOWN aceptado, conserva la obligación
    /// en _pendingMouseReleases y activa el trabajador de recuperación acotada.
    /// </summary>
    public bool ReleaseMouseButton(long sessionId, MouseButton button, out int win32Error)
    {
        lock (_stateGate)
        {
            win32Error = 0;
            if (_disposed || !IsSessionAuthorizedLocked(sessionId))
            {
                return false;
            }

            _desiredHeldButtons.Remove(button);
            bool hadSubmittedDown = _submittedHeldButtons.Contains(button);
            bool hadPendingUp = _pendingMouseReleases.Contains(button);

            // Solo inyectar UP si AndroidRemote efectivamente sometió un DOWN o tiene un UP pendiente
            if (!hadSubmittedDown && !hadPendingUp)
            {
                return true;
            }

            InputInjectionResult upRes = _injector.SetMouseButton(button, down: false);
            win32Error = upRes.Win32Error;

            if (upRes.FullSuccess)
            {
                _submittedHeldButtons.Remove(button);
                _pendingMouseReleases.Remove(button);
                return true;
            }

            // UP falló: conservar obligación de liberación pendiente (nunca borrar en silencio)
            _submittedHeldButtons.Remove(button);
            _pendingMouseReleases.Add(button);
            LogBounded($"[ENTRADA] Fallo al inyectar botón {button} UP (accepted={upRes.AcceptedCount}/1, err={upRes.Win32Error}); recuperación diferida programada.");
            EnsureRecoveryWorkerLocked();
            return false;
        }
    }

    /// <summary>
    /// Ejecuta un clic (DOWN + UP) verificando ambos resultados por separado.
    /// - Si DOWN falla: aborta sin enviar UP y sin reenviar el clic luego.
    /// - Si DOWN triunfa y UP falla: registra liberación UP pendiente (nunca repite el clic).
    /// </summary>
    public bool ClickMouseButton(long sessionId, MouseButton button, out int win32Error)
    {
        lock (_stateGate)
        {
            win32Error = 0;
            if (_disposed || !IsSessionAuthorizedLocked(sessionId))
            {
                return false;
            }

            FlushPendingReleasesLocked(triggerLabel: "pre-clic");

            // Liberar botones previamente retenidos antes del clic
            foreach (MouseButton held in _submittedHeldButtons.ToArray())
            {
                _submittedHeldButtons.Remove(held);
                _desiredHeldButtons.Remove(held);
                InputInjectionResult rel = _injector.SetMouseButton(held, down: false);
                if (!rel.FullSuccess)
                {
                    _pendingMouseReleases.Add(held);
                    LogBounded($"[ENTRADA] Fallo al liberar botón retenido {held} antes de clic {button} (err={rel.Win32Error}).");
                }
            }

            if (_pendingMouseReleases.Contains(button))
            {
                EnsureRecoveryWorkerLocked();
                LogBounded($"[ENTRADA] Clic {button} omitido: liberación UP pendiente sin resolver.");
                return false;
            }

            InputInjectionResult downRes = _injector.SetMouseButton(button, down: true);
            if (!downRes.FullSuccess)
            {
                win32Error = downRes.Win32Error;
                LogBounded($"[ENTRADA] Fallo al inyectar clic {button} DOWN (accepted={downRes.AcceptedCount}/1, err={downRes.Win32Error}).");
                return false;
            }

            InputInjectionResult upRes = _injector.SetMouseButton(button, down: false);
            if (upRes.FullSuccess)
            {
                return true;
            }

            // DOWN fue aceptado pero UP falló: conservar obligación de liberación UP pendiente
            win32Error = upRes.Win32Error;
            _pendingMouseReleases.Add(button);
            LogBounded($"[ENTRADA] Clic {button}: DOWN aceptado pero UP falló (err={upRes.Win32Error}); recuperación de UP programada.");
            EnsureRecoveryWorkerLocked();
            return false;
        }
    }

    /// <summary>
    /// Updates persistent held physical keyboard modifiers (Ctrl/Alt/Shift/Win) using exact
    /// differential KEY_DOWN / KEY_UP transitions (Phase D.5.1.2).
    /// </summary>
    public bool SetHeldModifiers(long sessionId, int targetModifierMask, out int win32Error)
    {
        lock (_stateGate)
        {
            win32Error = 0;
            if (_disposed || !IsSessionAuthorizedLocked(sessionId))
            {
                return false;
            }

            int sanitized = targetModifierMask & 0x0F;
            if (sanitized == _submittedHeldModifierMask)
            {
                return true;
            }

            FlushPendingReleasesLocked(triggerLabel: "pre-modificador");

            int prev = _submittedHeldModifierMask;
            int toPress = sanitized & ~prev;
            int toRelease = prev & ~sanitized;

            var pressKeys = WindowsKeyboardInjector.GetModifierKeysForMask(toPress);
            var releaseKeys = WindowsKeyboardInjector.GetModifierKeysForMask(toRelease);
            Array.Reverse(releaseKeys);

            var orderedOps = new List<(int Bit, KeyStrokeStep Step)>(pressKeys.Length + releaseKeys.Length);
            foreach (var (bit, vk, ext) in pressKeys)
            {
                orderedOps.Add((bit, new KeyStrokeStep(vk, KeyUp: false, Extended: ext)));
            }
            foreach (var (bit, vk, ext) in releaseKeys)
            {
                orderedOps.Add((bit, new KeyStrokeStep(vk, KeyUp: true, Extended: ext)));
            }

            KeyStrokeStep[] steps = orderedOps.Select(o => o.Step).ToArray();
            InputInjectionResult res = _injector.SendKeySteps(steps);
            win32Error = res.Win32Error;

            int accepted = (int)Math.Min(res.AcceptedCount, (uint)orderedOps.Count);
            for (int i = 0; i < accepted; i++)
            {
                var (bit, step) = orderedOps[i];
                if (step.KeyUp)
                {
                    _submittedHeldModifierMask &= ~bit;
                }
                else
                {
                    _submittedHeldModifierMask |= bit;
                }
            }

            // Any failed KEY_UP must be queued for deferred recovery so modifiers never stay stuck
            bool queuedPending = false;
            for (int i = accepted; i < orderedOps.Count; i++)
            {
                var (bit, step) = orderedOps[i];
                if (step.KeyUp)
                {
                    _submittedHeldModifierMask &= ~bit;
                    AddPendingKeyReleaseLocked(new PendingKeyRelease(step.VirtualKey, step.Extended));
                    queuedPending = true;
                }
            }

            if (queuedPending)
            {
                EnsureRecoveryWorkerLocked();
            }

            return res.FullSuccess;
        }
    }

    /// <summary>
    /// Sends a virtual keystroke while respecting already-held physical modifiers in
    /// [_submittedHeldModifierMask] so held Ctrl/Shift keys are never duplicated or prematurely released.
    /// </summary>
    public bool SendVirtualKeyWithHeldAwareness(
        long sessionId,
        string keyCode,
        int requestedModifierMask,
        out int win32Error)
    {
        int extraMask;
        lock (_stateGate)
        {
            extraMask = (requestedModifierMask & 0x0F) & ~_submittedHeldModifierMask;
        }

        if (!WindowsKeyboardInjector.TryBuildVirtualKeySteps(keyCode, extraMask, out var steps))
        {
            win32Error = 0;
            return false;
        }

        return SendKeySequence(sessionId, steps, $"KEY {keyCode}", out _, out _, out win32Error);
    }

    /// <summary>
    /// Envía una secuencia atómica de pasos de teclado (atajo o tecla virtual con modificadores).
    /// Ante envío parcial, intenta liberación inmediata en orden inverso de todas las teclas/modificadores
    /// que recibieron DOWN sin su correspondiente UP; si esa liberación falla, la conserva como pendiente.
    /// Nunca reenvía atajos ni teclas DOWN fallidas.
    /// </summary>
    public bool SendKeySequence(
        long sessionId,
        KeyStrokeStep[] steps,
        string actionLabel,
        out uint acceptedCount,
        out uint expectedCount,
        out int win32Error)
    {
        lock (_stateGate)
        {
            acceptedCount = 0;
            expectedCount = (uint)steps.Length;
            win32Error = 0;

            if (_disposed || !IsSessionAuthorizedLocked(sessionId) || steps.Length == 0)
            {
                return false;
            }

            FlushPendingReleasesLocked(triggerLabel: "pre-teclado");

            InputInjectionResult res = _injector.SendKeySteps(steps);
            acceptedCount = res.AcceptedCount;
            win32Error = res.Win32Error;

            if (res.FullSuccess)
            {
                return true;
            }

            LogBounded($"[TECLADO] Fallo/parcial en {actionLabel} (accepted={res.AcceptedCount}/{res.ExpectedCount}, err={res.Win32Error}).");

            if (res.PartialSuccess)
            {
                // Calcular exactamente qué teclas recibieron DOWN dentro de los primeros AcceptedCount pasos
                // sin haber recibido su correspondiente UP.
                var unmatchedDowns = ComputeUnmatchedKeyDowns(steps, (int)res.AcceptedCount);
                if (unmatchedDowns.Count > 0)
                {
                    // Liberación inmediata en orden inverso (tecla principal -> modificadores)
                    var immediateReleaseSteps = new KeyStrokeStep[unmatchedDowns.Count];
                    for (int i = 0; i < unmatchedDowns.Count; i++)
                    {
                        immediateReleaseSteps[i] = new KeyStrokeStep(unmatchedDowns[i].VirtualKey, KeyUp: true, unmatchedDowns[i].Extended);
                    }

                    InputInjectionResult recRes = _injector.SendKeySteps(immediateReleaseSteps);
                    if (recRes.FullSuccess)
                    {
                        _totalRecoveredReleases += unmatchedDowns.Count;
                        LogBounded($"[TECLADO] Recuperación inmediata exitosa en {actionLabel} ({recRes.AcceptedCount}/{recRes.ExpectedCount} KEYUP).");
                    }
                    else
                    {
                        int acceptedUp = (int)Math.Min(recRes.AcceptedCount, (uint)unmatchedDowns.Count);
                        _totalRecoveredReleases += acceptedUp;
                        for (int i = acceptedUp; i < unmatchedDowns.Count; i++)
                        {
                            AddPendingKeyReleaseLocked(unmatchedDowns[i]);
                        }
                        LogBounded($"[TECLADO] Recuperación inmediata incompleta en {actionLabel} ({recRes.AcceptedCount}/{recRes.ExpectedCount}, err={recRes.Win32Error}); quedan {_pendingKeyReleases.Count} tecla(s) pendientes.");
                        EnsureRecoveryWorkerLocked();
                    }
                }
            }

            return false;
        }
    }

    /// <summary>
    /// Envía texto Unicode (KEYEVENTF_UNICODE). Nunca registra el texto escrito ni reenvía texto fallido.
    /// </summary>
    public bool SendUnicodeText(
        long sessionId,
        string text,
        out uint acceptedCount,
        out uint expectedCount,
        out int win32Error)
    {
        lock (_stateGate)
        {
            acceptedCount = 0;
            expectedCount = 0;
            win32Error = 0;

            if (_disposed || !IsSessionAuthorizedLocked(sessionId))
            {
                return false;
            }

            if (string.IsNullOrEmpty(text))
            {
                return true;
            }

            FlushPendingReleasesLocked(triggerLabel: "pre-unicode");

            InputInjectionResult res = _injector.SendUnicodeText(text);
            acceptedCount = res.AcceptedCount;
            expectedCount = res.ExpectedCount;
            win32Error = res.Win32Error;

            if (!res.FullSuccess)
            {
                LogBounded($"[TECLADO] Error al insertar texto Unicode (accepted={res.AcceptedCount}/{res.ExpectedCount}, err={res.Win32Error}).");
                return false;
            }

            return true;
        }
    }

    /// <summary>
    /// Ejecuta un intento explícito y serializado de drenar todas las liberaciones pendientes.
    /// Útil para pruebas deterministas y recuperación oportunista.
    /// </summary>
    public int TryFlushPendingReleases(string triggerLabel = "manual")
    {
        lock (_stateGate)
        {
            if (_disposed) return 0;
            return FlushPendingReleasesLocked(triggerLabel);
        }
    }

    internal static List<PendingKeyRelease> ComputeUnmatchedKeyDowns(KeyStrokeStep[] steps, int acceptedCount)
    {
        var openStack = new List<PendingKeyRelease>();
        int limit = Math.Min(acceptedCount, steps.Length);
        for (int i = 0; i < limit; i++)
        {
            KeyStrokeStep step = steps[i];
            var key = new PendingKeyRelease(step.VirtualKey, step.Extended);
            if (!step.KeyUp)
            {
                openStack.Add(key);
            }
            else
            {
                // Cerrar la coincidencia más reciente de esta tecla
                for (int j = openStack.Count - 1; j >= 0; j--)
                {
                    if (openStack[j] == key)
                    {
                        openStack.RemoveAt(j);
                        break;
                    }
                }
            }
        }

        // Devolver en orden inverso (LIFO: primero tecla principal, luego modificadores)
        openStack.Reverse();
        return openStack;
    }

    private bool IsSessionAuthorizedLocked(long sessionId) =>
        _activeSessionId == 0 || sessionId == _activeSessionId;

    private void AddPendingKeyReleaseLocked(PendingKeyRelease pending)
    {
        if (!_pendingKeyReleases.Contains(pending))
        {
            _pendingKeyReleases.Add(pending);
        }
    }

    private int FlushPendingReleasesLocked(string triggerLabel)
    {
        if (_pendingMouseReleases.Count == 0 && _pendingKeyReleases.Count == 0)
        {
            return 0;
        }

        int recoveredNow = 0;

        foreach (MouseButton btn in _pendingMouseReleases.ToArray())
        {
            InputInjectionResult res = _injector.SetMouseButton(btn, down: false);
            if (res.FullSuccess)
            {
                _pendingMouseReleases.Remove(btn);
                recoveredNow++;
                _totalRecoveredReleases++;
            }
        }

        if (_pendingKeyReleases.Count > 0)
        {
            var remaining = new List<PendingKeyRelease>();
            foreach (PendingKeyRelease key in _pendingKeyReleases)
            {
                var step = new[] { new KeyStrokeStep(key.VirtualKey, KeyUp: true, key.Extended) };
                InputInjectionResult res = _injector.SendKeySteps(step);
                if (res.FullSuccess)
                {
                    recoveredNow++;
                    _totalRecoveredReleases++;
                }
                else
                {
                    remaining.Add(key);
                }
            }
            _pendingKeyReleases.Clear();
            _pendingKeyReleases.AddRange(remaining);
        }

        if (recoveredNow > 0)
        {
            int left = _pendingMouseReleases.Count + _pendingKeyReleases.Count;
            _recoveryAttemptsInCurrentBurst = 0;
            LogBounded($"[ENTRADA] Recuperación exitosa ({triggerLabel}): {recoveredNow} liberación(es) completada(s), {left} pendiente(s).");
        }

        return recoveredNow;
    }

    private void EnsureRecoveryWorkerLocked()
    {
        if (_disposed || _recoveryWorkerRunning)
        {
            return;
        }

        if (_pendingMouseReleases.Count == 0 && _pendingKeyReleases.Count == 0)
        {
            return;
        }

        _recoveryWorkerRunning = true;
        _recoveryAttemptsInCurrentBurst = 0;
        _ = Task.Run(RunBoundedRecoveryLoopAsync);
    }

    private async Task RunBoundedRecoveryLoopAsync()
    {
        CancellationToken ct = _disposeCts.Token;
        try
        {
            while (!ct.IsCancellationRequested)
            {
                TimeSpan delay;
                lock (_stateGate)
                {
                    if (_disposed || (_pendingMouseReleases.Count == 0 && _pendingKeyReleases.Count == 0))
                    {
                        _recoveryWorkerRunning = false;
                        return;
                    }

                    if (_recoveryAttemptsInCurrentBurst >= _maxRecoveryAttempts)
                    {
                        int pendingCount = _pendingMouseReleases.Count + _pendingKeyReleases.Count;
                        _recoveryWorkerRunning = false;
                        LogImmediate($"[ENTRADA] Recuperación en pausa tras {_maxRecoveryAttempts} intentos acotados: {pendingCount} liberación(es) pendiente(s) se completarán automáticamente al restablecerse la inyección.");
                        return;
                    }

                    int idx = Math.Min(_recoveryAttemptsInCurrentBurst, _retryBackoff.Length - 1);
                    delay = _retryBackoff[idx];
                }

                await Task.Delay(delay, ct).ConfigureAwait(false);

                lock (_stateGate)
                {
                    if (_disposed || (_pendingMouseReleases.Count == 0 && _pendingKeyReleases.Count == 0))
                    {
                        _recoveryWorkerRunning = false;
                        return;
                    }

                    _recoveryAttemptsInCurrentBurst++;
                    _totalRecoveryAttempts++;
                    FlushPendingReleasesLocked(triggerLabel: $"reintento #{_recoveryAttemptsInCurrentBurst}");

                    if (_pendingMouseReleases.Count == 0 && _pendingKeyReleases.Count == 0)
                    {
                        _recoveryWorkerRunning = false;
                        return;
                    }
                }
            }
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            lock (_stateGate)
            {
                _recoveryWorkerRunning = false;
            }
        }
    }

    private void LogBounded(string message)
    {
        if (_logSink is null) return;
        long now = Stopwatch.GetTimestamp();
        if (now - _lastDiagLogTicks < MinDiagLogIntervalTicks) return;
        _lastDiagLogTicks = now;
        _logSink(message);
    }

    private void LogImmediate(string message) => _logSink?.Invoke(message);

    public void Dispose()
    {
        lock (_stateGate)
        {
            if (_disposed) return;
            _disposed = true;
            _disposeCts.Cancel();

            // Último intento síncrono acotado al salir del receptor
            foreach (MouseButton held in _submittedHeldButtons)
            {
                _pendingMouseReleases.Add(held);
            }
            _submittedHeldButtons.Clear();
            _desiredHeldButtons.Clear();

            FlushPendingReleasesLocked(triggerLabel: "salida del receptor");

            int unresolved = _pendingMouseReleases.Count + _pendingKeyReleases.Count;
            if (unresolved > 0)
            {
                LogImmediate($"[ENTRADA] El receptor finalizó con {unresolved} liberación(es) sintética(s) sin confirmar debido a restricciones de entrada de Windows.");
            }
        }
        _disposeCts.Dispose();
    }
}
