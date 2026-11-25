using System.Diagnostics;

namespace AndroidRemote.InputCore.Ipc;

/// <summary>
/// Concesión explícita y acotada de autorización elevada para una instancia específica del receptor,
/// una sesión interactiva de Windows y un usuario concreto. Nunca es permanente ni desatendida.
/// </summary>
public sealed class ElevatedAuthorizationGrant
{
    public string GrantId { get; }
    public string AuthorizedUserSid { get; }
    public int AuthorizedWindowsSessionId { get; }
    public string AuthorizedReceiverExePath { get; }
    public byte[] EphemeralSessionKey { get; }
    public long ExpiresAtMonotonicTicks { get; }
    public bool IsRevoked { get; private set; }
    public string? ActiveRemoteDeviceId { get; private set; }

    public ElevatedAuthorizationGrant(
        string grantId,
        string authorizedUserSid,
        int authorizedWindowsSessionId,
        string authorizedReceiverExePath,
        byte[] ephemeralSessionKey,
        long expiresAtMonotonicTicks)
    {
        GrantId = grantId;
        AuthorizedUserSid = authorizedUserSid;
        AuthorizedWindowsSessionId = authorizedWindowsSessionId;
        AuthorizedReceiverExePath = authorizedReceiverExePath;
        EphemeralSessionKey = (byte[])ephemeralSessionKey.Clone();
        ExpiresAtMonotonicTicks = expiresAtMonotonicTicks;
    }

    public void BindRemoteDevice(string deviceId) => ActiveRemoteDeviceId = deviceId;
    public void ClearRemoteDevice() => ActiveRemoteDeviceId = null;
    public void Revoke() => IsRevoked = true;
}

/// <summary>
/// Controlador del ciclo de vida de autorización del InputBroker.
/// Separa la conexión IPC de la autorización efectiva para inyectar entrada elevada.
/// </summary>
public sealed class BrokerAuthorizationController
{
    private readonly object _sync = new();
    private readonly Func<long> _tickProvider;
    private readonly long _tickFrequency;
    private ElevatedAuthorizationGrant? _activeGrant;

    public BrokerAuthorizationController(Func<long>? tickProvider = null, long? tickFrequency = null)
    {
        _tickProvider = tickProvider ?? Stopwatch.GetTimestamp;
        _tickFrequency = tickFrequency is > 0 ? tickFrequency.Value : Stopwatch.Frequency;
    }

    public ElevatedAuthorizationGrant IssueGrant(
        string grantId,
        string userSid,
        int windowsSessionId,
        string receiverExePath,
        byte[] ephemeralSessionKey,
        TimeSpan duration)
    {
        if (duration <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(duration));

        long expires = _tickProvider() + (long)(duration.TotalSeconds * _tickFrequency);
        var grant = new ElevatedAuthorizationGrant(
            grantId, userSid, windowsSessionId, receiverExePath, ephemeralSessionKey, expires);

        lock (_sync)
        {
            _activeGrant?.Revoke();
            _activeGrant = grant;
        }
        return grant;
    }

    public bool TryValidateGrant(
        string grantId,
        string clientUserSid,
        int clientWindowsSessionId,
        string clientExePath,
        out ElevatedAuthorizationGrant? grant,
        out string failReason)
    {
        lock (_sync)
        {
            grant = null;
            if (_activeGrant is null)
            {
                failReason = "NO_ACTIVE_AUTHORIZATION";
                return false;
            }

            if (_activeGrant.IsRevoked)
            {
                failReason = "AUTHORIZATION_REVOKED";
                return false;
            }

            if (_tickProvider() >= _activeGrant.ExpiresAtMonotonicTicks)
            {
                _activeGrant.Revoke();
                failReason = "AUTHORIZATION_EXPIRED";
                return false;
            }

            if (!string.Equals(_activeGrant.GrantId, grantId, StringComparison.Ordinal))
            {
                failReason = "INVALID_GRANT_ID";
                return false;
            }

            if (!string.Equals(_activeGrant.AuthorizedUserSid, clientUserSid, StringComparison.OrdinalIgnoreCase))
            {
                failReason = "USER_SID_MISMATCH";
                return false;
            }

            if (_activeGrant.AuthorizedWindowsSessionId != clientWindowsSessionId)
            {
                failReason = "WINDOWS_SESSION_MISMATCH";
                return false;
            }

            if (!string.Equals(_activeGrant.AuthorizedReceiverExePath, clientExePath, StringComparison.OrdinalIgnoreCase))
            {
                failReason = "RECEIVER_PATH_MISMATCH";
                return false;
            }

            grant = _activeGrant;
            failReason = string.Empty;
            return true;
        }
    }

    public bool IsCurrentlyAuthorized(out string failReason)
    {
        lock (_sync)
        {
            if (_activeGrant is null)
            {
                failReason = "NO_ACTIVE_AUTHORIZATION";
                return false;
            }
            if (_activeGrant.IsRevoked)
            {
                failReason = "AUTHORIZATION_REVOKED";
                return false;
            }
            if (_tickProvider() >= _activeGrant.ExpiresAtMonotonicTicks)
            {
                _activeGrant.Revoke();
                failReason = "AUTHORIZATION_EXPIRED";
                return false;
            }
            failReason = string.Empty;
            return true;
        }
    }

    public void RevokeActiveGrant()
    {
        lock (_sync)
        {
            if (_activeGrant is not null)
            {
                _activeGrant.Revoke();
                System.Security.Cryptography.CryptographicOperations.ZeroMemory(_activeGrant.EphemeralSessionKey);
                _activeGrant = null;
            }
        }
    }
}
