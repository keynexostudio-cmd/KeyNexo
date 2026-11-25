using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;

namespace AndroidRemote.Receiver.Services;

public enum PairingUiState
{
    Inactive,
    WaitingForClient,
    PendingLocalApproval,
    Committed,
    Expired,
    Cancelled
}

public sealed record PairingStatusSnapshot(
    PairingUiState State,
    string? ActiveCode,
    int RemainingSeconds,
    int AttemptsRemaining,
    int ConfiguredDurationSeconds,
    string? PendingDeviceName,
    string? PendingTransactionId,
    string? StatusMessage);

/// <summary>
/// Manages the 3-digit J-PAKE pairing activation, monotonic expiration, global 3-attempt budget
/// (consumed atomically BEFORE releasing any password-dependent message), and local Windows approval.
/// Never logs or persists the 3-digit code.
/// </summary>
public sealed class PairingSessionManager
{
    public const int DefaultDurationSeconds = 120;
    public const int MaxAttempts = 3;

    private readonly object _sync = new();
    private readonly SemaphoreSlim _transactionGate = new(1, 1);
    private readonly Action<string>? _logSink;
    private readonly Func<long> _monotonicTickProvider;
    private readonly long _monotonicTickFrequency;

    private int _configuredDurationSeconds = DefaultDurationSeconds;
    private PairingUiState _state = PairingUiState.Inactive;
    private string? _pairingSessionId;
    private char[]? _codeChars;
    private long _expiresAtMonotonicTicks;
    private int _attemptsUsed;
    private string? _statusMessage;

    // Pending local approval state
    private string? _pendingTxId;
    private string? _pendingDeviceName;
    private TaskCompletionSource<bool>? _approvalTcs;

    public PairingSessionManager(
        Action<string>? logSink = null,
        Func<long>? monotonicTickProvider = null,
        long? monotonicTickFrequency = null)
    {
        _logSink = logSink;
        _monotonicTickProvider = monotonicTickProvider ?? Stopwatch.GetTimestamp;
        _monotonicTickFrequency = monotonicTickFrequency is > 0 ? monotonicTickFrequency.Value : Stopwatch.Frequency;
    }

    public SemaphoreSlim TransactionGate => _transactionGate;

    public int ConfiguredDurationSeconds
    {
        get { lock (_sync) return _configuredDurationSeconds; }
        set
        {
            int valid = value is 60 or 120 or 180 ? value : DefaultDurationSeconds;
            lock (_sync) _configuredDurationSeconds = valid;
        }
    }

    public PairingStatusSnapshot StartNewPairingSession() =>
        StartNewPairingSessionCore(TimeSpan.FromSeconds(_configuredDurationSeconds));

    internal PairingStatusSnapshot StartNewPairingSessionWithCustomDurationForTest(TimeSpan duration) =>
        StartNewPairingSessionCore(duration);

    private PairingStatusSnapshot StartNewPairingSessionCore(TimeSpan duration)
    {
        lock (_sync)
        {
            ClearSecretsLocked();
            CancelPendingApprovalLocked();

            string code = RandomNumberGenerator.GetInt32(0, 1000).ToString("D3");
            _codeChars = code.ToCharArray();
            _pairingSessionId = Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
            _attemptsUsed = 0;
            _expiresAtMonotonicTicks = _monotonicTickProvider() + (long)(duration.TotalSeconds * _monotonicTickFrequency);
            _state = PairingUiState.WaitingForClient;
            _statusMessage = null;

            _logSink?.Invoke($"[VINCULACIÓN] Sesión de vinculación activada ({duration.TotalSeconds:0.#} s, máx. {MaxAttempts} intentos).");
            return BuildSnapshotLocked();
        }
    }

    public void CancelPairingSession(string? reason = null)
    {
        lock (_sync)
        {
            bool wasActive = _state is PairingUiState.WaitingForClient or PairingUiState.PendingLocalApproval;
            ClearSecretsLocked();
            CancelPendingApprovalLocked();
            _state = PairingUiState.Cancelled;
            _statusMessage = reason;
            if (wasActive)
            {
                _logSink?.Invoke("[VINCULACIÓN] Sesión de vinculación cancelada.");
            }
        }
    }

    public void MarkPairingCommitted(string deviceName)
    {
        lock (_sync)
        {
            ClearSecretsLocked();
            _pendingTxId = null;
            _pendingDeviceName = null;
            _approvalTcs = null;
            _state = PairingUiState.Committed;
            _statusMessage = deviceName;
        }
    }

