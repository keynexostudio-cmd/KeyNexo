using AndroidRemote.InputCore.Ipc;

namespace AndroidRemote.InputBroker;

/// <summary>
/// Punto de entrada de producción de AndroidRemote.InputBroker (Fase D.2.2).
/// - Falla cerrado (fail-closed) siempre: no permite activar modo de prueba ni omitir validación
///   de ruta protegida mediante argumentos de línea de comandos ni variables de entorno.
/// - No escucha en red, no abre interfaz gráfica y rechaza ejecución desde directorios de desarrollo/staging.
/// </summary>
internal static class Program
{
    public static int Main(string[] args)
    {
        // Rechazar explícitamente cualquier intento de pasar banderas de prueba en el binario de producción
        if (args.Any(a =>
                a.Contains("test", StringComparison.OrdinalIgnoreCase) ||
                a.Contains("insecure", StringComparison.OrdinalIgnoreCase) ||
                a.Contains("bypass", StringComparison.OrdinalIgnoreCase) ||
                a.Contains("mock", StringComparison.OrdinalIgnoreCase)))
        {
            Console.Error.WriteLine("[BROKER_SEGURIDAD] Argumentos de prueba/omisión prohibidos en producción. Abortando.");
            return 2;
        }

        string currentExe = Environment.ProcessPath ?? string.Empty;
        DeploymentValidationResult validation = BrokerInstallationValidator.ValidateExecutableDeployment(
            currentExe,
            BrokerInstallationValidator.DefaultProtectedInstallRoot,
            requireAclCheck: true);

        if (!validation.IsValid)
        {
            Console.Error.WriteLine($"[BROKER_SEGURIDAD] Despliegue no seguro ({validation.ReasonCode}): {validation.Detail}");
            return 3;
        }

        // Modos de servicio explícitos (Fase D.5.1.2.3): solo bajo instalación protegida en Program Files y cuenta SYSTEM
        if (args.Any(a => a.Equals("--service", StringComparison.OrdinalIgnoreCase)))
        {
            return WindowsInputServiceHost.RunAsScmService();
        }

        if (args.Any(a => a.Equals("--session-worker", StringComparison.OrdinalIgnoreCase)))
        {
            int sessionId = 0;
            int idx = Array.FindIndex(args, a => a.Equals("--session", StringComparison.OrdinalIgnoreCase));
            if (idx >= 0 && idx + 1 < args.Length)
            {
                int.TryParse(args[idx + 1], out sessionId);
            }
            return WindowsInputServiceHost.RunSessionWorker(sessionId);
        }

        // Sin bandera de servicio explícita ni concesión de autorización activa: fallar cerrado (fail-closed)
        Console.Error.WriteLine("[BROKER_SEGURIDAD] Sin concesión de autorización explícita activa. Abortando en modo seguro (fail-closed).");
        return 4;
    }
}
