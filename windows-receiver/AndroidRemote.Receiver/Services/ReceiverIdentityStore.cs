namespace AndroidRemote.Receiver.Services;

/// <summary>
/// Manages a persistent, randomly generated UUID identifying this Windows receiver installation.
/// Stored in per-user LocalApplicationData (%LOCALAPPDATA%\AndroidRemote\receiver-id.txt).
///
/// NOTE: This UUID is for stable computer identification (e.g. DHCP IP change rediscovery),
/// NOT cryptographic authentication. Authenticated pairing is planned for Phase C.
/// </summary>
public static class ReceiverIdentityStore
{
    private static readonly object Sync = new();
    private static string? _cachedReceiverId;

    private static string GetIdentityFilePath()
    {
        string baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (string.IsNullOrWhiteSpace(baseDir))
        {
            baseDir = AppContext.BaseDirectory;
        }
        return Path.Combine(baseDir, "AndroidRemote", "receiver-id.txt");
    }

    public static string GetOrCreateReceiverId(Action<string>? logSink = null)
    {
        lock (Sync)
        {
            if (!string.IsNullOrWhiteSpace(_cachedReceiverId))
            {
                return _cachedReceiverId;
            }

            string filePath = GetIdentityFilePath();

            try
            {
                if (File.Exists(filePath))
                {
                    string raw = File.ReadAllText(filePath).Trim();
                    if (Guid.TryParse(raw, out Guid existing) && existing != Guid.Empty)
                    {
                        _cachedReceiverId = existing.ToString("D");
                        return _cachedReceiverId;
                    }
                    logSink?.Invoke("[IDENTIDAD] Identificador guardado inválido; se generará uno nuevo.");
                }
            }
            catch (Exception ex)
            {
                logSink?.Invoke($"[IDENTIDAD] No se pudo leer el identificador persistente: {ex.Message}");
            }

            string generated = Guid.NewGuid().ToString("D");
            _cachedReceiverId = generated;

            try
            {
                string? dir = Path.GetDirectoryName(filePath);
                if (!string.IsNullOrWhiteSpace(dir))
                {
                    Directory.CreateDirectory(dir);
                }

                string tempPath = filePath + ".tmp";
                File.WriteAllText(tempPath, generated);
                File.Move(tempPath, filePath, overwrite: true);
            }
            catch (Exception ex)
            {
                logSink?.Invoke($"[IDENTIDAD] No se pudo guardar el identificador en disco (se usará en memoria): {ex.Message}");
            }

            return _cachedReceiverId;
        }
    }
}