    public bool TryGetActiveSessionInfo(out string pairingSessionId, out string failReason)
    {
        lock (_sync)
        {
            CheckExpirationLocked();
            if (_state != PairingUiState.WaitingForClient || _pairingSessionId is null || _codeChars is null)
            {
                pairingSessionId = string.Empty;
                failReason = _state == PairingUiState.Expired ? "EXPIRED" : "NOT_ENABLED";
                return false;
            }

            if (_attemptsUsed >= MaxAttempts)
            {
                InvalidateExhaustedLocked();
                pairingSessionId = string.Empty;
                failReason = "ATTEMPTS_EXHAUSTED";
                return false;
            }

            pairingSessionId = _pairingSessionId;
            failReason = string.Empty;
            return true;
        }
    }

    /// <summary>
    /// Atomically consumes one attempt from the global budget BEFORE releasing any password-dependent
    /// J-PAKE message (Round 2). Returns a copy of the 3-digit password chars for the caller to zero after use.
    /// </summary>
    public bool TryConsumeAttemptAndGetPassword(
        string expectedPairingSessionId,
        out char[] passwordCopy,
        out int attemptsRemainingAfter,
        out string failReason)
    {
        lock (_sync)
        {
            CheckExpirationLocked();
            if (_state != PairingUiState.WaitingForClient ||
                _pairingSessionId is null ||
                _codeChars is null ||
                !string.Equals(_pairingSessionId, expectedPairingSessionId, StringComparison.Ordinal))
            {
                passwordCopy = Array.Empty<char>();
                attemptsRemainingAfter = 0;
                failReason = _state == PairingUiState.Expired ? "EXPIRED" : "NOT_ENABLED";
                return false;
            }

            if (_attemptsUsed >= MaxAttempts)
            {
                InvalidateExhaustedLocked();
                passwordCopy = Array.Empty<char>();
                attemptsRemainingAfter = 0;
                failReason = "ATTEMPTS_EXHAUSTED";
                return false;
            }

            _attemptsUsed++;
            attemptsRemainingAfter = Math.Max(0, MaxAttempts - _attemptsUsed);
            passwordCopy = (char[])_codeChars.Clone();
            failReason = string.Empty;
            return true;
        }
    }

    public int GetAttemptsRemainingAndInvalidateIfExhausted()
    {
        lock (_sync)
        {
            int remaining = Math.Max(0, MaxAttempts - _attemptsUsed);
            if (remaining <= 0 && _state == PairingUiState.WaitingForClient)
            {
                InvalidateExhaustedLocked();
            }
            return remaining;
        }
    }

