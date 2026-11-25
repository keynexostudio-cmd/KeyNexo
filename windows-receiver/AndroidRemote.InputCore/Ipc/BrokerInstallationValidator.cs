using System.Security.AccessControl;
using System.Security.Principal;

namespace AndroidRemote.InputCore.Ipc;

public readonly record struct DeploymentValidationResult(bool IsValid, string ReasonCode, string Detail);

/// <summary>
/// Valida que el despliegue de producción del InputBroker y del Receptor cumpla requisitos estrictos
/// de instalación protegida (C:\Program Files\AndroidRemote\, sin reparse points/symlinks, sin ACLs
/// escribibles por usuarios estándar). Falla cerrado (fail-closed) ante cualquier condición insegura.
/// </summary>
public static class BrokerInstallationValidator
{
    public const string DefaultProtectedInstallRoot = @"C:\Program Files\AndroidRemote";
    public const string DefaultProtectedConfigRoot = @"C:\ProgramData\AndroidRemote\Broker";

    private static readonly SecurityIdentifier UsersSid = new(WellKnownSidType.BuiltinUsersSid, null);
    private static readonly SecurityIdentifier AuthenticatedUsersSid = new(WellKnownSidType.AuthenticatedUserSid, null);
    private static readonly SecurityIdentifier EveryoneSid = new(WellKnownSidType.WorldSid, null);
    private static readonly SecurityIdentifier SystemSid = new(WellKnownSidType.LocalSystemSid, null);
    private static readonly SecurityIdentifier AdminsSid = new(WellKnownSidType.BuiltinAdministratorsSid, null);

    private const FileSystemRights ForbiddenStandardUserRights =
        FileSystemRights.WriteData |
        FileSystemRights.AppendData |
        FileSystemRights.WriteExtendedAttributes |
        FileSystemRights.WriteAttributes |
        FileSystemRights.Delete |
        FileSystemRights.DeleteSubdirectoriesAndFiles |
        FileSystemRights.ChangePermissions |
        FileSystemRights.TakeOwnership |
        FileSystemRights.Modify |
        FileSystemRights.FullControl;

    /// <summary>
    /// Valida un ejecutable y su directorio contenedor frente a la raíz protegida esperada.
    /// </summary>
    public static DeploymentValidationResult ValidateExecutableDeployment(
        string executablePath,
        string expectedProtectedRoot = DefaultProtectedInstallRoot,
        bool requireAclCheck = true)
    {
        if (string.IsNullOrWhiteSpace(executablePath))
        {
            return new DeploymentValidationResult(false, "EMPTY_PATH", "Ruta de ejecutable vacía.");
        }

        string fullExePath;
        string fullRootPath;
        try
        {
            fullExePath = Path.GetFullPath(executablePath);
            fullRootPath = Path.GetFullPath(expectedProtectedRoot).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        }
        catch (Exception ex)
        {
            return new DeploymentValidationResult(false, "INVALID_PATH", $"Ruta inválida: {ex.Message}");
        }

        // 1) Debe residir estrictamente dentro de la raíz protegida (rechaza Downloads, Temp, staging, bin\Debug, AppData)
        string rootPrefix = fullRootPath + Path.DirectorySeparatorChar;
        if (!fullExePath.StartsWith(rootPrefix, StringComparison.OrdinalIgnoreCase))
        {
            return new DeploymentValidationResult(
                false,
                "UNTRUSTED_DIRECTORY",
                $"El ejecutable '{fullExePath}' no reside bajo la ruta protegida '{fullRootPath}'.");
        }

        if (!File.Exists(fullExePath))
        {
            return new DeploymentValidationResult(false, "FILE_NOT_FOUND", $"No existe el archivo '{fullExePath}'.");
        }

        // 2) Verificar ausencia de reparse points / enlaces simbólicos / junctions en archivo y cadena de directorios
        if (HasReparsePointInPath(fullExePath, out string? reparseOffender))
        {
            return new DeploymentValidationResult(
                false,
                "REPARSE_POINT_DETECTED",
                $"Se detectó enlace simbólico/junction/reparse point en '{reparseOffender}'.");
        }

        // 3) Verificar que las ACLs del directorio y del ejecutable no otorguen escritura a usuarios estándar
        if (requireAclCheck)
        {
            string? dir = Path.GetDirectoryName(fullExePath);
            if (string.IsNullOrWhiteSpace(dir))
            {
                return new DeploymentValidationResult(false, "INVALID_DIRECTORY", "No se pudo determinar el directorio del ejecutable.");
            }

            if (!AreDirectoryAclsSafe(dir, out string? dirErr))
            {
                return new DeploymentValidationResult(false, "WRITABLE_DIRECTORY_ACL", dirErr ?? "ACL insegura en directorio.");
            }

            if (!AreFileAclsSafe(fullExePath, out string? fileErr))
            {
                return new DeploymentValidationResult(false, "WRITABLE_FILE_ACL", fileErr ?? "ACL insegura en ejecutable.");
            }

            // 4) Validar todas las dependencias DLL en el directorio de instalación
            if (!ValidateDirectoryDependencies(dir, out string? dllErr))
            {
                return new DeploymentValidationResult(false, "UNSAFE_DLL_DEPENDENCY", dllErr ?? "Dependencia DLL insegura.");
            }
        }

        return new DeploymentValidationResult(true, "OK", "Despliegue protegido validado.");
    }

