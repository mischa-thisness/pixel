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
