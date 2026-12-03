import CryptoKit
import Darwin
import Foundation

/// Shared input validators for values that reach a process argument list, a URL or a device shell.
/// Keep the rules identical to windows/PixelWin/Services/PixelValidation.cs and the
/// "Input Validators" section of mcp/pixel_mcp.py.
enum PixelValidation {
    static let maxHostLength = 253

    // Strict RFC 1123 hostname (also covers dotted IPv4). Labels never start or end with '-'.
    private static let hostnamePattern =
        #"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\z"#

    // Bare IPv6 literal: hex groups and at least two colons (no zone id, no brackets).
    private static let ipv6Pattern = #"^[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}\z"#

    // POSIX-style login name (Termux users look like u0_a123).
    private static let sshUserPattern = #"^[A-Za-z_][A-Za-z0-9._-]{0,31}\z"#

    private static func matches(_ value: String, _ pattern: String) -> Bool {
        value.range(of: pattern, options: .regularExpression) != nil
    }

    /// True for an IP literal or strict hostname. Never true for a value that starts with '-'.
    static func isValidHost(_ value: String) -> Bool {
        if value.isEmpty || value.utf8.count > maxHostLength { return false }
        return matches(value, hostnamePattern) || matches(value, ipv6Pattern)
    }

    /// True for a strict login name. Never true for a value that starts with '-'.
    static func isValidSshUser(_ value: String) -> Bool {
        !value.isEmpty && matches(value, sshUserPattern)
    }

    static func hasConfigStringRule(_ key: String) -> Bool {
        key == "lan_ip" || key == "tailscale_ip" || key == "tailscale_dns" || key == "termux_user"
    }

    // MARK: Config file types and pixel_config updates

    private static let configPortKeys: Set<String> = ["adb_port", "tasker_port", "portal_http_port", "portal_ws_port", "termux_ssh_port"]

    /// Keys pixel_config may change. Guardrails (agent_*), the token, unredacted_notifications,
    /// transfer_dir and the mesh keys are deliberately absent: an API caller must not be able to
    /// change the settings that constrain it. The user changes those by editing the config file.
    private static let agentWritableConfigKeys: Set<String> = [
        "device_serial", "usb_serial", "lan_ip", "tailscale_ip", "tailscale_dns",
        "adb_port", "tasker_port", "portal_http_port", "portal_ws_port", "termux_ssh_port",
        "termux_user", "airpods_mac", "airpods_name", "studio_mic_name",
        "default_scrcpy_codec", "warpkm_peers"
    ]

    private static let userOnlyConfigKeys: Set<String> = [
        "agent_mcp_enabled", "agent_mcp_port", "agent_remote_token", "agent_allow_input",
        "agent_allow_file_transfer", "agent_allow_camera", "agent_allow_connection_changes",
        "agent_allow_device_config", "agent_allow_mesh_config", "unredacted_notifications",
        "agent_unredacted_notifications", "agent_mask_notification_codes", "agent_tool_profile", "transfer_dir",
        "mesh_hosts", "mesh_token_origins", "adb_path", "scrcpy_path", "tasker_auth", "tasker_allow_lan",
        "warpkm_listen", "warpkm_android_sha256"
    ]

    static func isAgentWritableConfigKey(_ key: String) -> Bool { agentWritableConfigKeys.contains(key) }
    static func isUserOnlyConfigKey(_ key: String) -> Bool { userOnlyConfigKeys.contains(key) }

    static let guardrailConfigHint =
        "Guardrail, token, notification-redaction, transfer-directory, mesh and binary-path keys are user-only. "
        + "Ask the user to edit the config file."

    /// True only for a JSON true/false (JSONSerialization also bridges the numbers 0 and 1 to Bool).
    static func isJSONBool(_ value: Any) -> Bool {
        guard let n = value as? NSNumber else { return false }
        return CFGetTypeID(n) == CFBooleanGetTypeID()
    }

