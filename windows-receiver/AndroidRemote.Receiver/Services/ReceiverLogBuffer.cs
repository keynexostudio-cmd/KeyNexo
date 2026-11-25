using System.Text;

namespace AndroidRemote.Receiver.Services;

/// <summary>
/// Thread-safe, bounded in-memory circular log buffer for diagnostics.
/// Never touches the WinForms UI thread directly; the UI polls snapshots at a low frequency.
/// </summary>
public sealed class ReceiverLogBuffer
{
    private readonly int _maxEntries;
    private readonly object _sync = new();
    private readonly Queue<string> _entries;
    private long _version;

    public ReceiverLogBuffer(int maxEntries = 200)
    {
        _maxEntries = Math.Max(20, maxEntries);
        _entries = new Queue<string>(_maxEntries);
    }

    public void Append(string message)
    {
        if (string.IsNullOrWhiteSpace(message))
        {
            return;
        }

        string line = $"[{DateTime.Now:HH:mm:ss}] {message}";
        lock (_sync)
        {
            while (_entries.Count >= _maxEntries)
            {
                _entries.Dequeue();
            }

            _entries.Enqueue(line);
            _version++;
        }
    }

    public bool TryGetTextIfChanged(long lastVersion, out long newVersion, out string text)
    {
        lock (_sync)
        {
            newVersion = _version;
            if (newVersion == lastVersion)
            {
                text = string.Empty;
                return false;
            }

            var sb = new StringBuilder(_entries.Count * 64);
            bool first = true;
            foreach (string entry in _entries)
            {
                if (!first)
                {
                    sb.AppendLine();
                }
                sb.Append(entry);
                first = false;
            }

            text = sb.ToString();
            return true;
        }
    }

    public void Clear()
    {
        lock (_sync)
        {
            _entries.Clear();
            _version++;
        }
    }
}
