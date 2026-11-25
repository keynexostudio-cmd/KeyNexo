using System.Text;

namespace AndroidRemote.Receiver.Networking;

/// <summary>
/// Bounded UTF-8 line reader that enforces strict per-message byte limits before allocating memory,
/// preventing memory-exhaustion attacks on unauthenticated streams.
/// </summary>
public sealed class BoundedLineReader
{
    private readonly Stream _stream;
    private readonly byte[] _readBuf = new byte[4096];
    private int _bufPos;
    private int _bufLen;

    public BoundedLineReader(Stream stream)
    {
        _stream = stream;
    }

    public async Task<string?> ReadLineAsync(int maxLineBytes, CancellationToken cancellationToken)
    {
        using var lineBytes = new MemoryStream(Math.Min(maxLineBytes, 512));

        while (true)
        {
            if (_bufPos >= _bufLen)
            {
                _bufPos = 0;
                _bufLen = await _stream.ReadAsync(_readBuf.AsMemory(0, _readBuf.Length), cancellationToken)
                    .ConfigureAwait(false);
                if (_bufLen == 0)
                {
                    if (lineBytes.Length == 0)
                    {
                        return null;
                    }
                    return Encoding.UTF8.GetString(lineBytes.GetBuffer(), 0, (int)lineBytes.Length).TrimEnd('\r');
                }
            }

            while (_bufPos < _bufLen)
            {
                byte b = _readBuf[_bufPos++];
                if (b == (byte)'\n')
                {
                    return Encoding.UTF8.GetString(lineBytes.GetBuffer(), 0, (int)lineBytes.Length).TrimEnd('\r');
                }

                if (lineBytes.Length >= maxLineBytes)
                {
                    throw new InvalidDataException($"Line exceeded maximum allowed length of {maxLineBytes} bytes.");
                }

                lineBytes.WriteByte(b);
            }
        }
    }
}