    /// True only for a JSON integer: not a boolean, not a float, not a numeric string.
    static func isJSONInt(_ value: Any) -> Bool {
        guard let n = value as? NSNumber, !isJSONBool(value) else { return false }
        return !CFNumberIsFloatType(n as CFNumber)
    }

    private static let configStringTypeKeys = [
        "device_serial", "usb_serial", "lan_ip", "tailscale_ip", "tailscale_dns", "termux_user",
        "default_scrcpy_codec", "warpkm_peers", "agent_remote_token", "transfer_dir", "agent_tool_profile",
        "adb_path", "scrcpy_path", "tasker_auth", "warpkm_listen", "warpkm_android_sha256"
    ]
    private static let configIntTypeKeys = [
        "adb_port", "tasker_port", "portal_http_port", "portal_ws_port", "termux_ssh_port", "agent_mcp_port"
    ]
    private static let configBoolTypeKeys = [
        "unredacted_notifications", "agent_mcp_enabled", "agent_allow_input", "agent_allow_file_transfer",
        "agent_allow_camera", "agent_allow_connection_changes", "agent_allow_device_config", "agent_allow_mesh_config",
        "agent_unredacted_notifications", "agent_mask_notification_codes", "tasker_allow_lan"
    ]

    /// Checks the JSON type of every known key in a parsed config file. Returns nil when all are
    /// fine, otherwise a short reason. Unknown keys are ignored.
    static func configTypeError(_ obj: [String: Any]) -> String? {
        for key in configStringTypeKeys {
            if let v = obj[key], !(v is String) { return "\"\(key)\" must be a string" }
        }
        for key in configIntTypeKeys {
            if let v = obj[key], !isJSONInt(v) { return "\"\(key)\" must be an integer" }
        }
        for key in configBoolTypeKeys {
            if let v = obj[key], !isJSONBool(v) { return "\"\(key)\" must be true or false" }
        }
        if let v = obj["mesh_hosts"] {
            guard let dict = v as? [String: Any], dict.values.allSatisfy({ $0 is String }) else {
                return "\"mesh_hosts\" must be an object of strings"
            }
        }
        if let v = obj["mesh_token_origins"] {
            guard let list = v as? [Any], list.allSatisfy({ $0 is String }) else {
                return "\"mesh_token_origins\" must be a list of strings"
            }
        }
        return nil
    }

    // MARK: Mesh host URLs and the mesh token origin allow-list

    static let maxMeshUrlLength = 2048

    // scheme://host[:port][/path]. No userinfo, query or fragment; the host is a strict hostname, an
    // IPv4 address or a bracketed IPv6 literal; path segments are plain unreserved characters.
    private static let meshUrlRegex = try! NSRegularExpression(
        pattern: #"^([Hh][Tt][Tt][Pp][Ss]?)://("#
            + #"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*"#
            + #"|\[[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}\])"#
            + #"(?::([0-9]{1,5}))?((?:/[A-Za-z0-9._~-]+)*)/?\z"#
    )

