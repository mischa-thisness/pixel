import Foundation
import Darwin

/// Why no device is usable, with the next step for the user. Codes, messages and hints are kept
/// identical to PixelPreflight.cs and the preflight helpers in mcp/pixel_mcp.py.
struct DeviceProblem: Equatable {
    let code: String
    let message: String
    let hint: String

    var describe: String { "\(message) \(hint)" }
}

/// Resolved adb / scrcpy paths ("" when missing) and parsed versions (nil when unknown).
struct ToolVersions {
    var adbPath: String = ""
    var adbVersion: [Int]? = nil
    var scrcpyPath: String = ""
    var scrcpyVersion: [Int]? = nil
}

/// Dependency preflight shared by the menu bar app, the CLI (`pixel doctor`) and the agent API:
/// where adb and scrcpy are, which versions they are, and what `adb devices` says about the phone.
enum PixelPreflight {
    /// Every mirror mode passes --hwdec (scrcpy 5.0) and Flex Display needs --flex-display (4.0).
    static let minScrcpyVersion = "5.0"
    /// `adb mdns services` and TLS Wireless debugging discovery need platform-tools 31 or newer.
    static let minAdbVersion = "31.0.0"
    private static let minScrcpy = [5, 0, 0]
    private static let minAdb = [31, 0, 0]

    static let adbInstallHint =
        "Install Android platform-tools: brew install android-platform-tools. "
        + "Or point the ADB environment variable or \"adb_path\" in ~/.config/pixel/config.json at the adb binary."
    static let scrcpyInstallHint =
        "Install scrcpy 5.0 or newer: brew install scrcpy. "
        + "Or point the SCRCPY environment variable or \"scrcpy_path\" in ~/.config/pixel/config.json at the scrcpy binary."
    static let scrcpyUpgradeHint = "Update scrcpy: brew upgrade scrcpy"
    static let adbUpgradeHint = "Update Android platform-tools: brew upgrade android-platform-tools"

    // MARK: Binary resolution

    /// Absolute path of adb / scrcpy, or nil when none is installed. Order: the ADB / SCRCPY
    /// environment variable, "adb_path" / "scrcpy_path" from the config file, Homebrew
    /// (/opt/homebrew, /usr/local), ~/.local/bin, MacPorts (/opt/local/bin), the Android SDK (adb:
    /// $ANDROID_HOME, $ANDROID_SDK_ROOT, ~/Library/Android/sdk), then absolute PATH entries.
    /// Apps started by launchd get a minimal PATH, which is why the fixed locations come first.
    static func resolveBinary(_ name: String, configured: String) -> String? {
        for candidate in binaryCandidates(name, configured: configured) where isUsableBinary(candidate, name) {
            return (candidate as NSString).standardizingPath
        }
        return nil
    }

    /// Why an explicit override (environment variable or config key) is not used, or nil.
    static func overrideProblem(_ name: String, configured: String) -> String? {
        let envKey = name == "adb" ? "ADB" : "SCRCPY"
        let envVal = (ProcessInfo.processInfo.environment[envKey] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !envVal.isEmpty && !isUsableBinary(expandUserPath(envVal), name) {
            return "\(envKey)=\(redactHome(envVal)) is not an existing \(name) executable (absolute path); it is ignored."
        }
        let cfgVal = configured.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cfgVal.isEmpty && !isUsableBinary(expandUserPath(cfgVal), name) {
            return "\"\(name)_path\": \"\(redactHome(cfgVal))\" is not an existing \(name) executable (absolute path); it is ignored."
        }
        return nil
    }

    private static func isUsableBinary(_ path: String, _ name: String) -> Bool {
        guard path.hasPrefix("/"), (path as NSString).lastPathComponent == name else { return false }
        return FileManager.default.isExecutableFile(atPath: path)
    }

    private static func binaryCandidates(_ name: String, configured: String) -> [String] {
        let env = ProcessInfo.processInfo.environment
        let home = NSHomeDirectory()
        var out: [String] = []
        let envVal = (env[name == "adb" ? "ADB" : "SCRCPY"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !envVal.isEmpty { out.append(expandUserPath(envVal)) }
        let cfgVal = configured.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cfgVal.isEmpty { out.append(expandUserPath(cfgVal)) }
        out += ["/opt/homebrew/bin/\(name)", "/usr/local/bin/\(name)", home + "/.local/bin/\(name)", "/opt/local/bin/\(name)"]
        if name == "adb" {
            for key in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
                let sdk = (env[key] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                if !sdk.isEmpty { out.append(sdk + "/platform-tools/adb") }
            }
            out.append(home + "/Library/Android/sdk/platform-tools/adb")
        }
        // PATH last, absolute entries only: a relative entry resolves against the current directory.
        for dir in (env["PATH"] ?? "").split(separator: ":").map(String.init) where dir.hasPrefix("/") {
            out.append(dir + "/" + name)
        }
        return out
    }

    static func expandUserPath(_ value: String) -> String {
        let v = value.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
        return (v as NSString).expandingTildeInPath
    }

    /// The home directory shown as ~ so reports can be pasted into bug reports.
    static func redactHome(_ path: String) -> String {
        let home = NSHomeDirectory()
        if home.count > 1 && path.hasPrefix(home) {
            return "~" + String(path.dropFirst(home.count))
        }
        return path
    }

    // MARK: Versions

    private static func firstMatch(_ pattern: String, in text: String) -> [String]? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.anchorsMatchLines]) else { return nil }
        let ns = text as NSString
        guard let m = re.firstMatch(in: text, options: [], range: NSRange(location: 0, length: ns.length)) else { return nil }
        var groups: [String] = []
        for i in 1..<m.numberOfRanges {
            let r = m.range(at: i)
            groups.append(r.location == NSNotFound ? "" : ns.substring(with: r))
        }
        return groups
    }

