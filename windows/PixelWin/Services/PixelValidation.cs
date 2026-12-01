using System.Text.RegularExpressions;

namespace PixelWin.Services;

/// <summary>
/// Shared input validators for values that reach a process argument list, a URL or a device shell.
/// Keep the rules identical to macos/PixelApp/Sources/PixelValidation.swift and the
/// "Input Validators" section of mcp/pixel_mcp.py.
/// </summary>
internal static class PixelValidation
{
    public const int MaxHostLength = 253;

    // Strict RFC 1123 hostname (also covers dotted IPv4). Labels never start or end with '-'.
    private static readonly Regex HostnameRegex = new(
        @"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\z",
        RegexOptions.CultureInvariant);

    // Bare IPv6 literal: hex groups and at least two colons (no zone id, no brackets).
    private static readonly Regex Ipv6Regex = new(
        @"^[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}\z",
        RegexOptions.CultureInvariant);

    // POSIX-style login name (Termux users look like u0_a123).
    private static readonly Regex SshUserRegex = new(
        @"^[A-Za-z_][A-Za-z0-9._-]{0,31}\z",
        RegexOptions.CultureInvariant);

    /// <summary>True for an IP literal or strict hostname. Never true for a value that starts with '-'.</summary>
    public static bool IsValidHost(string? value)
    {
        if (string.IsNullOrEmpty(value) || value.Length > MaxHostLength) return false;
        return HostnameRegex.IsMatch(value) || Ipv6Regex.IsMatch(value);
    }

    /// <summary>True for a strict login name. Never true for a value that starts with '-'.</summary>
    public static bool IsValidSshUser(string? value) =>
        !string.IsNullOrEmpty(value) && SshUserRegex.IsMatch(value);

    /// <summary>
    /// Validates the string config keys that end up in ssh/adb/HTTP targets. An empty value means
    /// "not configured" and is accepted. Keys without a format rule return true.
    /// </summary>
    public static bool IsValidConfigString(string key, string value)
    {
        if (value.Length == 0) return true;
        return key switch
        {
            "lan_ip" or "tailscale_ip" or "tailscale_dns" => IsValidHost(value),
            "termux_user" => IsValidSshUser(value),
            _ => true
        };
    }

    public static bool HasConfigStringRule(string key) =>
        key is "lan_ip" or "tailscale_ip" or "tailscale_dns" or "termux_user";

    public const int MaxRemotePathBytes = 1024;
    private static readonly string[] RemotePathRoots = { "/sdcard", "/storage/emulated/0" };

    // Allow-list for device paths. No quotes, shell operators, redirections, backslashes or control
    // characters. Non-ASCII letters (U+00A0 and above, minus line/paragraph separators) are allowed.
    private const string RemotePathAsciiChars =
        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 ._-+,@=()[]~#%!/";

    /// <summary>Allow-list check for an Android path under /sdcard or /storage/emulated/0.</summary>
    public static bool IsValidRemotePath(string? path, out string reason)
    {
        reason = "";
        if (string.IsNullOrEmpty(path)) { reason = "remote_path is required"; return false; }
        if (System.Text.Encoding.UTF8.GetByteCount(path) > MaxRemotePathBytes) { reason = "remote_path is too long"; return false; }

        bool okRoot = false;
        foreach (string root in RemotePathRoots)
        {
            if (path == root || path.StartsWith(root + "/", StringComparison.Ordinal)) { okRoot = true; break; }
        }
        if (!okRoot) { reason = "remote_path must stay strictly under /sdcard/ or /storage/emulated/0/"; return false; }

        const string forbidden = "remote_path contains forbidden traversal or shell metacharacters";
        if (Array.IndexOf(path.Split('/'), "..") >= 0) { reason = forbidden; return false; }

        for (int i = 0; i < path.Length; i++)
        {
            char c = path[i];
            bool ok;
            if (c < 0x80)
            {
                ok = RemotePathAsciiChars.IndexOf(c) >= 0;
            }
            else if (char.IsHighSurrogate(c))
            {
                ok = i + 1 < path.Length && char.IsLowSurrogate(path[i + 1]);
                if (ok) i++;
            }
            else
            {
                ok = c >= 0xA0 && c != (char)0x2028 && c != (char)0x2029 && !char.IsLowSurrogate(c);
            }
            if (!ok) { reason = forbidden; return false; }
        }
        return true;
    }

    /// <summary>Quotes a value as one literal word for the device shell (adb joins shell arguments unquoted).</summary>
    public static string ShSingleQuote(string value) => "'" + value.Replace("'", "'\"'\"'") + "'";
}