    /// Strict parse of a mesh host URL (keep identical to parse_mesh_url in mcp/pixel_mcp.py and
    /// TryParseMeshUrl in PixelValidation.cs). Returns the URL without a trailing slash and its
    /// origin "scheme://host:port" (default port filled in), or nil.
    static func parseMeshUrl(_ value: String?) -> (normalized: String, origin: String)? {
        let text = (value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty || text.utf16.count > maxMeshUrlLength { return nil }
        let ns = text as NSString
        guard let m = meshUrlRegex.firstMatch(in: text, options: [], range: NSRange(location: 0, length: ns.length)),
              m.range.location == 0, m.range.length == ns.length else { return nil }
        func group(_ i: Int) -> String? {
            let r = m.range(at: i)
            return r.location == NSNotFound ? nil : ns.substring(with: r)
        }
        guard let schemeRaw = group(1), let hostRaw = group(2) else { return nil }
        let scheme = schemeRaw.lowercased()
        let host = hostRaw.lowercased()
        let path = group(4) ?? ""
        if host.utf8.count > maxHostLength + 2 { return nil }

        var port = scheme == "https" ? 443 : 80
        let portText = group(3)
        if let pt = portText {
            guard let p = Int(pt), (1...65535).contains(p) else { return nil }
            port = p
        }
        for seg in path.components(separatedBy: "/") where !seg.isEmpty {
            if seg.allSatisfy({ $0 == "." }) { return nil }
        }
        let normalized = "\(scheme)://\(host)" + (portText != nil ? ":\(port)" : "") + path
        return (normalized, "\(scheme)://\(host):\(port)")
    }

    /// Origins the user allows to receive the mesh bearer token ("mesh_token_origins", user-only).
    /// Only https origins without a path count; anything else is ignored.
    static func meshTokenOrigins(_ entries: [String]) -> Set<String> {
        var allowed = Set<String>()
        for entry in entries {
            guard let parsed = parseMeshUrl(entry), parsed.origin.hasPrefix("https://") else { continue }
            let afterScheme = parsed.normalized.dropFirst("https://".count)
            if !afterScheme.contains("/") { allowed.insert(parsed.origin) }
        }
        return allowed
    }

    static let maxConfigNameLength = 128
    private static let serialPattern = #"^[A-Za-z0-9._:-]{1,253}\z"#
    private static let macPattern = #"^[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}\z"#
    private static let warpkmPeersPattern = #"^[A-Za-z0-9._:,\[\]-]{0,1024}\z"#

    /// Type and format check for one pixel_config update (keep identical to normalize_config_update
    /// in mcp/pixel_mcp.py and PixelValidation.cs). Returns the value to store, or nil when rejected.
    static func normalizeConfigUpdate(_ key: String, _ value: Any) -> Any? {
        if configPortKeys.contains(key) {
            // JSON integer only: no booleans, floats or numeric strings.
            guard isJSONInt(value), let n = value as? NSNumber else { return nil }
            let port = n.intValue
            return (1...65535).contains(port) ? port : nil
        }
        guard let raw = value as? String else { return nil }
        var v = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let ok: Bool
        switch key {
        case "lan_ip", "tailscale_ip", "tailscale_dns", "termux_user":
            ok = isValidConfigString(key, v)
        case "device_serial", "usb_serial":
            ok = v.isEmpty || (matches(v, serialPattern) && !v.hasPrefix("-"))
        case "airpods_mac":
            ok = v.isEmpty || matches(v, macPattern)
        case "airpods_name", "studio_mic_name":
            ok = v.utf16.count <= maxConfigNameLength && !v.hasPrefix("-")
                && !v.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F })
        case "default_scrcpy_codec":
            v = v.lowercased()
            ok = v == "av1" || v == "h265" || v == "h264"
        case "warpkm_peers":
            ok = matches(v, warpkmPeersPattern)
        default:
            ok = false
        }
        return ok ? v : nil
    }

    static let maxRemotePathBytes = 1024
    private static let remotePathRoots = ["/sdcard", "/storage/emulated/0"]

    // Allow-list for device paths. No quotes, shell operators, redirections, backslashes or control
    // characters. Non-ASCII letters (U+00A0 and above, minus line/paragraph separators) are allowed.
    private static let remotePathAsciiChars = Set(
        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 ._-+,@=()[]~#%!/".unicodeScalars.map { $0.value }
    )

    /// Allow-list check for an Android path under /sdcard or /storage/emulated/0.
    /// Returns nil when the path is acceptable, otherwise the reason it was rejected.
    static func remotePathRejection(_ path: String) -> String? {
        if path.isEmpty { return "remote_path is required" }
        if path.utf8.count > maxRemotePathBytes { return "remote_path is too long" }
        guard remotePathRoots.contains(where: { path == $0 || path.hasPrefix($0 + "/") }) else {
            return "remote_path must stay strictly under /sdcard/ or /storage/emulated/0/"
        }
        let forbidden = "remote_path contains forbidden traversal or shell metacharacters"
        if path.components(separatedBy: "/").contains("..") { return forbidden }
        for scalar in path.unicodeScalars {
            let v = scalar.value
            let ok: Bool
            if v < 0x80 {
                ok = remotePathAsciiChars.contains(v)
            } else {
                ok = v >= 0xA0 && v != 0x2028 && v != 0x2029
            }
            if !ok { return forbidden }
        }
        return nil
    }

    /// Quotes a value as one literal word for the device shell (adb joins shell arguments unquoted).
    static func shSingleQuote(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\"'\"'") + "'"
    }

    static let localLinkReason = "symbolic links and junctions are not allowed inside the transfer and capture directories"
    static let localOutsideReason = "path is outside the transfer and capture directories"

    /// Expands a leading '~' or '~/' only (no '~user'), identically on every platform.
    static func expandHome(_ text: String) -> String {
        if text == "~" { return NSHomeDirectory() }
        if text.hasPrefix("~/") { return NSHomeDirectory() + "/" + String(text.dropFirst(2)) }
        return text
    }

    /// Lexical normalisation of an absolute path: drops "." and empty segments and resolves ".."
    /// without touching the file system (symlinks are not followed).
    static func normalizeAbsolutePath(_ path: String) -> String {
        var parts: [String] = []
        for seg in path.components(separatedBy: "/") {
            if seg.isEmpty || seg == "." { continue }
            if seg == ".." {
                if !parts.isEmpty { parts.removeLast() }
                continue
            }
            parts.append(seg)
        }
        return "/" + parts.joined(separator: "/")
    }

    /// True for a symlink. Does not follow the final component.
    static func isLink(_ path: String) -> Bool {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: path) else { return false }
        return (attrs[.type] as? FileAttributeType) == .typeSymbolicLink
    }

    /// Maps a caller-supplied local path into one of the allowed roots. Relative paths are taken
    /// relative to `defaultRoot`. The path is normalised lexically, must end up strictly inside a
    /// root, and no existing component below the root may be a symlink.
    /// Returns the absolute path, or nil with a reason.
    static func resolveSandboxedLocalPath(_ raw: String?, defaultRoot: String, roots: [String]) -> (path: String?, reason: String) {
        var text = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty || text.unicodeScalars.contains(where: { $0.value == 0 }) {
            return (nil, "path is empty or invalid")
        }
        text = expandHome(text)
        if !text.hasPrefix("/") { text = defaultRoot + "/" + text }
        let full = normalizeAbsolutePath(text)

        for root in roots {
            let rootFull = normalizeAbsolutePath(root)
            if full == rootFull {
                return (nil, "path must name a file inside the directory, not the directory itself")
            }
            guard rootFull != "/", full.hasPrefix(rootFull + "/") else { continue }
            var cur = rootFull
            let remainder = String(full.dropFirst(rootFull.count + 1))
            for part in remainder.components(separatedBy: "/") where !part.isEmpty {
                cur += "/" + part
                if isLink(cur) { return (nil, localLinkReason) }
            }
            return (full, "")
        }
        return (nil, localOutsideReason)
    }

    /// 'host:port' -> 'host'; bare hosts and bare IPv6 literals are returned unchanged.
    static func hostOfEndpoint(_ endpoint: String) -> String {
        let parts = endpoint.components(separatedBy: ":")
        return parts.count == 2 ? parts[0] : endpoint
    }

    /// True for adb TCP transports: 'host:port' and mDNS auto-connect serials such as
    /// 'adb-<serial>-<id>._adb-tls-connect._tcp' (which contain no colon).
    static func isNetworkSerial(_ serial: String) -> Bool {
        var s = serial.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        while s.hasSuffix(".") { s.removeLast() }
        return s.contains(":") || s.hasSuffix("._tcp")
    }

    /// An mDNS service instance (or mDNS serial) belongs to the pinned phone when it is
    /// 'adb-<pinned serial>-<id>' (Android's Wireless debugging naming).
    static func mdnsInstanceMatchesPinned(_ instance: String, _ pinned: String) -> Bool {
        let p = pinned.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if p.isEmpty || isNetworkSerial(p) { return false }
        var inst = instance.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let r = inst.range(of: "._") { inst = String(inst[..<r.lowerBound]) }
        return inst == p || inst.hasPrefix("adb-\(p)-")
    }

    /// Config keys that decide which device the tools talk to (user-only unless opted in).
    static func isDeviceTargetConfigKey(_ key: String) -> Bool {
        key == "device_serial" || key == "usb_serial" || key == "lan_ip" || key == "tailscale_ip" || key == "tailscale_dns"
    }

    static let deviceConfigHint =
        "Device address and serial keys are user-only by default. Ask the user to edit the config file, " +
        "or to set \"agent_allow_device_config\": true there."

    /// Validates the string config keys that end up in ssh/adb/HTTP targets. An empty value means
    /// "not configured" and is accepted. Keys without a format rule return true.
    static func isValidConfigString(_ key: String, _ value: String) -> Bool {
        if value.isEmpty { return true }
        switch key {
        case "lan_ip", "tailscale_ip", "tailscale_dns":
            return isValidHost(value)
        case "termux_user":
            return isValidSshUser(value)
        default:
            return true
        }
    }

    // MARK: - HTTP request checks

    // DNS-rebinding defence: a page that rebinds its own name to 127.0.0.1 still sends that name in Host.
    // Accept only localhost, IP literals (a rebinding attack needs a DNS name) and the names the user lists
    // in PIXEL_MCP_ALLOWED_HOSTS (comma separated, e.g. a MagicDNS name for remote mode). Keep the rules
    // identical to host_header_allowed in mcp/pixel_mcp.py and PixelValidation.IsAllowedHostHeader (C#).
    private static let hostIpv4Pattern = #"^\d{1,3}(?:\.\d{1,3}){3}\z"#
    private static let hostIpv6Pattern = #"^[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*\z"#
    private static let hostPortPattern = #"^\d{1,5}\z"#

    static let hostNotAllowedHint =
        "Connect through 127.0.0.1, localhost or an IP address. To use a host name (for example a MagicDNS " +
        "name in remote mode), list it in PIXEL_MCP_ALLOWED_HOSTS (comma separated)."

    static let jsonContentTypeHint = "POST bodies must be sent with 'Content-Type: application/json'."

    private static func normalizeHostName(_ value: String) -> String {
        var v = value.trimmingCharacters(in: .whitespaces).lowercased()
        while v.hasSuffix(".") { v.removeLast() }
        return v
    }

    static func allowedHostNames() -> [String] {
        let raw = ProcessInfo.processInfo.environment["PIXEL_MCP_ALLOWED_HOSTS"] ?? ""
        return raw.split(whereSeparator: { $0 == "," || $0.isWhitespace })
            .map { normalizeHostName(String($0)) }
            .filter { !$0.isEmpty }
    }

    /// True when a request's Host header names this machine. A missing or empty Host is allowed:
    /// browsers always send one, so only non-browser clients omit it.
    static func isAllowedHostHeader(_ value: String?, extra: [String]? = nil) -> Bool {
        let v = (value ?? "").trimmingCharacters(in: .whitespaces)
        if v.isEmpty { return true }
        if v.hasPrefix("[") {
            guard let end = v.firstIndex(of: "]") else { return false }
            let inner = String(v[v.index(after: v.startIndex)..<end])
            let rest = String(v[v.index(after: end)...])
            if !rest.isEmpty && !(rest.hasPrefix(":") && matches(String(rest.dropFirst()), hostPortPattern)) { return false }
            return matches(inner, hostIpv6Pattern)
        }
        let colons = v.filter { $0 == ":" }.count
        if colons > 1 { return false }
        var name = v
        if colons == 1, let idx = v.firstIndex(of: ":") {
            name = String(v[..<idx])
            if !matches(String(v[v.index(after: idx)...]), hostPortPattern) { return false }
        }
        name = normalizeHostName(name)
        if name.isEmpty { return false }
        if name == "localhost" || matches(name, hostIpv4Pattern) { return true }
        return (extra ?? allowedHostNames()).contains(name)
    }

    /// application/json or an application/*+json media type (parameters such as charset are ignored).
    static func isJsonContentType(_ value: String?) -> Bool {
        let media = ((value ?? "").split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? "")
            .trimmingCharacters(in: .whitespaces).lowercased()
        return media == "application/json" || (media.hasPrefix("application/") && media.hasSuffix("+json"))
    }

    // MARK: Tasker HTTP bridge transport
    //
    // Keep identical to tasker_hosts / tasker_auth_headers in mcp/pixel_mcp.py and PixelValidation.cs.
    // The bridge is plain HTTP, so it only goes to tailscale_ip when that is an IP literal inside the
    // Tailscale ranges (WireGuard-encrypted), and to lan_ip only when the user set tasker_allow_lan
    // AND tasker_auth "hmac" and it is a private (RFC 1918 / ULA) IP literal. "bearer" (default)
    // sends the token; "hmac" sends only a signature.

    static let taskerAuthScheme = "hmac-sha256-v1"

    /// "bearer" when unset (legacy default), "bearer" or "hmac" when set, "hmac" for anything else.
    static func taskerAuthMode(_ value: String) -> String {
        let mode = value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if mode.isEmpty { return "bearer" }
        return (mode == "bearer" || mode == "hmac") ? mode : "hmac"
    }

    /// Strict IPv4 dotted quad (no leading zeros) or IPv6 literal (no zone id) as bytes, else nil.
    static func parseIPLiteral(_ value: String) -> [UInt8]? {
        if value.isEmpty || value.contains("%") { return nil }
        if value.contains(":") {
            guard matches(value, ipv6Pattern) else { return nil }
            var addr = in6_addr()
            let rc = value.withCString { inet_pton(AF_INET6, $0, &addr) }
            guard rc == 1 else { return nil }
            return withUnsafeBytes(of: &addr) { Array($0) }
        }
        let parts = value.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var out: [UInt8] = []
        for p in parts {
            guard !p.isEmpty, p.count <= 3, !(p.count > 1 && p.first == "0"),
                  p.allSatisfy({ $0 >= "0" && $0 <= "9" }), let v = Int(p), v <= 255 else { return nil }
            out.append(UInt8(v))
        }
        return out
    }

    private static func inPrefix(_ addr: [UInt8], _ net: [UInt8], _ bits: Int) -> Bool {
        guard addr.count == net.count else { return false }
        for i in 0..<bits {
            let mask = UInt8(0x80 >> (i % 8))
            if (addr[i / 8] & mask) != (net[i / 8] & mask) { return false }
        }
        return true
    }

    private static func isTailnetAddress(_ a: [UInt8]) -> Bool {
        inPrefix(a, [100, 64, 0, 0], 10)
            || inPrefix(a, [0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], 48)
    }

    private static func isPrivateLanAddress(_ a: [UInt8]) -> Bool {
        inPrefix(a, [10, 0, 0, 0], 8)
            || inPrefix(a, [172, 16, 0, 0], 12)
            || inPrefix(a, [192, 168, 0, 0], 16)
            || inPrefix(a, [0xfc, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], 7)
    }

    private static func urlHost(_ a: [UInt8]) -> String {
        if a.count == 4 { return a.map { String($0) }.joined(separator: ".") }
        var addr = in6_addr()
        withUnsafeMutableBytes(of: &addr) { buf in
            for (i, b) in a.enumerated() { buf[i] = b }
        }
        var text = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
        guard inet_ntop(AF_INET6, &addr, &text, socklen_t(INET6_ADDRSTRLEN)) != nil else { return "" }
        return "[" + String(cString: text) + "]"
    }

    /// URL host parts the Tasker tier may contact, in order (tailnet first).
    static func taskerHosts(tailscaleIP: String, lanIP: String, allowLan: Bool, authMode: String) -> [String] {
        var hosts: [String] = []
        if let ts = parseIPLiteral(tailscaleIP.trimmingCharacters(in: .whitespacesAndNewlines)), isTailnetAddress(ts) {
            let h = urlHost(ts)
            if !h.isEmpty { hosts.append(h) }
        }
        if allowLan && taskerAuthMode(authMode) == "hmac",
           let lan = parseIPLiteral(lanIP.trimmingCharacters(in: .whitespacesAndNewlines)), isPrivateLanAddress(lan) {
            let h = urlHost(lan)
            if !h.isEmpty && !hosts.contains(h) { hosts.append(h) }
        }
        return hosts
    }

    private static func hex<D: Sequence>(_ bytes: D) -> String where D.Element == UInt8 {
        bytes.map { String(format: "%02x", $0) }.joined()
    }

    // MARK: WarpKM Android peer

    static let warpkmPeerPort = 48890

    /// Listen address for the WarpKM peer started on the phone (user-only "warpkm_listen").
    /// "auto" (default, also for unknown values) binds to the phone's tailscale_ip when it is an IP
    /// in the Tailscale ranges, else to lan_ip when it is a private IP; "tailnet" / "lan" force one
    /// of them; "all" restores the old all-interfaces ":48890". nil = no usable address.
    static func warpkmListenAddress(mode: String, tailscaleIP: String, lanIP: String) -> String? {
        let m = mode.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if m == "all" { return ":\(warpkmPeerPort)" }
        var tsHost: String? = nil
        if let ts = parseIPLiteral(tailscaleIP.trimmingCharacters(in: .whitespacesAndNewlines)), isTailnetAddress(ts) {
            tsHost = urlHost(ts)
        }
        var lanHost: String? = nil
        if let lan = parseIPLiteral(lanIP.trimmingCharacters(in: .whitespacesAndNewlines)), isPrivateLanAddress(lan) {
            lanHost = urlHost(lan)
        }
        let host: String?
        switch m {
        case "tailnet": host = tsHost
        case "lan": host = lanHost
        default: host = tsHost ?? lanHost
        }
        guard let h = host, !h.isEmpty else { return nil }
        return "\(h):\(warpkmPeerPort)"
    }

    /// Lowercase hex SHA-256 of a file's contents, or nil when it cannot be read.
    static func sha256Hex(ofFile path: String) -> String? {
        guard let data = FileManager.default.contents(atPath: path) else { return nil }
        return hex(SHA256.hash(data: data))
    }

    /// Auth headers for one Tasker request. "bearer" sends the token; "hmac" sends X-Pixel-Auth,
    /// X-Pixel-Timestamp, X-Pixel-Nonce and X-Pixel-Signature = hex(HMAC-SHA256(token,
    /// METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + hex(SHA256(body)))) and never
    /// the token itself. Test vector: token "example-tasker-token", POST /clipboard/set, 1700000000,
    /// nonce 00112233445566778899aabbccddeeff, body {"text": "hi"} gives
    /// ce13c7ef586009e1df022600df2f05416266b2e5fcf4eb94c38d354da1490e6f.
    static func taskerAuthHeaders(token: String, mode: String, method: String, path: String, body: Data,
                                  timestamp: Int? = nil, nonce: String? = nil) -> [(String, String)] {
        if token.isEmpty { return [] }
        if mode == "bearer" {
            return [("Authorization", "Bearer \(token)"), ("X-Token", token)]
        }
        let ts = String(timestamp ?? Int(Date().timeIntervalSince1970))
        let nc: String
        if let nonce, !nonce.isEmpty {
            nc = nonce
        } else {
            var rng = SystemRandomNumberGenerator()
            nc = hex((0..<16).map { _ in UInt8.random(in: 0...255, using: &rng) })
        }
        let bodyHash = hex(SHA256.hash(data: body))
        let msg = [method.uppercased(), path, ts, nc, bodyHash].joined(separator: "\n")
        let mac = HMAC<SHA256>.authenticationCode(for: Data(msg.utf8), using: SymmetricKey(data: Data(token.utf8)))
        return [
            ("X-Pixel-Auth", taskerAuthScheme),
            ("X-Pixel-Timestamp", ts),
            ("X-Pixel-Nonce", nc),
            ("X-Pixel-Signature", hex(mac)),
        ]
    }
}
