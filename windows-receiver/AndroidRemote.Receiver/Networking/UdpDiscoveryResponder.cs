using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace AndroidRemote.Receiver.Networking;

/// <summary>
/// Responde a las peticiones de descubrimiento UDP Broadcast enviadas por la app Android ("BUSCAR PC").
/// No depende de servicios externos y permite identificar el nombre del PC, su IP y el puerto TCP activo.
/// </summary>
public sealed class UdpDiscoveryResponder
{
    public const int DefaultDiscoveryPort = 45679;
    private const string RequestPrefix = "ANDROID_REMOTE_DISCOVER";
    private const string ResponsePrefix = "ANDROID_REMOTE_OFFER";

    private readonly int _discoveryPort;
    private readonly int _tcpPort;
    private readonly Action<string>? _logSink;
    private readonly string? _receiverId;

    public UdpDiscoveryResponder(
        int tcpPort,
        int discoveryPort = DefaultDiscoveryPort,
        Action<string>? logSink = null,
        string? receiverId = null)
    {
        _tcpPort = tcpPort;
        _discoveryPort = discoveryPort;
        _logSink = logSink;
        _receiverId = string.IsNullOrWhiteSpace(receiverId) ? null : receiverId.Replace('|', '-').Trim();
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        using var udpClient = new UdpClient();
        udpClient.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        udpClient.EnableBroadcast = true;
        udpClient.Client.Bind(new IPEndPoint(IPAddress.Any, _discoveryPort));

        string machineName = NormalizeMachineName(Environment.MachineName);
        Log($"Servicio de descubrimiento UDP ('BUSCAR PC') activo en el puerto {_discoveryPort} (Equipo: {machineName}).");

        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                UdpReceiveResult result = await udpClient.ReceiveAsync(cancellationToken);
                string message = Encoding.UTF8.GetString(result.Buffer).Trim();

                if (!message.StartsWith(RequestPrefix, StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }

                string matchingLocalIp = FindBestMatchingLocalIp(result.RemoteEndPoint.Address);
                // Campo opcional 5: capacidad TLS1 (información no confiable; nunca autoriza ni envía secretos).
                string responsePayload = _receiverId is not null
                    ? $"{ResponsePrefix}|{machineName}|{_tcpPort}|{matchingLocalIp}|{_receiverId}|TLS1"
                    : $"{ResponsePrefix}|{machineName}|{_tcpPort}|{matchingLocalIp}";
                byte[] responseBytes = Encoding.UTF8.GetBytes(responsePayload);

                await udpClient.SendAsync(responseBytes, result.RemoteEndPoint, cancellationToken);
                Log($"[DESCUBRIMIENTO] Solicitud 'BUSCAR PC' desde {result.RemoteEndPoint.Address} -> Respondido ({machineName} @ {matchingLocalIp}:{_tcpPort})");
            }
        }
        catch (OperationCanceledException)
        {
            Log("Deteniendo servicio de descubrimiento UDP...");
        }
        catch (Exception ex)
        {
            Log($"[ERROR DESCUBRIMIENTO UDP] {ex.Message}");
        }
    }

    private static string NormalizeMachineName(string rawName)
    {
        if (string.IsNullOrWhiteSpace(rawName))
        {
            return "PC-Windows";
        }
        return rawName.Replace('|', '-').Trim();
    }

    /// <summary>
    /// Determina cuál de las direcciones IPv4 del PC pertenece a la misma subred que el teléfono Android.
    /// </summary>
    private static string FindBestMatchingLocalIp(IPAddress remoteAddress)
    {
        string? fallbackIp = null;
        byte[] remoteBytes = remoteAddress.GetAddressBytes();

        foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up ||
                ni.NetworkInterfaceType == NetworkInterfaceType.Loopback)
            {
                continue;
            }

            foreach (UnicastIPAddressInformation unicast in ni.GetIPProperties().UnicastAddresses)
            {
                if (unicast.Address.AddressFamily != AddressFamily.InterNetwork)
                {
                    continue;
                }

                string candidate = unicast.Address.ToString();
                fallbackIp ??= candidate;

                byte[] localBytes = unicast.Address.GetAddressBytes();
                byte[] maskBytes = unicast.IPv4Mask?.GetAddressBytes() ?? new byte[] { 255, 255, 255, 0 };

                if (remoteBytes.Length == 4 && localBytes.Length == 4 && maskBytes.Length == 4)
                {
                    bool sameSubnet = true;
                    for (int i = 0; i < 4; i++)
                    {
                        if ((remoteBytes[i] & maskBytes[i]) != (localBytes[i] & maskBytes[i]))
                        {
                            sameSubnet = false;
                            break;
                        }
                    }

                    if (sameSubnet)
                    {
                        return candidate;
                    }
                }
            }
        }

        return fallbackIp ?? "127.0.0.1";
    }

    private void Log(string text)
    {
        _logSink?.Invoke(text);
    }
}
