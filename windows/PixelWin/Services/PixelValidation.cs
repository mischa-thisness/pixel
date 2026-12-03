using System.IO;
using System.Text.Json;
using System.Text.Json.Nodes;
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

    /// <summary>
    /// Keys pixel_config may change. Guardrails (agent_*), the token, unredacted_notifications,
    /// transfer_dir and the mesh keys are deliberately absent: an API caller must not be able to
    /// change the settings that constrain it. The user changes those by editing the config file.
    /// </summary>
    public static bool IsAgentWritableConfigKey(string key) => key is
        "device_serial" or "usb_serial" or "lan_ip" or "tailscale_ip" or "tailscale_dns"
        or "adb_port" or "tasker_port" or "portal_http_port" or "portal_ws_port" or "termux_ssh_port"
        or "termux_user" or "airpods_mac" or "airpods_name" or "studio_mic_name"
        or "default_scrcpy_codec" or "warpkm_peers";

    public static bool IsUserOnlyConfigKey(string key) => key is
        "agent_mcp_enabled" or "agent_mcp_port" or "agent_remote_token" or "agent_allow_input"
        or "agent_allow_file_transfer" or "agent_allow_camera" or "agent_allow_connection_changes"
        or "agent_allow_device_config" or "agent_allow_mesh_config" or "unredacted_notifications"
        or "agent_unredacted_notifications" or "agent_mask_notification_codes" or "agent_tool_profile"
        or "transfer_dir" or "mesh_hosts" or "mesh_token_origins" or "adb_path" or "scrcpy_path"
        or "tasker_auth" or "tasker_allow_lan" or "warpkm_listen" or "warpkm_android_sha256";

    public const string GuardrailConfigHint =
        "Guardrail, token, notification-redaction, transfer-directory, mesh and binary-path keys are user-only. " +
        "Ask the user to edit the config file.";

    public const int MaxMeshUrlLength = 2048;

    // scheme://host[:port][/path]. No userinfo, query or fragment; the host is a strict hostname, an
    // IPv4 address or a bracketed IPv6 literal; path segments are plain unreserved characters.
    private static readonly Regex MeshUrlRegex = new(
        @"^([Hh][Tt][Tt][Pp][Ss]?)://(" +
        @"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*" +
        @"|\[[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}\])" +
        @"(?::([0-9]{1,5}))?((?:/[A-Za-z0-9._~-]+)*)/?\z",
        RegexOptions.CultureInvariant);

    /// <summary>
    /// Strict parse of a mesh host URL (keep identical to parse_mesh_url in mcp/pixel_mcp.py and
    /// PixelValidation.swift). On success <paramref name="normalized"/> has no trailing slash and
    /// <paramref name="origin"/> is "scheme://host:port" with the default port filled in.
    /// </summary>
    public static bool TryParseMeshUrl(string? value, out string normalized, out string origin)
    {
        normalized = "";
        origin = "";
        string text = (value ?? "").Trim();
        if (text.Length == 0 || text.Length > MaxMeshUrlLength) return false;
        Match m = MeshUrlRegex.Match(text);
        if (!m.Success) return false;

        string scheme = m.Groups[1].Value.ToLowerInvariant();
        string host = m.Groups[2].Value.ToLowerInvariant();
        string path = m.Groups[4].Value;
        if (host.Length > MaxHostLength + 2) return false;

        int port = scheme == "https" ? 443 : 80;
        bool explicitPort = m.Groups[3].Success;
        if (explicitPort)
        {
            if (!int.TryParse(m.Groups[3].Value, System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out port)
                || port < 1 || port > 65535)
                return false;
        }
        foreach (string seg in path.Split('/'))
        {
            if (seg.Length > 0 && seg.Trim('.').Length == 0) return false;
        }

        normalized = $"{scheme}://{host}" + (explicitPort ? $":{port}" : "") + path;
        origin = $"{scheme}://{host}:{port}";
        return true;
    }

    /// <summary>
    /// Origins the user allows to receive the mesh bearer token ("mesh_token_origins", user-only).
    /// Only https origins without a path count; anything else is ignored.
    /// </summary>
    public static HashSet<string> MeshTokenOrigins(IEnumerable<string>? entries)
    {
        var allowed = new HashSet<string>(StringComparer.Ordinal);
        foreach (string entry in entries ?? Array.Empty<string>())
        {
            if (TryParseMeshUrl(entry, out string normalized, out string origin)
                && origin.StartsWith("https://", StringComparison.Ordinal)
                && normalized.IndexOf('/', "https://".Length) < 0)
                allowed.Add(origin);
        }
        return allowed;
    }

    public const int MaxConfigNameLength = 128;
    private static readonly Regex SerialRegex = new(@"^[A-Za-z0-9._:-]{1,253}\z", RegexOptions.CultureInvariant);
    private static readonly Regex MacRegex = new(@"^[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}\z", RegexOptions.CultureInvariant);
    private static readonly Regex WarpkmPeersRegex = new(@"^[A-Za-z0-9._:,\[\]-]{0,1024}\z", RegexOptions.CultureInvariant);

    /// <summary>
    /// Type and format check for one pixel_config update (keep identical to normalize_config_update
    /// in mcp/pixel_mcp.py and PixelValidation.swift). Returns the value to store on success.
    /// </summary>
    public static bool TryNormalizeConfigUpdate(string key, JsonNode? value, out JsonNode? normalized)
    {
        normalized = null;
        if (value is not JsonValue jv) return false;
        JsonValueKind kind = jv.GetValueKind();

        if (key is "adb_port" or "tasker_port" or "portal_http_port" or "portal_ws_port" or "termux_ssh_port")
        {
            // JSON integer only: no booleans, floats or numeric strings.
            if (kind != JsonValueKind.Number || !jv.TryGetValue<int>(out int port) || port < 1 || port > 65535) return false;
            normalized = JsonValue.Create(port);
            return true;
        }

        if (kind != JsonValueKind.String || !jv.TryGetValue<string>(out string? raw) || raw == null) return false;
        string v = raw.Trim();
        bool ok;
        switch (key)
        {
            case "lan_ip" or "tailscale_ip" or "tailscale_dns" or "termux_user":
                ok = IsValidConfigString(key, v);
                break;
            case "device_serial" or "usb_serial":
                ok = v.Length == 0 || (SerialRegex.IsMatch(v) && !v.StartsWith('-'));
                break;
            case "airpods_mac":
                ok = v.Length == 0 || MacRegex.IsMatch(v);
                break;
            case "airpods_name" or "studio_mic_name":
                ok = v.Length <= MaxConfigNameLength && !v.StartsWith('-');
                foreach (char ch in v)
                {
                    if (ch < 0x20 || ch == 0x7F) { ok = false; break; }
                }
                break;
            case "default_scrcpy_codec":
                v = v.ToLowerInvariant();
                ok = v is "av1" or "h265" or "h264";
                break;
            case "warpkm_peers":
                ok = WarpkmPeersRegex.IsMatch(v);
                break;
            default:
                ok = false;
                break;
        }
        if (!ok) return false;
        normalized = JsonValue.Create(v);
        return true;
    }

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

    public const string LocalLinkReason = "symbolic links and junctions are not allowed inside the transfer and capture directories";
    public const string LocalOutsideReason = "path is outside the transfer and capture directories";

    /// <summary>Expands a leading '~' or '~/' only (no '~user'), identically on every platform.</summary>
    public static string ExpandHome(string text)
    {
        string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        if (text == "~") return home;
        if (text.StartsWith("~/", StringComparison.Ordinal) || text.StartsWith("~\\", StringComparison.Ordinal))
            return Path.Combine(home, text[2..]);
        return text;
    }

    /// <summary>True for a symlink or junction. Does not follow the final component.</summary>
    public static bool IsLink(string path)
    {
        FileAttributes attrs;
        try { attrs = File.GetAttributes(path); }
        catch { return false; }
        if ((attrs & FileAttributes.ReparsePoint) == 0) return false;
        try
        {
            // Name-surrogate reparse points only (symlink, junction); cloud placeholder files are not links.
            FileSystemInfo info = (attrs & FileAttributes.Directory) != 0 ? new DirectoryInfo(path) : new FileInfo(path);
            return info.LinkTarget != null;
        }
        catch { return true; }
    }

    /// <summary>
    /// Maps a caller-supplied local path into one of the allowed roots. Relative paths are taken
    /// relative to <paramref name="defaultRoot"/>. The path is normalised lexically, must end up
    /// strictly inside a root, and no existing component below the root may be a symlink or junction.
    /// Returns the absolute path, or null with a reason.
    /// </summary>
    public static string? ResolveSandboxedLocalPath(string? raw, string defaultRoot, IReadOnlyList<string> roots, out string reason)
    {
        reason = "";
        string text = (raw ?? "").Trim();
        if (text.Length == 0 || text.IndexOf('\0') >= 0) { reason = "path is empty or invalid"; return null; }

        string full;
        try
        {
            text = ExpandHome(text);
            full = Path.TrimEndingDirectorySeparator(Path.GetFullPath(Path.IsPathFullyQualified(text) ? text : Path.Combine(defaultRoot, text)));
        }
        catch (Exception)
        {
            reason = "path is empty or invalid";
            return null;
        }

        foreach (string root in roots)
        {
            string rootFull = Path.TrimEndingDirectorySeparator(Path.GetFullPath(root));
            if (string.Equals(full, rootFull, StringComparison.OrdinalIgnoreCase))
            {
                reason = "path must name a file inside the directory, not the directory itself";
                return null;
            }
            if (!full.StartsWith(rootFull + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
                continue;

            string cur = rootFull;
            foreach (string part in full[(rootFull.Length + 1)..].Split(Path.DirectorySeparatorChar, StringSplitOptions.RemoveEmptyEntries))
            {
                cur = cur + Path.DirectorySeparatorChar + part;
                if (IsLink(cur)) { reason = LocalLinkReason; return null; }
            }
            return full;
        }

        reason = LocalOutsideReason;
        return null;
    }

    /// <summary>'host:port' -> 'host'; bare hosts and bare IPv6 literals are returned unchanged.</summary>
    public static string HostOfEndpoint(string endpoint)
    {
        int first = endpoint.IndexOf(':');
        return first >= 0 && first == endpoint.LastIndexOf(':') ? endpoint[..first] : endpoint;
    }

    /// <summary>True for adb TCP transports: 'host:port' and mDNS auto-connect serials such as
    /// 'adb-&lt;serial&gt;-&lt;id&gt;._adb-tls-connect._tcp' (which contain no colon).</summary>
    public static bool IsNetworkSerial(string serial)
    {
        string s = serial.Trim().TrimEnd('.');
        return s.Contains(':') || s.EndsWith("._tcp", StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>An mDNS service instance (or mDNS serial) belongs to the pinned phone when it is
    /// 'adb-&lt;pinned serial&gt;-&lt;id&gt;' (Android's Wireless debugging naming).</summary>
    public static bool MdnsInstanceMatchesPinned(string instance, string pinned)
    {
        string p = pinned.Trim();
        if (p.Length == 0 || IsNetworkSerial(p)) return false;
        string inst = instance.Trim();
        int dot = inst.IndexOf("._", StringComparison.Ordinal);
        if (dot >= 0) inst = inst[..dot];
        return inst.Equals(p, StringComparison.OrdinalIgnoreCase)
            || inst.StartsWith("adb-" + p + "-", StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>Config keys that decide which device the tools talk to (user-only unless opted in).</summary>
    public static bool IsDeviceTargetConfigKey(string key) =>
        key is "device_serial" or "usb_serial" or "lan_ip" or "tailscale_ip" or "tailscale_dns";

    public const string DeviceConfigHint =
        "Device address and serial keys are user-only by default. Ask the user to edit the config file, " +
        "or to set \"agent_allow_device_config\": true there.";

    // DNS-rebinding defence: a page that rebinds its own name to 127.0.0.1 still sends that name in Host.
    // Accept only localhost, IP literals (a rebinding attack needs a DNS name) and the names the user lists
    // in PIXEL_MCP_ALLOWED_HOSTS (comma separated, e.g. a MagicDNS name for remote mode). Keep the rules
    // identical to host_header_allowed in mcp/pixel_mcp.py and PixelValidation.isAllowedHostHeader (Swift).
    private static readonly Regex HostIpv4Regex = new(@"^\d{1,3}(?:\.\d{1,3}){3}\z", RegexOptions.CultureInvariant);
    private static readonly Regex HostIpv6Regex = new(@"^[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*\z", RegexOptions.CultureInvariant);
    private static readonly Regex HostPortRegex = new(@"^\d{1,5}\z", RegexOptions.CultureInvariant);

    public const string HostNotAllowedHint =
        "Connect through 127.0.0.1, localhost or an IP address. To use a host name (for example a MagicDNS " +
        "name in remote mode), list it in PIXEL_MCP_ALLOWED_HOSTS (comma separated).";

    public const string JsonContentTypeHint = "POST bodies must be sent with 'Content-Type: application/json'.";

    private static string NormalizeHostName(string value) => value.Trim().ToLowerInvariant().TrimEnd('.');

    public static List<string> AllowedHostNames()
    {
        string raw = Environment.GetEnvironmentVariable("PIXEL_MCP_ALLOWED_HOSTS") ?? "";
        return raw.Split(new[] { ',', ' ', '\t', '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
            .Select(NormalizeHostName)
            .Where(h => h.Length > 0)
            .ToList();
    }

    /// <summary>
    /// True when a request's Host header names this machine. A missing or empty Host is allowed:
    /// browsers always send one, so only non-browser clients omit it.
    /// </summary>
    public static bool IsAllowedHostHeader(string? value, IReadOnlyCollection<string>? extra = null)
    {
        string v = (value ?? "").Trim();
        if (v.Length == 0) return true;
        if (v.StartsWith('['))
        {
            int end = v.IndexOf(']');
            if (end < 0) return false;
            string rest = v[(end + 1)..];
            if (rest.Length > 0 && !(rest.StartsWith(':') && HostPortRegex.IsMatch(rest[1..]))) return false;
            return HostIpv6Regex.IsMatch(v[1..end]);
        }
        int colons = v.Count(c => c == ':');
        if (colons > 1) return false;
        string name = v;
        if (colons == 1)
        {
            int idx = v.IndexOf(':');
            name = v[..idx];
            if (!HostPortRegex.IsMatch(v[(idx + 1)..])) return false;
        }
        name = NormalizeHostName(name);
        if (name.Length == 0) return false;
        if (name == "localhost" || HostIpv4Regex.IsMatch(name)) return true;
        return (extra ?? AllowedHostNames()).Contains(name);
    }

    /// <summary>application/json or an application/*+json media type (parameters such as charset are ignored).</summary>
    public static bool IsJsonContentType(string? value)
    {
        string media = (value ?? "").Split(';', 2)[0].Trim().ToLowerInvariant();
        return media == "application/json" || (media.StartsWith("application/", StringComparison.Ordinal) && media.EndsWith("+json", StringComparison.Ordinal));
    }

    // -------------------------------------------------------------------------
    // Tasker HTTP bridge transport (keep identical to tasker_hosts / tasker_auth_headers in
    // mcp/pixel_mcp.py and PixelValidation.swift). The bridge is plain HTTP, so it only goes to
    // tailscale_ip when that is an IP literal inside the Tailscale ranges (WireGuard-encrypted), and
    // to lan_ip only when the user set tasker_allow_lan AND tasker_auth "hmac" and it is a private
    // (RFC 1918 / ULA) IP literal. "bearer" (default) sends the token; "hmac" sends only a signature.
    // -------------------------------------------------------------------------

    public const string TaskerAuthScheme = "hmac-sha256-v1";

    /// <summary>"bearer" when unset (legacy default), "bearer" or "hmac" when set, "hmac" for anything else.</summary>
    public static string TaskerAuthMode(string? value)
    {
        string mode = (value ?? "").Trim().ToLowerInvariant();
        if (mode.Length == 0) return "bearer";
        return mode is "bearer" or "hmac" ? mode : "hmac";
    }

    /// <summary>Strict IPv4 dotted quad (no leading zeros) or IPv6 literal (no zone id) as bytes, else null.</summary>
    internal static byte[]? ParseIpLiteral(string? value)
    {
        if (string.IsNullOrEmpty(value) || value.Contains('%')) return null;
        if (value.Contains(':'))
        {
            if (!Ipv6Regex.IsMatch(value)
                || !System.Net.IPAddress.TryParse(value, out var v6)
                || v6.AddressFamily != System.Net.Sockets.AddressFamily.InterNetworkV6) return null;
            return v6.GetAddressBytes();
        }
        string[] parts = value.Split('.');
        if (parts.Length != 4) return null;
        var bytes = new byte[4];
        for (int i = 0; i < 4; i++)
        {
            string p = parts[i];
            if (p.Length == 0 || p.Length > 3 || (p.Length > 1 && p[0] == '0')) return null;
            foreach (char c in p) if (c < '0' || c > '9') return null;
            int v = int.Parse(p, System.Globalization.CultureInfo.InvariantCulture);
            if (v > 255) return null;
            bytes[i] = (byte)v;
        }
        return bytes;
    }

    private static bool InPrefix(byte[] addr, byte[] net, int bits)
    {
        if (addr.Length != net.Length) return false;
        for (int i = 0; i < bits; i++)
        {
            int mask = 0x80 >> (i % 8);
            if ((addr[i / 8] & mask) != (net[i / 8] & mask)) return false;
        }
        return true;
    }

    private static bool IsTailnetAddress(byte[] a) =>
        InPrefix(a, new byte[] { 100, 64, 0, 0 }, 10)
        || InPrefix(a, new byte[] { 0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 }, 48);

    private static bool IsPrivateLanAddress(byte[] a) =>
        InPrefix(a, new byte[] { 10, 0, 0, 0 }, 8)
        || InPrefix(a, new byte[] { 172, 16, 0, 0 }, 12)
        || InPrefix(a, new byte[] { 192, 168, 0, 0 }, 16)
        || InPrefix(a, new byte[] { 0xfc, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 }, 7);

    private static string UrlHost(byte[] a)
    {
        string s = new System.Net.IPAddress(a).ToString();
        return a.Length == 16 ? "[" + s + "]" : s;
    }

    /// <summary>URL host parts the Tasker tier may contact, in order (tailnet first).</summary>
    public static List<string> TaskerHosts(string? tailscaleIp, string? lanIp, bool allowLan, string? authMode)
    {
        var hosts = new List<string>();
        byte[]? ts = ParseIpLiteral((tailscaleIp ?? "").Trim());
        if (ts != null && IsTailnetAddress(ts)) hosts.Add(UrlHost(ts));
        if (allowLan && TaskerAuthMode(authMode) == "hmac")
        {
            byte[]? lan = ParseIpLiteral((lanIp ?? "").Trim());
            if (lan != null && IsPrivateLanAddress(lan))
            {
                string h = UrlHost(lan);
                if (!hosts.Contains(h)) hosts.Add(h);
            }
        }
        return hosts;
    }

    /// <summary>
    /// Auth headers for one Tasker request. "bearer" sends the token; "hmac" sends X-Pixel-Auth,
    /// X-Pixel-Timestamp, X-Pixel-Nonce and X-Pixel-Signature = hex(HMAC-SHA256(token,
    /// METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + hex(SHA256(body)))) and never
    /// the token itself (lowercase hex, TIMESTAMP in Unix seconds).
    /// Test vector: token "example-tasker-token", POST /clipboard/set, 1700000000,
    /// nonce 00112233445566778899aabbccddeeff, body {"text": "hi"} gives
    /// ce13c7ef586009e1df022600df2f05416266b2e5fcf4eb94c38d354da1490e6f.
    /// </summary>
    public static List<KeyValuePair<string, string>> TaskerAuthHeaders(
        string token, string mode, string method, string path, byte[] body, long? timestamp = null, string? nonce = null)
    {
        var headers = new List<KeyValuePair<string, string>>();
        if (string.IsNullOrEmpty(token)) return headers;
        if (mode == "bearer")
        {
            headers.Add(new("Authorization", "Bearer " + token));
            headers.Add(new("X-Token", token));
            return headers;
        }
        string ts = (timestamp ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds()).ToString(System.Globalization.CultureInfo.InvariantCulture);
        string nc = string.IsNullOrEmpty(nonce)
            ? Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant()
            : nonce;
        string bodyHash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(body)).ToLowerInvariant();
        string msg = string.Join("\n", method.ToUpperInvariant(), path, ts, nc, bodyHash);
        byte[] sig = System.Security.Cryptography.HMACSHA256.HashData(
            System.Text.Encoding.UTF8.GetBytes(token), System.Text.Encoding.UTF8.GetBytes(msg));
        headers.Add(new("X-Pixel-Auth", TaskerAuthScheme));
        headers.Add(new("X-Pixel-Timestamp", ts));
        headers.Add(new("X-Pixel-Nonce", nc));
        headers.Add(new("X-Pixel-Signature", Convert.ToHexString(sig).ToLowerInvariant()));
        return headers;
    }
}