    public static bool ValidateDirectoryDependencies(string directoryPath, out string? error)
    {
        try
        {
            foreach (string dll in Directory.EnumerateFiles(directoryPath, "*.dll", SearchOption.TopDirectoryOnly))
            {
                if (HasReparsePointInPath(dll, out string? offender))
                {
                    error = $"Reparse point detectado en dependencia DLL '{offender}'.";
                    return false;
                }
                if (!AreFileAclsSafe(dll, out error))
                {
                    return false;
                }
            }
            error = null;
            return true;
        }
        catch (Exception ex)
        {
            error = $"No se pudieron validar dependencias DLL en '{directoryPath}': {ex.Message}";
            return false;
        }
    }

    public static bool HasReparsePointInPath(string fullPath, out string? offenderPath)
    {
        offenderPath = null;
        try
        {
            FileAttributes fileAttr = File.GetAttributes(fullPath);
            if ((fileAttr & FileAttributes.ReparsePoint) != 0)
            {
                offenderPath = fullPath;
                return true;
            }

            string? current = Path.GetDirectoryName(fullPath);
            while (!string.IsNullOrEmpty(current))
            {
                DirectoryInfo di = new(current);
                if (di.Exists && (di.Attributes & FileAttributes.ReparsePoint) != 0)
                {
                    offenderPath = current;
                    return true;
                }
                current = Path.GetDirectoryName(current);
            }
        }
        catch
        {
            offenderPath = fullPath;
            return true; // Fail closed si no se pueden inspeccionar atributos
        }

        return false;
    }

    public static bool AreDirectoryAclsSafe(string directoryPath, out string? error)
    {
        try
        {
            DirectorySecurity security = new DirectoryInfo(directoryPath).GetAccessControl();
            if (!IsOwnerPrivileged(security.GetOwner(typeof(SecurityIdentifier)) as SecurityIdentifier, directoryPath, out error))
            {
                return false;
            }
            return EvaluateAccessRules(security.GetAccessRules(includeExplicit: true, includeInherited: true, typeof(SecurityIdentifier)), directoryPath, out error);
        }
        catch (Exception ex)
        {
            error = $"No se pudo leer ACL del directorio '{directoryPath}': {ex.Message}";
            return false;
        }
    }

    public static bool AreFileAclsSafe(string filePath, out string? error)
    {
        try
        {
            FileSecurity security = new FileInfo(filePath).GetAccessControl();
            if (!IsOwnerPrivileged(security.GetOwner(typeof(SecurityIdentifier)) as SecurityIdentifier, filePath, out error))
            {
                return false;
            }
            return EvaluateAccessRules(security.GetAccessRules(includeExplicit: true, includeInherited: true, typeof(SecurityIdentifier)), filePath, out error);
        }
        catch (Exception ex)
        {
            error = $"No se pudo leer ACL del archivo '{filePath}': {ex.Message}";
            return false;
        }
    }

    private static bool IsOwnerPrivileged(SecurityIdentifier? ownerSid, string targetPath, out string? error)
    {
        if (ownerSid is null)
        {
            error = $"No se pudo determinar el propietario de '{targetPath}'.";
            return false;
        }

        if (ownerSid.Equals(SystemSid) ||
            ownerSid.Equals(AdminsSid) ||
            ownerSid.Value.StartsWith("S-1-5-80-", StringComparison.OrdinalIgnoreCase))
        {
            error = null;
            return true;
        }

        error = $"Propietario no privilegiado en '{targetPath}' ({ownerSid.Value}): podría modificar ACLs (WRITE_DAC).";
        return false;
    }

    private static bool EvaluateAccessRules(AuthorizationRuleCollection rules, string targetPath, out string? error)
    {
        foreach (FileSystemAccessRule rule in rules)
        {
            if (rule.AccessControlType != AccessControlType.Allow)
            {
                continue;
            }

            if (rule.IdentityReference is not SecurityIdentifier sid)
            {
                continue;
            }

            // SYSTEM y Administradores tienen permitido control total
            if (sid.Equals(SystemSid) || sid.Equals(AdminsSid))
            {
                continue;
            }

            // TrustedInstaller (S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464) también es seguro
            if (sid.Value.StartsWith("S-1-5-80-", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            bool hasForbiddenWrite = (rule.FileSystemRights & ForbiddenStandardUserRights) != 0;
            if (hasForbiddenWrite)
            {
                string who = sid.Equals(UsersSid) ? "BUILTIN\\Users"
                    : sid.Equals(AuthenticatedUsersSid) ? "Authenticated Users"
                    : sid.Equals(EveryoneSid) ? "Everyone"
                    : sid.Value;
                error = $"ACL insegura en '{targetPath}': la identidad no privilegiada '{who}' posee permisos de escritura/modificación ({rule.FileSystemRights}).";
                return false;
            }
        }

        error = null;
        return true;
    }
}