    /// <summary>
    /// Requests explicit local Windows authorization for a cryptographically verified pairing transaction.
    /// Bounded strictly by the remaining monotonic pairing window.
    /// </summary>
    public async Task<(bool Approved, string Reason)> RequestLocalApprovalAsync(
        string pairingSessionId,
        string txId,
        string deviceName,
        CancellationToken cancellationToken)
    {
        TaskCompletionSource<bool> tcs;
        TimeSpan remaining;

        lock (_sync)
        {
            CheckExpirationLocked();
            if (_state != PairingUiState.WaitingForClient ||
                !string.Equals(_pairingSessionId, pairingSessionId, StringComparison.Ordinal))
            {
                return (false, _state == PairingUiState.Expired ? "EXPIRED" : "CANCELLED");
            }

            remaining = GetRemainingTimeLocked();
            if (remaining <= TimeSpan.Zero)
            {
                ExpireLocked();
                return (false, "EXPIRED");
            }

            tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            _pendingTxId = txId;
            _pendingDeviceName = deviceName;
            _approvalTcs = tcs;
            _state = PairingUiState.PendingLocalApproval;
            _logSink?.Invoke($"[VINCULACIÓN] Solicitud verificada de '{deviceName}' esperando autorización local.");
        }

        try
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            timeoutCts.CancelAfter(remaining);
            using var reg = timeoutCts.Token.Register(() => tcs.TrySetCanceled(timeoutCts.Token));

            bool approved = await tcs.Task.ConfigureAwait(false);
            if (!approved)
            {
                lock (_sync)
                {
                    if (_pendingTxId == txId)
                    {
                        _pendingTxId = null;
                        _pendingDeviceName = null;
                        _approvalTcs = null;
                        if (_state == PairingUiState.PendingLocalApproval)
                        {
                            _state = PairingUiState.WaitingForClient;
                        }
                    }
                }
                return (false, "REJECTED_BY_USER");
            }

            // Recheck monotonic expiration immediately before committing!
            lock (_sync)
            {
                if (GetRemainingTimeLocked() <= TimeSpan.Zero)
                {
                    ExpireLocked();
                    return (false, "EXPIRED");
                }
                return (true, "APPROVED");
            }
        }
        catch (OperationCanceledException)
        {
            lock (_sync)
            {
                if (_pendingTxId == txId)
                {
                    _pendingTxId = null;
                    _pendingDeviceName = null;
                    _approvalTcs = null;
                    CheckExpirationLocked();
                    if (_state == PairingUiState.PendingLocalApproval)
                    {
                        _state = PairingUiState.Cancelled;
                    }
                }
                return (false, _state == PairingUiState.Expired ? "EXPIRED" : "CANCELLED");
            }
        }
    }

    public bool ApprovePendingPairing()
    {
        lock (_sync)
        {
            CheckExpirationLocked();
            if (_state != PairingUiState.PendingLocalApproval || _approvalTcs is null)
            {
                return false;
            }

            if (GetRemainingTimeLocked() <= TimeSpan.Zero)
            {
                ExpireLocked();
                return false;
            }

            return _approvalTcs.TrySetResult(true);
        }
    }

    public bool RejectPendingPairing()
    {
        lock (_sync)
        {
            if (_state != PairingUiState.PendingLocalApproval || _approvalTcs is null)
            {
                return false;
            }

            _logSink?.Invoke($"[VINCULACIÓN] Solicitud de '{_pendingDeviceName}' rechazada localmente.");
            return _approvalTcs.TrySetResult(false);
        }
    }

    public PairingStatusSnapshot GetStatusSnapshot()
    {
        lock (_sync)
        {
            CheckExpirationLocked();
            return BuildSnapshotLocked();
        }
    }

    private PairingStatusSnapshot BuildSnapshotLocked()
    {
        int remSec = (_state is PairingUiState.WaitingForClient or PairingUiState.PendingLocalApproval)
            ? (int)Math.Ceiling(Math.Max(0, GetRemainingTimeLocked().TotalSeconds))
            : 0;
        string? visibleCode = (_state is PairingUiState.WaitingForClient or PairingUiState.PendingLocalApproval && _codeChars is not null)
            ? new string(_codeChars)
            : null;

        return new PairingStatusSnapshot(
            State: _state,
            ActiveCode: visibleCode,
            RemainingSeconds: remSec,
            AttemptsRemaining: Math.Max(0, MaxAttempts - _attemptsUsed),
            ConfiguredDurationSeconds: _configuredDurationSeconds,
            PendingDeviceName: _pendingDeviceName,
            PendingTransactionId: _pendingTxId,
            StatusMessage: _statusMessage);
    }

    private TimeSpan GetRemainingTimeLocked()
    {
        long remTicks = _expiresAtMonotonicTicks - _monotonicTickProvider();
        if (remTicks <= 0) return TimeSpan.Zero;
        return TimeSpan.FromSeconds((double)remTicks / _monotonicTickFrequency);
    }

    private void CheckExpirationLocked()
    {
        if (_state is PairingUiState.WaitingForClient or PairingUiState.PendingLocalApproval &&
            GetRemainingTimeLocked() <= TimeSpan.Zero)
        {
            ExpireLocked();
        }
    }

    private void ExpireLocked()
    {
        ClearSecretsLocked();
        CancelPendingApprovalLocked();
        _state = PairingUiState.Expired;
        _logSink?.Invoke("[VINCULACIÓN] Código de vinculación expirado.");
    }

    private void InvalidateExhaustedLocked()
    {
        ClearSecretsLocked();
        CancelPendingApprovalLocked();
        _state = PairingUiState.Cancelled;
        _statusMessage = "ATTEMPTS_EXHAUSTED";
        _logSink?.Invoke("[VINCULACIÓN] Sesión invalidada: límite de 3 intentos alcanzado.");
    }

    private void CancelPendingApprovalLocked()
    {
        _approvalTcs?.TrySetCanceled();
        _approvalTcs = null;
        _pendingTxId = null;
        _pendingDeviceName = null;
    }

    private void ClearSecretsLocked()
    {
        if (_codeChars is not null)
        {
            Array.Clear(_codeChars, 0, _codeChars.Length);
            _codeChars = null;
        }
        _pairingSessionId = null;
    }
}
