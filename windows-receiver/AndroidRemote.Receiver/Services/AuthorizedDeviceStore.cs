using System.Security.Cryptography;
using System.Text.Json;

namespace AndroidRemote.Receiver.Services;

public sealed record AuthorizedDeviceRecord(
    string DeviceId,
    string DeviceName,
    string PublicKeySpkiBase64,
    bool IsAuthorized,
    DateTimeOffset PairedAtUtc,
    DateTimeOffset LastConnectedUtc);

/// <summary>
/// Thread-safe persistent store of authorized Android devices (public keys only; never shared secrets).
/// Uses atomic disk writes and refuses silent reset on corrupted database files.
/// </summary>
public sealed class AuthorizedDeviceStore
{
    private readonly object _sync = new();
    private readonly string _filePath;
    private readonly Action<string>? _logSink;
    private readonly Dictionary<string, AuthorizedDeviceRecord> _devices = new(StringComparer.Ordinal);
    private bool _corrupted;
    private string? _lastError;

    public AuthorizedDeviceStore(string? customStorageDir = null, Action<string>? logSink = null)
    {
        _logSink = logSink;
        string baseDir = string.IsNullOrWhiteSpace(customStorageDir)
            ? Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData) is { Length: > 0 } lad
                    ? lad
                    : AppContext.BaseDirectory,
                "AndroidRemote")
            : customStorageDir!;
        _filePath = Path.Combine(baseDir, "authorized-devices.json");
        LoadFromDisk();
    }

    public bool IsCorrupted => _corrupted;
    public string? LastError => _lastError;

    private void LoadFromDisk()
    {
        lock (_sync)
        {
            _devices.Clear();
            _corrupted = false;
            _lastError = null;

            if (!File.Exists(_filePath))
            {
                return;
            }

            try
            {
                string json = File.ReadAllText(_filePath);
                var list = JsonSerializer.Deserialize<List<AuthorizedDeviceRecord>>(json);
                if (list is null)
                {
                    _corrupted = true;
                    _lastError = "Base de datos de dispositivos autorizados vacía o inválida.";
                    _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
                    return;
                }

                foreach (var rec in list)
                {
                    if (!string.IsNullOrWhiteSpace(rec.DeviceId) && !string.IsNullOrWhiteSpace(rec.PublicKeySpkiBase64))
                    {
                        _devices[rec.DeviceId] = rec;
                    }
                }
            }
            catch (Exception ex)
            {
                _corrupted = true;
                _lastError = $"Error leyendo dispositivos autorizados: {ex.Message}";
                _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            }
        }
    }

    public IReadOnlyList<AuthorizedDeviceRecord> GetAuthorizedDevices()
    {
        lock (_sync)
        {
            return _devices.Values
                .Where(d => d.IsAuthorized)
                .OrderByDescending(d => d.LastConnectedUtc)
                .ToList();
        }
    }

    public bool TryGetAuthorized(string deviceId, out AuthorizedDeviceRecord? record)
    {
        lock (_sync)
        {
            if (!_corrupted &&
                !string.IsNullOrWhiteSpace(deviceId) &&
                _devices.TryGetValue(deviceId, out var found) &&
                found.IsAuthorized)
            {
                record = found;
                return true;
            }
            record = null;
            return false;
        }
    }

    /// <summary>
    /// Checks whether an existing authorized device already uses this deviceId with a DIFFERENT public key.
    /// Prevents silently overwriting an authorized device's public key.
    /// </summary>
    public bool HasConflictingAuthorizedKey(string deviceId, string candidatePubKeySpkiBase64)
    {
        lock (_sync)
        {
            if (_devices.TryGetValue(deviceId, out var existing) && existing.IsAuthorized)
            {
                return !string.Equals(existing.PublicKeySpkiBase64, candidatePubKeySpkiBase64, StringComparison.Ordinal);
            }
            return false;
        }
    }

    public bool TryAuthorizeDevice(string deviceId, string deviceName, string publicKeySpkiBase64, out string? error)
    {
        lock (_sync)
        {
            if (_corrupted)
            {
                error = "Almacén de dispositivos autorizados dañado.";
                return false;
            }

            if (HasConflictingAuthorizedKey(deviceId, publicKeySpkiBase64))
            {
                error = "Conflicto de clave pública para un dispositivo ya autorizado.";
                return false;
            }

            DateTimeOffset now = DateTimeOffset.UtcNow;
            var record = new AuthorizedDeviceRecord(
                DeviceId: deviceId,
                DeviceName: string.IsNullOrWhiteSpace(deviceName) ? "Android" : deviceName.Trim(),
                PublicKeySpkiBase64: publicKeySpkiBase64,
                IsAuthorized: true,
                PairedAtUtc: now,
                LastConnectedUtc: now);

            _devices[deviceId] = record;
            if (!PersistLocked(out error))
            {
                return false;
            }

            _logSink?.Invoke($"[SEGURIDAD] Dispositivo autorizado: {record.DeviceName} ({deviceId[..Math.Min(8, deviceId.Length)]}...).");
            error = null;
            return true;
        }
    }

    public void UpdateLastConnected(string deviceId)
    {
        lock (_sync)
        {
            if (_corrupted || !_devices.TryGetValue(deviceId, out var existing) || !existing.IsAuthorized)
            {
                return;
            }

            _devices[deviceId] = existing with { LastConnectedUtc = DateTimeOffset.UtcNow };
            PersistLocked(out _);
        }
    }

    public bool RevokeDevice(string deviceId)
    {
        lock (_sync)
        {
            if (_corrupted || !_devices.TryGetValue(deviceId, out var existing) || !existing.IsAuthorized)
            {
                return false;
            }

            _devices.Remove(deviceId);
            if (!PersistLocked(out string? err))
            {
                _logSink?.Invoke($"[SEGURIDAD] Error guardando revocación: {err}");
                return false;
            }

            _logSink?.Invoke($"[SEGURIDAD] Autorización revocada para: {existing.DeviceName}.");
            return true;
        }
    }

    public static bool ValidateEcdsaP256PublicKey(byte[] spkiBytes, out string? error)
    {
        if (spkiBytes.Length is < 64 or > 256)
        {
            error = "Longitud de clave pública inválida.";
            return false;
        }

        try
        {
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(spkiBytes, out int bytesRead);
            if (bytesRead != spkiBytes.Length)
            {
                error = "Codificación SPKI con bytes residuales.";
                return false;
            }

            if (ecdsa.KeySize != 256)
            {
                error = "Solo se admite ECDSA P-256.";
                return false;
            }

            ECParameters p = ecdsa.ExportParameters(includePrivateParameters: false);
            if (p.Curve.Oid?.Value != "1.2.840.10045.3.1.7") // NIST P-256 OID
            {
                error = "Curva elíptica no admitida (se requiere NIST P-256).";
                return false;
            }

            error = null;
            return true;
        }
        catch (Exception ex)
        {
            error = $"Clave pública ECDSA inválida: {ex.Message}";
            return false;
        }
    }

    private bool PersistLocked(out string? error)
    {
        try
        {
            string? dir = Path.GetDirectoryName(_filePath);
            if (!string.IsNullOrWhiteSpace(dir))
            {
                Directory.CreateDirectory(dir);
            }

            string tmpPath = _filePath + ".tmp";
            string json = JsonSerializer.Serialize(_devices.Values.ToList(), new JsonSerializerOptions { WriteIndented = true });
            using (var fs = new FileStream(tmpPath, FileMode.Create, FileAccess.Write, FileShare.None))
            using (var sw = new StreamWriter(fs))
            {
                sw.Write(json);
                sw.Flush();
                fs.Flush(flushToDisk: true);
            }
            File.Move(tmpPath, _filePath, overwrite: true);
            error = null;
            return true;
        }
        catch (Exception ex)
        {
            error = ex.Message;
            return false;
        }
    }
}
