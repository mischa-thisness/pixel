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
}