    /// `scrcpy --version` ("scrcpy 5.0.1 <https://...>") -> [5, 0, 1]; nil when the text has no version.
    static func parseScrcpyVersion(_ text: String) -> [Int]? {
        guard let g = firstMatch(#"^\s*scrcpy\s+v?(\d+)\.(\d+)(?:\.(\d+))?"#, in: text) else { return nil }
        return [Int(g[0]) ?? 0, Int(g[1]) ?? 0, Int(g[2]) ?? 0]
    }

    /// Platform-tools release from `adb version` ("Version 35.0.2-12147458"); nil when absent.
    static func parseAdbVersion(_ text: String) -> [Int]? {
        guard let g = firstMatch(#"^\s*Version\s+(\d+)\.(\d+)\.(\d+)"#, in: text) else { return nil }
        return [Int(g[0]) ?? 0, Int(g[1]) ?? 0, Int(g[2]) ?? 0]
    }

    static func formatVersion(_ v: [Int]?) -> String {
        guard let v = v, v.count == 3 else { return "" }
        return "\(v[0]).\(v[1]).\(v[2])"
    }

    static func scrcpyTooOld(_ v: [Int]?) -> Bool {
        guard let v = v else { return false }
        return v.lexicographicallyPrecedes(minScrcpy)
    }

    static func adbTooOld(_ v: [Int]?) -> Bool {
        guard let v = v else { return false }
        return v.lexicographicallyPrecedes(minAdb)
    }

    /// The error a mirror start returns instead of launching a missing or too-old scrcpy, or nil.
    static func scrcpyLaunchBlocker(found: Bool, version: [Int]?) -> String? {
        if !found { return "scrcpy was not found. " + scrcpyInstallHint }
        if scrcpyTooOld(version) {
            return "scrcpy \(formatVersion(version)) found, but Pixel needs scrcpy \(minScrcpyVersion) or newer (--hwdec, --flex-display). \(scrcpyUpgradeHint)"
        }
        return nil
    }

    // MARK: `adb devices` states

    /// Serial and state of one `adb devices [-l]` line; "no permissions (...)" becomes "no permissions".
    static func parseDeviceLine(_ raw: String) -> (serial: String, state: String)? {
        let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if line.isEmpty || line.lowercased().hasPrefix("list of devices") || line.hasPrefix("*") { return nil }
        let parts = line.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard parts.count >= 2 else { return nil }
        var state = parts[1]
        if state == "no" && parts.count > 2 && parts[2].lowercased().hasPrefix("permissions") {
            state = "no permissions"
        }
        return (parts[0], state)
    }

    static func adbNotFound() -> DeviceProblem {
        DeviceProblem(code: "adb_not_found", message: "adb (Android platform-tools) was not found.", hint: adbInstallHint)
    }

    /// What `adb devices` says when no device is usable, or nil when at least one is online.
    /// Keep the order and wording identical to PixelPreflight.cs and pixel_mcp.py.
    static func diagnoseDevices(adbFound: Bool, exitCode: Int32, stdout: String, stderr: String) -> DeviceProblem? {
        if !adbFound { return adbNotFound() }
        if exitCode != 0 && !stdout.lowercased().contains("list of devices") {
            var detail = exitCode == -2
                ? "timed out"
                : (stderr.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.first(where: { !$0.isEmpty }).map { String($0.prefix(200)) } ?? "")
            if detail.isEmpty { detail = "exit code \(exitCode)" }
            return DeviceProblem(code: "adb_failed",
                                 message: "adb is installed but 'adb devices' failed: \(detail).",
                                 hint: "Run 'adb kill-server', then reconnect. If it keeps failing, reinstall Android platform-tools.")
        }
        let states = stdout.split(separator: "\n").compactMap { parseDeviceLine(String($0))?.state }
        if states.contains("device") { return nil }
        if states.contains("unauthorized") || states.contains("authorizing") {
            return DeviceProblem(code: "device_unauthorized",
                                 message: "The phone is connected but USB debugging is not authorized for this computer.",
                                 hint: "Unlock the phone and accept the 'Allow USB debugging?' prompt (tick 'Always allow from this computer'). "
                                     + "No prompt? Developer options > Revoke USB debugging authorizations, then replug the cable.")
        }
        if states.contains("no permissions") {
            return DeviceProblem(code: "device_no_permissions",
                                 message: "The phone is connected but this user has no permission to open it (USB permissions).",
                                 hint: "Linux: install udev rules for Android devices (for example the android-udev-rules package), add your user to the plugdev group, then replug. "
                                     + "Elsewhere: replug the cable and accept the prompt on the phone.")
        }
        if states.contains("offline") {
            return DeviceProblem(code: "device_offline",
                                 message: "The phone is attached but adb reports it offline.",
                                 hint: "Replug the USB cable, or toggle USB debugging off and on in Developer options; for Wireless debugging run reconnect.")
        }
        if let mode = states.first(where: { ["recovery", "sideload", "bootloader", "rescue"].contains($0) }) {
            return DeviceProblem(code: "device_wrong_mode",
                                 message: "The phone is in \(mode) mode, not booted into Android.",
                                 hint: "Boot the phone into Android, then reconnect.")
        }
        return DeviceProblem(code: "no_device_found",
                             message: "Pixel not found on USB, LAN mDNS, or Tailscale.",
                             hint: "Connect the phone by USB and turn on Developer options > USB debugging, or set lan_ip / tailscale_ip in ~/.config/pixel/config.json for Wireless debugging.")
    }

    /// macOS only (no counterpart in PixelPreflight.cs / pixel_mcp.py): a connect to lan_ip failed with
    /// EHOSTUNREACH, which macOS 15+ returns when the app's Local Network permission is off.
    static func localNetworkBlocked() -> DeviceProblem {
        DeviceProblem(code: "local_network_blocked",
                      message: "The phone's LAN address (lan_ip) answered 'No route to host'; macOS may be blocking Pixel's local network access.",
                      hint: "Open System Settings > Privacy & Security > Local Network and turn on Pixel, then reconnect. "
                          + "If it is already on, check that the phone is on this Wi-Fi network and that lan_ip is current.")
    }

    /// True when adb or a socket error says the host is unreachable (EHOSTUNREACH).
    static func isNoRouteToHost(_ text: String) -> Bool {
        let lower = text.lowercased()
        return lower.contains("no route to host") || lower.contains("ehostunreach")
    }

    /// Problems worth a banner without the user asking (an absent phone alone is not).
    static func isActionable(_ p: DeviceProblem?) -> Bool {
        guard let p = p else { return false }
        return p.code != "no_device_found"
    }

    // MARK: Local reachability (doctor)

    /// True when something accepts TCP connections on 127.0.0.1:port within the timeout.
    static func isLoopbackPortListening(_ port: Int, timeoutMs: Int32 = 700) -> Bool {
        guard port > 0 && port <= 65535 else { return false }
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return false }
        defer { Darwin.close(fd) }
        var one: Int32 = 1
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        let flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = in_port_t(UInt16(port).bigEndian)
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        let rc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                Darwin.connect(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc == 0 { return true }
        guard errno == EINPROGRESS else { return false }
        var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
        guard Darwin.poll(&pfd, 1, timeoutMs) == 1 else { return false }
        var soErr: Int32 = 0
        var len = socklen_t(MemoryLayout<Int32>.size)
        guard getsockopt(fd, SOL_SOCKET, SO_ERROR, &soErr, &len) == 0 else { return false }
        return soErr == 0
    }
}

// MARK: - Doctor

/// One doctor line. Status is pass, warn, fail, info or skip.
struct DoctorCheck {
    let id: String
    let status: String
    let summary: String
    var hint: String = ""
}

/// What the caller already knows when the doctor runs inside the menu bar app (it must not probe
/// itself over the socket or the port). Nil from the CLI, which probes the running app from outside.
struct DoctorContext {
    let trayRunning: Bool
    let apiListening: Bool?
    let apiPort: Int
    let apiError: String?
}

struct DoctorReport {
    var checks: [DoctorCheck] = []
    var tools = ToolVersions()

    var failures: Int { checks.filter { $0.status == "fail" }.count }
    var warnings: Int { checks.filter { $0.status == "warn" }.count }
    var ok: Bool { failures == 0 }

    /// JSON shape shared with `PixelWin.exe doctor --json` and `pixel_mcp.py --doctor --json`.
    func toDictionary() -> [String: Any] {
        let df = ISO8601DateFormatter()
        return [
            "ok": ok,
            "version": PixelAgentServer.serverVersion,
            "platform": "macos",
            "generated_utc": df.string(from: Date()),
            "failures": failures,
            "warnings": warnings,
            "adb": [
                "found": !tools.adbPath.isEmpty,
                "path": PixelPreflight.redactHome(tools.adbPath),
                "version": PixelPreflight.formatVersion(tools.adbVersion),
                "minimum": PixelPreflight.minAdbVersion
            ] as [String: Any],
            "scrcpy": [
                "found": !tools.scrcpyPath.isEmpty,
                "path": PixelPreflight.redactHome(tools.scrcpyPath),
                "version": PixelPreflight.formatVersion(tools.scrcpyVersion),
                "minimum": PixelPreflight.minScrcpyVersion
            ] as [String: Any],
            "checks": checks.map { ["id": $0.id, "status": $0.status, "summary": $0.summary, "hint": $0.hint] }
        ]
    }

    func toJSON() -> String {
        if let data = try? JSONSerialization.data(withJSONObject: toDictionary(), options: [.prettyPrinted, .sortedKeys]),
           let str = String(data: data, encoding: .utf8) {
            return str
        }
        return "{}"
    }

    func toText() -> String {
        func pad(_ s: String, _ n: Int) -> String { s.count >= n ? s : s + String(repeating: " ", count: n - s.count) }
        var lines = ["Pixel doctor (v\(PixelAgentServer.serverVersion))"]
        for c in checks {
            lines.append("  \(pad(c.status.uppercased(), 5)) \(pad(c.id, 14)) \(c.summary)")
            if !c.hint.isEmpty {
                lines.append("  \(pad("", 5)) \(pad("", 14)) fix: \(c.hint)")
            }
        }
        lines.append(ok
            ? "Result: no problems found (\(warnings) warning(s))."
            : "Result: \(failures) problem(s), \(warnings) warning(s).")
        lines.append("This report contains no serials, IP addresses or tokens; home paths are shown as ~.")
        return lines.joined(separator: "\n")
    }
}

/// `pixel doctor [--json]`, the menu's "Copy Diagnostics Report" item and
/// `pixel_status(diagnostics=true)`: read-only checks of everything Pixel depends on, each with a
/// fix. Keep the check ids and statuses identical to PixelDoctor.cs and pixel_mcp.py.
enum PixelDoctor {
    static func run(model m: PixelModel, context ctx: DoctorContext? = nil) -> DoctorReport {
        m.loadConfig()
        let cfg = m.currentConfig()
        m.refreshBinaryPaths()
        let tools = m.toolVersionsSync(refresh: true)
        var report = DoctorReport()
        report.tools = tools

        // 1. Config file
        let cfgPath = PixelModel.resolvePrimaryConfigPath()
        if let err = m.currentConfigError() {
            report.checks.append(DoctorCheck(id: "config", status: "fail",
                summary: "config file is invalid, agent API disabled: \(PixelPreflight.redactHome(err))",
                hint: "Fix the JSON or the value named above (see config/config.example.json), or remove the file."))
        } else if !FileManager.default.fileExists(atPath: cfgPath) {
            report.checks.append(DoctorCheck(id: "config", status: "info",
                summary: "no config file at \(PixelPreflight.redactHome(cfgPath)); using defaults",
                hint: "Optional: copy config/config.example.json there to pin a device or set Wireless debugging addresses."))
        } else {
            report.checks.append(DoctorCheck(id: "config", status: "pass", summary: "\(PixelPreflight.redactHome(cfgPath)) is valid"))
        }

        // 2. adb
        let adbOverride = PixelPreflight.overrideProblem("adb", configured: cfg.adbPathOverride)
        if tools.adbPath.isEmpty {
            report.checks.append(DoctorCheck(id: "adb", status: "fail",
                summary: "adb not found" + (adbOverride.map { " (\($0))" } ?? ""), hint: PixelPreflight.adbInstallHint))
        } else {
            let whereStr = PixelPreflight.redactHome(tools.adbPath)
            let ver = PixelPreflight.formatVersion(tools.adbVersion)
            if PixelPreflight.adbTooOld(tools.adbVersion) {
                report.checks.append(DoctorCheck(id: "adb", status: "warn",
                    summary: "platform-tools \(ver) at \(whereStr) is older than \(PixelPreflight.minAdbVersion); Wireless debugging discovery (adb mdns) may not work",
                    hint: PixelPreflight.adbUpgradeHint))
            } else if tools.adbVersion == nil {
                report.checks.append(DoctorCheck(id: "adb", status: "warn",
                    summary: "adb at \(whereStr) did not report a platform-tools version (very old or not adb)", hint: PixelPreflight.adbUpgradeHint))
            } else if let o = adbOverride {
                report.checks.append(DoctorCheck(id: "adb", status: "warn", summary: "platform-tools \(ver) at \(whereStr); \(o)", hint: "Fix or remove the override."))
            } else {
                report.checks.append(DoctorCheck(id: "adb", status: "pass", summary: "platform-tools \(ver) at \(whereStr)"))
            }
        }

        // 3. scrcpy
        let scrcpyOverride = PixelPreflight.overrideProblem("scrcpy", configured: cfg.scrcpyPathOverride)
        if tools.scrcpyPath.isEmpty {
            report.checks.append(DoctorCheck(id: "scrcpy", status: "fail",
                summary: "scrcpy not found; mirroring, Flex Display and the webcam are unavailable" + (scrcpyOverride.map { " (\($0))" } ?? ""),
                hint: PixelPreflight.scrcpyInstallHint))
        } else {
            let whereStr = PixelPreflight.redactHome(tools.scrcpyPath)
            let ver = PixelPreflight.formatVersion(tools.scrcpyVersion)
            if PixelPreflight.scrcpyTooOld(tools.scrcpyVersion) {
                report.checks.append(DoctorCheck(id: "scrcpy", status: "fail",
                    summary: "scrcpy \(ver) at \(whereStr) is older than \(PixelPreflight.minScrcpyVersion); every mirror mode needs --hwdec and Flex Display needs --flex-display",
                    hint: PixelPreflight.scrcpyUpgradeHint))
            } else if tools.scrcpyVersion == nil {
                report.checks.append(DoctorCheck(id: "scrcpy", status: "warn",
                    summary: "scrcpy at \(whereStr) did not report a version; mirroring may fail", hint: PixelPreflight.scrcpyUpgradeHint))
            } else if let o = scrcpyOverride {
                report.checks.append(DoctorCheck(id: "scrcpy", status: "warn", summary: "scrcpy \(ver) at \(whereStr); \(o)", hint: "Fix or remove the override."))
            } else {
                report.checks.append(DoctorCheck(id: "scrcpy", status: "pass", summary: "scrcpy \(ver) at \(whereStr) (all mirror modes supported)"))
            }
        }

        // 4. Device (read-only: `adb devices -l`, no reconnect)
        if tools.adbPath.isEmpty {
            report.checks.append(DoctorCheck(id: "device", status: "skip", summary: "not checked: adb is missing"))
        } else {
            let (devs, _, _) = m.listAdbDevicesDetailed()
            if let problem = m.lastDeviceProblem() {
                report.checks.append(DoctorCheck(id: "device", status: problem.code == "no_device_found" ? "warn" : "fail",
                    summary: "\(problem.code): \(problem.message)", hint: problem.hint))
            } else {
                let online = devs.filter { $0["state"] == "device" }
                var counts: [(String, Int)] = []
                for d in online {
                    let kind = d["transport"] ?? "?"
                    if let i = counts.firstIndex(where: { $0.0 == kind }) { counts[i].1 += 1 } else { counts.append((kind, 1)) }
                }
                let kinds = counts.map { "\($0.0) x\($0.1)" }.joined(separator: ", ")
                report.checks.append(DoctorCheck(id: "device", status: "pass", summary: "\(online.count) device(s) ready (\(kinds))"))
            }
        }

        // 5. Menu bar app and 6. agent API
        let trayRunning = ctx?.trayRunning ?? PixelIpcServer.isAppReachable()
        if trayRunning {
            report.checks.append(DoctorCheck(id: "tray", status: "pass", summary: "Pixel.app running (IPC socket reachable)"))
        } else {
            report.checks.append(DoctorCheck(id: "tray", status: "info", summary: "Pixel.app not running (the CLI and `pixel mcp` work standalone)",
                hint: "Open Pixel.app for the menu bar, hotkey and mirror sessions."))
        }

        let port = (ctx?.apiPort ?? 0) > 0 ? (ctx?.apiPort ?? cfg.agentMcpPort) : cfg.agentMcpPort
        if m.currentConfigError() != nil {
            report.checks.append(DoctorCheck(id: "agent_api", status: "info", summary: "disabled until the config file is fixed"))
        } else if !cfg.agentMcpEnabled {
            report.checks.append(DoctorCheck(id: "agent_api", status: "info", summary: "disabled (agent_mcp_enabled is false)"))
        } else {
            let listening = ctx?.apiListening ?? PixelPreflight.isLoopbackPortListening(port)
            let apiError = ctx?.apiError ?? ""
            if listening && trayRunning {
                report.checks.append(DoctorCheck(id: "agent_api", status: "pass", summary: "listening on 127.0.0.1:\(port)"))
            } else if listening {
                report.checks.append(DoctorCheck(id: "agent_api", status: "warn",
                    summary: "port \(port) is in use but Pixel.app is not running (another program or a standalone server holds it)",
                    hint: "Close the other program, or set agent_mcp_port in the config file."))
            } else if trayRunning {
                report.checks.append(DoctorCheck(id: "agent_api", status: "warn",
                    summary: "Pixel.app running but the agent API is not listening" + (apiError.isEmpty ? "" : ": \(apiError)"),
                    hint: "See the log (\(PixelPreflight.redactHome(PixelModel.logPath))); another program may hold port \(port)."))
            } else {
                report.checks.append(DoctorCheck(id: "agent_api", status: "info", summary: "not running (starts with Pixel.app on 127.0.0.1:\(port))"))
            }
        }

        // 7. Updater
        let autoUpd = m.isAutoUpdateEnabledSync()
        let upd = m.probeUpdaterStateSync()
        if upd.status == "failed" || upd.status == "dirty_skipped" || upd.status == "branch_skipped" {
            report.checks.append(DoctorCheck(id: "updater", status: "warn",
                summary: "last update \(upd.status)" + (upd.lastError.isEmpty ? "" : ": \(upd.lastError)"),
                hint: "Run 'pixel update --check' and see the updater log."))
        } else if upd.pendingRestart {
            report.checks.append(DoctorCheck(id: "updater", status: "info", summary: "update staged; it applies once the mirror closes"))
        } else if !autoUpd {
            report.checks.append(DoctorCheck(id: "updater", status: "info", summary: "auto-update off"))
        } else {
            report.checks.append(DoctorCheck(id: "updater", status: "pass", summary: "auto-update on (\(upd.status))"))
        }

        // 8. Optional companions
        let beam = m.probeBeamAudioSync()
        report.checks.append(beam.reachable
            ? DoctorCheck(id: "beam", status: "pass", summary: "Beam audio bridge reachable on 127.0.0.1:18420")
            : DoctorCheck(id: "beam", status: "info", summary: "Beam audio bridge not reachable on 127.0.0.1:18420 (optional)"))
        let desk = m.probeDeskPresenceSync()
        report.checks.append(desk.running
            ? DoctorCheck(id: "desk_presence", status: "pass", summary: desk.enabled ? "DeskPresence running" : "DeskPresence running (paused)")
            : DoctorCheck(id: "desk_presence", status: "info", summary: "DeskPresence not running (optional)"))

        report.checks.append(DoctorCheck(id: "logs", status: "info", summary: "log: \(PixelPreflight.redactHome(PixelModel.logPath))"))
        return report
    }
}
