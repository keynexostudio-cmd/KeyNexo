using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;

namespace AndroidRemote.Receiver.Services;

/// <summary>
/// Manages the persistent ECDSA P-256 cryptographic identity (X.509 certificate + non-exportable private key)
/// for the Windows receiver. Independent of IP address and machine name.
/// Distinguishes first-time initialization from unexpected credential loss (never silently regenerates).
/// </summary>
public sealed class ReceiverCertificateStore : IDisposable
{
    private sealed record CertRefRecord(string Thumbprint, string SpkiSha256Hex, DateTimeOffset CreatedAtUtc);

    private readonly string _refFilePath;
    private readonly bool _useWindowsCertStore;
    private readonly Action<string>? _logSink;
    private X509Certificate2? _certificate;
    private string _spkiSha256Hex = string.Empty;
    private string? _lastError;

    public ReceiverCertificateStore(string? customStorageDir = null, Action<string>? logSink = null)
    {
        _logSink = logSink;
        _useWindowsCertStore = string.IsNullOrWhiteSpace(customStorageDir);
        string baseDir = _useWindowsCertStore
            ? Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData) is { Length: > 0 } lad
                    ? lad
                    : AppContext.BaseDirectory,
                "AndroidRemote")
            : customStorageDir!;
        _refFilePath = Path.Combine(baseDir, "receiver-cert-ref.json");
    }

    public X509Certificate2? Certificate => _certificate;
    public string SpkiSha256Hex => _spkiSha256Hex;
    public string? LastError => _lastError;
    public bool IsReady => _certificate is not null && !string.IsNullOrEmpty(_spkiSha256Hex);

    public bool Initialize()
    {
        _lastError = null;
        try
        {
            if (!_useWindowsCertStore)
            {
                // Isolated test mode: in-memory ephemeral ECDSA P-256 certificate (never pollutes user X509Store)
                _certificate = CreateSelfSignedEcdsaCertificate(exportableForTest: true);
                _spkiSha256Hex = ComputeSpkiSha256Hex(_certificate);
                return true;
            }

            if (File.Exists(_refFilePath))
            {
                return LoadExistingCertificateStrict();
            }

            return CreateAndPersistNewCertificate();
        }
        catch (Exception ex)
        {
            _lastError = $"Error inicializando identidad criptográfica del receptor: {ex.Message}";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }
    }

    public bool ResetIdentityExplicit()
    {
        try
        {
            _certificate?.Dispose();
            _certificate = null;
            _spkiSha256Hex = string.Empty;
            if (File.Exists(_refFilePath))
            {
                File.Delete(_refFilePath);
            }
            return CreateAndPersistNewCertificate();
        }
        catch (Exception ex)
        {
            _lastError = $"No se pudo restablecer la identidad criptográfica: {ex.Message}";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }
    }

    private bool LoadExistingCertificateStrict()
    {
        CertRefRecord? certRef;
        try
        {
            string json = File.ReadAllText(_refFilePath);
            certRef = JsonSerializer.Deserialize<CertRefRecord>(json);
        }
        catch (Exception ex)
        {
            _lastError = $"Referencia de certificado corrupta ({ex.Message}). No se regenerará automáticamente.";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }

        if (certRef is null || string.IsNullOrWhiteSpace(certRef.Thumbprint) || string.IsNullOrWhiteSpace(certRef.SpkiSha256Hex))
        {
            _lastError = "Referencia de certificado incompleta. Requiere restablecimiento explícito.";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }

        using var store = new X509Store(StoreName.My, StoreLocation.CurrentUser);
        store.Open(OpenFlags.ReadOnly);
        X509Certificate2Collection matches = store.Certificates.Find(X509FindType.FindByThumbprint, certRef.Thumbprint, validOnly: false);

        if (matches.Count == 0)
        {
            _lastError = "No se encontró el certificado persistente del receptor en el almacén de Windows. No se regenerará en silencio.";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }

        X509Certificate2 found = matches[0];
        if (!found.HasPrivateKey)
        {
            found.Dispose();
            _lastError = "El certificado del receptor no tiene clave privada accesible.";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }

        string computedSpki = ComputeSpkiSha256Hex(found);
        if (!string.Equals(computedSpki, certRef.SpkiSha256Hex, StringComparison.OrdinalIgnoreCase))
        {
            found.Dispose();
            _lastError = "La huella SPKI del certificado no coincide con la referencia guardada.";
            _logSink?.Invoke($"[SEGURIDAD] {_lastError}");
            return false;
        }

        _certificate = found;
        _spkiSha256Hex = computedSpki;
        _logSink?.Invoke($"[SEGURIDAD] Identidad TLS cargada (SPKI: {_spkiSha256Hex[..12]}...).");
        return true;
    }

    private bool CreateAndPersistNewCertificate()
    {
        using X509Certificate2 ephemeral = CreateSelfSignedEcdsaCertificate(exportableForTest: true);
        byte[] pfxBytes = ephemeral.Export(X509ContentType.Pkcs12);
        X509Certificate2 persisted;
        try
        {
            // Persist key in Windows CNG user key storage without Exportable flag where supported
            persisted = X509CertificateLoader.LoadPkcs12(
                pfxBytes,
                password: null,
                keyStorageFlags: X509KeyStorageFlags.UserKeySet | X509KeyStorageFlags.PersistKeySet);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(pfxBytes);
        }

        using (var store = new X509Store(StoreName.My, StoreLocation.CurrentUser))
        {
            store.Open(OpenFlags.ReadWrite);
            store.Add(persisted);
        }

        string spkiHex = ComputeSpkiSha256Hex(persisted);
        var record = new CertRefRecord(persisted.Thumbprint, spkiHex, DateTimeOffset.UtcNow);
        string? dir = Path.GetDirectoryName(_refFilePath);
        if (!string.IsNullOrWhiteSpace(dir))
        {
            Directory.CreateDirectory(dir);
        }

        string tmpPath = _refFilePath + ".tmp";
        string json = JsonSerializer.Serialize(record, new JsonSerializerOptions { WriteIndented = true });
        using (var fs = new FileStream(tmpPath, FileMode.Create, FileAccess.Write, FileShare.None))
        using (var sw = new StreamWriter(fs))
        {
            sw.Write(json);
            sw.Flush();
            fs.Flush(flushToDisk: true);
        }
        File.Move(tmpPath, _refFilePath, overwrite: true);

        _certificate = persisted;
        _spkiSha256Hex = spkiHex;
        _logSink?.Invoke($"[SEGURIDAD] Nueva identidad TLS ECDSA P-256 creada (SPKI: {_spkiSha256Hex[..12]}...).");
        return true;
    }

    public static X509Certificate2 CreateSelfSignedEcdsaCertificate(bool exportableForTest = false)
    {
        using var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var req = new CertificateRequest(
            "CN=AndroidRemote.Receiver",
            ecdsa,
            HashAlgorithmName.SHA256);

        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, true));
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection { new Oid("1.3.6.1.5.5.7.3.1") }, // Server Authentication
            critical: false));

        DateTimeOffset now = DateTimeOffset.UtcNow;
        using X509Certificate2 cert = req.CreateSelfSigned(now.AddMinutes(-5), now.AddYears(10));

        // On Windows SChannel, SslStream requires a persisted or PKCS#12-reimported certificate with CNG key handle.
        byte[] pfx = cert.Export(X509ContentType.Pkcs12);
        try
        {
            X509KeyStorageFlags flags = exportableForTest
                ? (X509KeyStorageFlags.UserKeySet | X509KeyStorageFlags.Exportable)
                : (X509KeyStorageFlags.UserKeySet | X509KeyStorageFlags.PersistKeySet);
            return X509CertificateLoader.LoadPkcs12(pfx, password: null, keyStorageFlags: flags);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(pfx);
        }
    }

    public static string ComputeSpkiSha256Hex(X509Certificate2 cert)
    {
        byte[] spki = cert.PublicKey.ExportSubjectPublicKeyInfo();
        byte[] hash = SHA256.HashData(spki);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public void Dispose()
    {
        _certificate?.Dispose();
        _certificate = null;
    }
}
