using System.IO;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;

namespace PixelWin.Services;

/// <summary>
/// Generated bearer token for the local MCP / REST API. The token lives in an owner-only file next
/// to the config file (~/.config/pixel/agent-token) so the tray app, `PixelWin.exe --mcp` and
/// mcp/pixel_mcp.py all read the same value. Keep the rules identical to the "agent token" helpers
/// in mcp/pixel_mcp.py and PixelAgentToken in macos/PixelApp/Sources/PixelAgentServer.swift.
/// </summary>
internal static class PixelAgentToken
{
    public const string FileName = "agent-token";

    // Generated tokens are 64 hex characters (256 bit). Anything shorter in the file is ignored.
    private static readonly Regex TokenRegex = new(@"^[A-Za-z0-9._~+/=-]{32,512}\z", RegexOptions.CultureInvariant);
    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    public static string FilePath
    {
        get
        {
            string cfg = Path.GetFullPath(PixelEngine.ResolvePrimaryConfigPath());
            return Path.Combine(Path.GetDirectoryName(cfg) ?? ".", FileName);
        }
    }

    /// <summary>Returns the generated token, or "" when the file is missing, a link, or malformed.</summary>
    public static string ReadFile()
    {
        try
        {
            var info = new FileInfo(FilePath);
            if (!info.Exists || (info.Attributes & (FileAttributes.ReparsePoint | FileAttributes.Directory)) != 0 || info.Length > 1024)
                return "";
            string tok = File.ReadAllText(info.FullName, Encoding.UTF8).Trim();
            return TokenRegex.IsMatch(tok) ? tok : "";
        }
        catch
        {
            return "";
        }
    }

    /// <summary>Reads the generated token, creating it (random 256 bit, current user only) on first use.</summary>
    public static string LoadOrCreate()
    {
        string existing = ReadFile();
        if (existing.Length > 0) return existing;

        try
        {
            string path = FilePath;
            Directory.CreateDirectory(Path.GetDirectoryName(path) ?? ".");
            string tok = Convert.ToHexString(RandomNumberGenerator.GetBytes(32)).ToLowerInvariant();
            byte[] bytes = Utf8NoBom.GetBytes(tok + "\n");
            string tmp = $"{path}.{Environment.ProcessId}.tmp";
            try { File.Delete(tmp); } catch { }

            using (var fs = CreateOwnerOnly(tmp))
                fs.Write(bytes, 0, bytes.Length);

            // Another process may have created a valid token in the meantime: keep that one.
            existing = ReadFile();
            if (existing.Length > 0)
            {
                try { File.Delete(tmp); } catch { }
                return existing;
            }
            File.Move(tmp, path, overwrite: true);
            return tok;
        }
        catch (Exception ex)
        {
            PixelEngine.Log($"[mcp] could not create API token file: {ex.Message}");
            return "";
        }
    }

    private static FileStream CreateOwnerOnly(string path)
    {
        try
        {
            // Explicit DACL without inheritance: the current user (works across the UAC split token) and SYSTEM.
            var sec = new FileSecurity();
            sec.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            SecurityIdentifier? me = WindowsIdentity.GetCurrent().User;
            if (me == null) throw new InvalidOperationException("no user SID");
            sec.AddAccessRule(new FileSystemAccessRule(me, FileSystemRights.FullControl, AccessControlType.Allow));
            sec.AddAccessRule(new FileSystemAccessRule(
                new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), FileSystemRights.FullControl, AccessControlType.Allow));
            return new FileInfo(path).Create(FileMode.CreateNew, FileSystemRights.Write, FileShare.None, 4096, FileOptions.None, sec);
        }
        catch (Exception ex) when (ex is not IOException)
        {
            // File systems without ACL support: the profile directory permissions are all there is.
            PixelEngine.Log($"[mcp] owner-only ACL not applied to API token file: {ex.Message}");
            return new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None);
        }
    }
}
