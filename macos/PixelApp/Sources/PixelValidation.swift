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
}
