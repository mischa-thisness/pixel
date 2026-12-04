import Foundation
import AppKit
import Combine
import Darwin

enum MirrorMode: String, CaseIterable, Identifiable {
    case screenOff = "screenOff"
    case screenOn = "screenOn"
    case flexDisplay = "flexDisplay"
    case webcam = "webcam"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .screenOff: return "Mirror (Screen Off)"
        case .screenOn: return "Mirror (Screen On)"
        case .flexDisplay: return "Flex Display"
        case .webcam: return "1080p60 Cam"
        }
    }

    var shortLabel: String {
        switch self {
        case .screenOff: return "Screen Off"
        case .screenOn: return "Screen On"
        case .flexDisplay: return "Flex"
        case .webcam: return "Camera"
        }
    }

    var sfSymbol: String {
        switch self {
        case .screenOff: return "iphone.gen3.slash"
        case .screenOn: return "iphone.gen3"
        case .flexDisplay: return "macwindow.on.rectangle"
        case .webcam: return "camera.fill"
        }
    }
}

struct PixelNotificationItem: Identifiable, Equatable, Encodable {
    let id: String
    let key: String
    let package: String
    let app: String
    let title: String
    let text: String

    var appUpper: String { app.isEmpty ? "SYSTEM" : app.uppercased() }
    var canDismiss: Bool { !key.isEmpty }

    enum CodingKeys: String, CodingKey {
        case id, key, package, app, title, text
    }
}

struct PixelTelemetry: Equatable {
    var connected: Bool = false
    var serial: String = ""
    var transportLabel: String = "Offline"
    var batteryLevel: Int = -1
    var chargingLabel: String = ""
    var tempC: Double = 0
    var locked: Bool = false
    var screenOn: Bool = false
    var warpPeerRunning: Bool = false
    var notifications: [PixelNotificationItem] = []
}

struct DeskPresenceSnapshot: Equatable {
    var running: Bool = false
    var enabled: Bool = true
    var sleepMode: Bool = false
    var pixelSeen: Bool = false
    var pixelRssi: Double = -127
    var pixelDocked: Bool = false
    var accessibilityTrusted: Bool = false
    var keychainSaved: Bool = false
    var lastEvent: String = ""
}

struct BeamPixelAudioState: Equatable {
    var reachable: Bool = false
    var streaming: Bool = false
    var connecting: Bool = false
    var route: String = ""
    var status: String = ""
}

struct UpdaterSnapshot: Equatable {
    var status: String = "unknown"
    var currentSha: String = ""
    var remoteSha: String = ""
    var pendingRestart: Bool = false
    var lastError: String = ""
    var lastCheckedUtc: String = ""
    var lastUpdatedUtc: String = ""
}

struct PixelBridgeConfig {
    var deviceSerial: String = ""
    var usbSerial: String = ""
    var tailscaleIP: String = ""
    var lanIP: String = ""
    var tailscaleDNS: String = ""
    var adbPort: Int = 5555
    var taskerPort: Int = 1821
    var portalHttpPort: Int = 8080
    var portalWsPort: Int = 8081
    var termuxSshPort: Int = 8022
    var termuxUser: String = ""
    var unredactedNotifications: Bool = true
    var warpkmPeers: String = ""
    var agentMcpEnabled: Bool = true
    var agentMcpPort: Int = 18434
    var agentRemoteToken: String = ""
    var agentAllowInput: Bool = true
    var agentAllowShell: Bool = false
    var agentAllowFileTransfer: Bool = true
    var meshHosts: [String: String] = [:]

    var effectiveSerial: String {
        !deviceSerial.isEmpty ? deviceSerial : usbSerial
    }
}

final class PixelModel: ObservableObject {
    @Published var telemetry: PixelTelemetry = PixelTelemetry()
    @Published var deskPresence: DeskPresenceSnapshot = DeskPresenceSnapshot()
    @Published var busyMessage: String? = nil
    @Published var lastBanner: String? = nil

    // Active child mirror process (Audio pass-through is owned exclusively by Beam.app)
    @Published var activeMirrorMode: MirrorMode? = nil
    @Published var beamAudioStreaming: Bool = false
    @Published var beamAudioConnecting: Bool = false
    @Published var beamAudioRoute: String = ""
    @Published var beamAppReachable: Bool = false
    @Published var unredactedNotifications: Bool = true

    // Preferences
    @Published var selectedCodec: String {
        didSet {
            defaults.set(selectedCodec, forKey: "videoCodec")
            configLock.lock()
            cachedSelectedCodec = selectedCodec
            configLock.unlock()
        }
    }
    @Published var mirrorIncludesAudio: Bool {
        didSet {
            defaults.set(mirrorIncludesAudio, forKey: "mirrorIncludesAudio")
            configLock.lock()
            cachedMirrorIncludesAudio = mirrorIncludesAudio
            configLock.unlock()
        }
    }
    @Published var startAtLogin: Bool {
        didSet {
            if !suppressLoginApply {
                applyStartAtLogin(startAtLogin)
            }
        }
    }
    @Published var autoUpdateEnabled: Bool {
        didSet {
            if !suppressAutoUpdateApply {
                applyAutoUpdate(autoUpdateEnabled)
            }
        }
    }
    @Published var selectedTab: Int = 0

    var onMenuBarNeedsUpdate: (() -> Void)?

    var canReconnect: Bool { busyMessage == nil }
    var notificationsCardTitle: String {
        unredactedNotifications ? "Live Pixel Notifications (Unredacted)" : "Live Pixel Notifications"
    }

    private let defaults = UserDefaults.standard
    private let probeQueue = DispatchQueue(label: "us.thisness.pixelapp.probe", qos: .utility, attributes: .concurrent)
    private let actionQueue = DispatchQueue(label: "us.thisness.pixelapp.action", qos: .userInitiated)
    private let configLock = NSLock()
    private let procLock = NSLock()
    private let refreshLock = NSLock()
    private let shutdownLock = NSLock()
    private let healLock = NSLock()

    private var _config = PixelBridgeConfig()
    private var cachedSelectedCodec: String = "h264"
    private var cachedMirrorIncludesAudio: Bool = false
    private var _lastActiveSerial: String = ""
    private var mirrorProcess: Process? = nil
    private var cachedActiveMirrorMode: MirrorMode? = nil
    private var refreshTimer: Timer? = nil
    private var dockWatchTimer: Timer? = nil
    private var lastWifiBounceTime: Date = .distantPast
    private var lastBridgeHealTime: Date = .distantPast
    private var lastAutoDockHealTime: Date = .distantPast
    private var isPopoverVisible: Bool = false
    private var isRefreshing: Bool = false
    private var isShutdown: Bool = false
    private var suppressLoginApply: Bool = false
    private var suppressAutoUpdateApply: Bool = false
    private var beamNotifObserver: NSObjectProtocol? = nil

    private static let logLock = NSLock()
    private static let maxLogBytes: UInt64 = 1024 * 1024
    static var logPath: String { NSHomeDirectory() + "/Library/Logs/PixelApp.log" }

    private lazy var httpSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 1.5
        cfg.timeoutIntervalForResource = 2.0
        return URLSession(configuration: cfg)
    }()

    private lazy var bridgeHealSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 6.5
        cfg.timeoutIntervalForResource = 7.0
        return URLSession(configuration: cfg)
    }()

    let adbPath: String
    let scrcpyPath: String
    private let warpkmCLIPath = NSHomeDirectory() + "/.local/bin/warpkm"
    private var warpkmAndroidBin: String { let p = NSHomeDirectory() + "/Projects/warpkm/dist/warpkm-android"; return FileManager.default.fileExists(atPath: p) ? p : (NSHomeDirectory() + "/.warpkm/warpkm-android") }
    private let deskPresenceBinPath = "/Applications/DeskPresence.app/Contents/MacOS/DeskPresence"
    private let deskPresenceAPIBase = "http://127.0.0.1:18431"
    private let beamAPIBase = "http://127.0.0.1:18420"
    private let meshSshKeyPath = NSHomeDirectory() + "/.ssh/id_ed25519_mesh"

    init(startBackgroundProbes: Bool = true) {
        self.adbPath = Self.resolveBinary("adb", preferred: [
            "/opt/homebrew/bin/adb",
            "/usr/local/bin/adb",
            NSHomeDirectory() + "/.local/bin/adb"
        ])
        self.scrcpyPath = Self.resolveBinary("scrcpy", preferred: [
            "/opt/homebrew/bin/scrcpy",
            "/usr/local/bin/scrcpy",
            NSHomeDirectory() + "/.local/bin/scrcpy"
        ])

        // macOS defaults to H.264 for low-CPU flicker-free OpenGL software decode on PG32UCDP,
        // while allowing users to switch to H.265 or AV1 with persistence.
        let savedCodec = (defaults.string(forKey: "videoCodec") ?? "h264").lowercased()
        let initialCodec = ["av1", "h265", "h264"].contains(savedCodec) ? savedCodec : "h264"
        let initialAudio = defaults.object(forKey: "mirrorIncludesAudio") as? Bool ?? false
        self.selectedCodec = initialCodec
        self.cachedSelectedCodec = initialCodec
        self.mirrorIncludesAudio = initialAudio
        self.cachedMirrorIncludesAudio = initialAudio
        self.startAtLogin = FileManager.default.fileExists(atPath: Self.launchAgentPath)
        self.autoUpdateEnabled = FileManager.default.fileExists(atPath: Self.updaterLaunchAgentPath)
        loadConfig()

        guard startBackgroundProbes else { return }

        // Instant zero-poll sync whenever Beam.app toggles/updates Pixel native audio mixer
        beamNotifObserver = DistributedNotificationCenter.default().addObserver(
            forName: NSNotification.Name("us.thisness.beam.pixelAudioChanged"),
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.syncBeamAudioState()
        }

        // One lightweight parallel probe on startup; lightweight 15s local file check auto-heals when docked at desk
        refreshAll(autoConnect: true)
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.dockWatchTimer = Timer.scheduledTimer(withTimeInterval: 15.0, repeats: true) { [weak self] _ in
                self?.checkDockedOfflineHeal()
            }
        }
    }

    private func checkDockedOfflineHeal() {
        guard !isPopoverVisible, !telemetry.connected else { return }
        let now = Date()
        guard now.timeIntervalSince(lastAutoDockHealTime) >= 45.0 else { return }
        probeQueue.async { [weak self] in
            guard let self = self else { return }
            let desk = self.probeDeskPresenceSync()
            guard desk.pixelSeen && desk.pixelDocked else { return }
            DispatchQueue.main.async {
                self.lastAutoDockHealTime = Date()
                self.refreshAll(autoConnect: true)
            }
        }
    }

    func shutdown() {
        shutdownLock.lock()
        if isShutdown {
            shutdownLock.unlock()
            return
        }
        isShutdown = true
        shutdownLock.unlock()

        refreshTimer?.invalidate()
        refreshTimer = nil
        dockWatchTimer?.invalidate()
        dockWatchTimer = nil
        if let obs = beamNotifObserver {
            DistributedNotificationCenter.default().removeObserver(obs)
            beamNotifObserver = nil
        }
        _ = stopMirrorSync(killExternal: false)
        httpSession.invalidateAndCancel()
        bridgeHealSession.invalidateAndCancel()
    }

    func setCodec(_ codec: String) {
        let norm = codec.lowercased()
        guard ["av1", "h265", "h264"].contains(norm), norm != selectedCodec else { return }
        selectedCodec = norm
        lastBanner = "Mirror codec set to \(norm.uppercased()) (OpenGL)"
    }

    func setPopoverVisible(_ visible: Bool) {
        isPopoverVisible = visible
        if visible {
            loadConfig()
            let actualLogin = FileManager.default.fileExists(atPath: Self.launchAgentPath)
            if startAtLogin != actualLogin {
                suppressLoginApply = true
                startAtLogin = actualLogin
                suppressLoginApply = false
            }
            let actualAutoUpd = FileManager.default.fileExists(atPath: Self.updaterLaunchAgentPath)
            if autoUpdateEnabled != actualAutoUpd {
                suppressAutoUpdateApply = true
                autoUpdateEnabled = actualAutoUpd
                suppressAutoUpdateApply = false
            }
            probeQueue.async { [weak self] in
                guard let self = self else { return }
                let updSnap = self.probeUpdaterStateSync()
                DispatchQueue.main.async {
                    if self.lastBanner == nil || self.lastBanner?.isEmpty == true {
                        if updSnap.pendingRestart {
                            self.lastBanner = "Update staged — will apply automatically once mirror closes."
                        } else if (updSnap.status == "failed" || updSnap.status == "dirty_skipped") && !updSnap.lastError.isEmpty {
                            self.lastBanner = "Auto-update (\(updSnap.status)): \(updSnap.lastError)"
                        }
                    }
                }
            }
            refreshAll(autoConnect: true)
            if refreshTimer == nil {
                refreshTimer = Timer.scheduledTimer(withTimeInterval: 5.0, repeats: true) { [weak self] _ in
                    self?.refreshAll(autoConnect: false)
                }
            }
        } else {
            refreshTimer?.invalidate()
            refreshTimer = nil
        }
    }

    func currentConfig() -> PixelBridgeConfig {
        configLock.lock()
        defer { configLock.unlock() }
        return _config
    }

    func currentVideoCodec() -> String {
        configLock.lock()
        defer { configLock.unlock() }
        return cachedSelectedCodec
    }

    func currentMirrorIncludesAudio() -> Bool {
        configLock.lock()
        defer { configLock.unlock() }
        return cachedMirrorIncludesAudio
    }

    private func setLastActiveSerial(_ serial: String) {
        configLock.lock()
        _lastActiveSerial = serial
        configLock.unlock()
    }

    private func lastActiveSerial() -> String {
        configLock.lock()
        defer { configLock.unlock() }
        return _lastActiveSerial
    }

    func currentMirrorMode() -> MirrorMode? {
        procLock.lock()
        defer { procLock.unlock() }
        return cachedActiveMirrorMode
    }

    static func resolvePrimaryConfigPath() -> String {
        if let envOverride = ProcessInfo.processInfo.environment["PIXEL_CONFIG_PATH"],
           !envOverride.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return envOverride.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return NSHomeDirectory() + "/.config/pixel/config.json"
    }

    func loadConfig() {
        let primaryPath = Self.resolvePrimaryConfigPath()
        let legacyPath = NSHomeDirectory() + "/.config/pixel-bridge/config.json"
        let hasEnvOverride = !(ProcessInfo.processInfo.environment["PIXEL_CONFIG_PATH"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let fm = FileManager.default
        let cfgPath = fm.fileExists(atPath: primaryPath) ? primaryPath : (!hasEnvOverride && fm.fileExists(atPath: legacyPath) ? legacyPath : primaryPath)

        var cfg = PixelBridgeConfig()
        if let data = fm.contents(atPath: cfgPath),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let s = obj["device_serial"] as? String { cfg.deviceSerial = s }
            if let s = obj["usb_serial"] as? String { cfg.usbSerial = s }
            if let ts = obj["tailscale_ip"] as? String { cfg.tailscaleIP = ts }
            if let lan = obj["lan_ip"] as? String { cfg.lanIP = lan }
            if let dns = obj["tailscale_dns"] as? String { cfg.tailscaleDNS = dns }
            if let ap = obj["adb_port"] as? Int, ap > 0 { cfg.adbPort = ap }
            if let tp = obj["tasker_port"] as? Int, tp > 0 { cfg.taskerPort = tp }
            if let ph = obj["portal_http_port"] as? Int, ph > 0 { cfg.portalHttpPort = ph }
            if let pw = obj["portal_ws_port"] as? Int, pw > 0 { cfg.portalWsPort = pw }
            if let sp = obj["termux_ssh_port"] as? Int, sp > 0 { cfg.termuxSshPort = sp }
            if let tu = obj["termux_user"] as? String { cfg.termuxUser = tu }
            if let unred = obj["unredacted_notifications"] as? Bool { cfg.unredactedNotifications = unred }
            if let wp = obj["warpkm_peers"] as? String { cfg.warpkmPeers = wp }
            if let en = obj["agent_mcp_enabled"] as? Bool { cfg.agentMcpEnabled = en }
            if let mp = obj["agent_mcp_port"] as? Int, mp >= 1024 && mp <= 65535 { cfg.agentMcpPort = mp }
            if let tok = obj["agent_remote_token"] as? String { cfg.agentRemoteToken = tok }
            if let ai = obj["agent_allow_input"] as? Bool { cfg.agentAllowInput = ai }
            if let ash = obj["agent_allow_shell"] as? Bool { cfg.agentAllowShell = ash }
            if let af = obj["agent_allow_file_transfer"] as? Bool { cfg.agentAllowFileTransfer = af }
            if let mh = obj["mesh_hosts"] as? [String: Any] {
                var clean: [String: String] = [:]
                for (k, v) in mh {
                    if let s = v as? String, !s.isEmpty { clean[k.lowercased()] = s }
                }
                cfg.meshHosts = clean
            }
        }

        if let envSerial = ProcessInfo.processInfo.environment["PIXEL_ADB_SERIAL"]?.trimmingCharacters(in: .whitespacesAndNewlines), !envSerial.isEmpty {
            cfg.deviceSerial = envSerial
            cfg.usbSerial = envSerial
        } else if !cfg.deviceSerial.isEmpty && cfg.usbSerial.isEmpty {
            cfg.usbSerial = cfg.deviceSerial
        } else if !cfg.usbSerial.isEmpty && cfg.deviceSerial.isEmpty {
            cfg.deviceSerial = cfg.usbSerial
        }

        if let envPort = ProcessInfo.processInfo.environment["PIXEL_MCP_PORT"], let pv = Int(envPort), pv >= 1024 && pv <= 65535 {
            cfg.agentMcpPort = pv
        }

        configLock.lock()
        _config = cfg
        configLock.unlock()

        if Thread.isMainThread {
            self.unredactedNotifications = cfg.unredactedNotifications
        } else {
            DispatchQueue.main.async { [weak self] in
                self?.unredactedNotifications = cfg.unredactedNotifications
            }
        }
    }

    private func loadTaskerToken() -> String {
        for secPath in [
            NSHomeDirectory() + "/.config/pixel/secrets.json",
            NSHomeDirectory() + "/.config/pixel-bridge/secrets.json"
        ] {
            if let data = FileManager.default.contents(atPath: secPath),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let tok = obj["tasker_token"] as? String, !tok.isEmpty {
                return tok
            }
        }
        return ""
    }

    private func showBanner(_ msg: String) {
        DispatchQueue.main.async { [weak self] in
            self?.lastBanner = msg
        }
    }

    private static func resolveBinary(_ name: String, preferred: [String]) -> String {
        let fm = FileManager.default
        for path in preferred where fm.isExecutableFile(atPath: path) {
            return path
        }
        return preferred.first ?? "/opt/homebrew/bin/\(name)"
    }

    static func log(_ msg: String) {
        logLock.lock()
        defer { logLock.unlock() }
        let fm = FileManager.default
        let path = logPath
        let dir = (path as NSString).deletingLastPathComponent
        try? fm.createDirectory(atPath: dir, withIntermediateDirectories: true)
        if let attrs = try? fm.attributesOfItem(atPath: path),
           let size = attrs[.size] as? UInt64,
           size > maxLogBytes {
            let rotated = path + ".1"
            try? fm.removeItem(atPath: rotated)
            try? fm.moveItem(atPath: path, toPath: rotated)
        }
        let df = ISO8601DateFormatter()
        let line = "[\(df.string(from: Date()))] \(msg)\n"
        if let data = line.data(using: .utf8) {
            if fm.fileExists(atPath: path), let fh = FileHandle(forWritingAtPath: path) {
                fh.seekToEndOfFile()
                fh.write(data)
                try? fh.close()
            } else {
                try? data.write(to: URL(fileURLWithPath: path))
            }
        }
    }

    // MARK: - Direct Process & ADB Helpers (Zero Host Shell Injection + Deadlock-Free Pipe Reads)

    private static func trimTrailingNewlines(_ str: String) -> String {
        var s = str
        while let last = s.last, last == "\n" || last == "\r" {
            s.removeLast()
        }
        return s
    }

    @discardableResult
    func runProcess(
        _ executablePath: String,
        arguments: [String],
        timeoutSec: Double = 8.0,
        stdinText: String? = nil
    ) -> (Int32, String, String) {
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: executablePath)
        proc.arguments = arguments

        var env = ProcessInfo.processInfo.environment
        env["PATH"] = "/opt/homebrew/bin:/usr/local/bin:\(NSHomeDirectory())/.local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
        env["ADB"] = adbPath
        proc.environment = env

        let outPipe = Pipe()
        let errPipe = Pipe()
        proc.standardOutput = outPipe
        proc.standardError = errPipe

        var inPipe: Pipe? = nil
        if stdinText != nil {
            let p = Pipe()
            proc.standardInput = p
            inPipe = p
        } else {
            proc.standardInput = FileHandle.nullDevice
        }

        let sem = DispatchSemaphore(value: 0)
        proc.terminationHandler = { _ in sem.signal() }

        do {
            try proc.run()
        } catch {
            return (-1, "", error.localizedDescription)
        }

        // Drain stdout & stderr concurrently so large outputs (e.g. dumpsys) never deadlock the pipe buffer
        let readGroup = DispatchGroup()
        var outData = Data()
        var errData = Data()

        readGroup.enter()
        DispatchQueue.global(qos: .userInitiated).async {
            outData = outPipe.fileHandleForReading.readDataToEndOfFile()
            readGroup.leave()
        }

        readGroup.enter()
        DispatchQueue.global(qos: .userInitiated).async {
            errData = errPipe.fileHandleForReading.readDataToEndOfFile()
            readGroup.leave()
        }

        if let text = stdinText, let p = inPipe {
            if let data = text.data(using: .utf8) {
                p.fileHandleForWriting.write(data)
            }
            try? p.fileHandleForWriting.close()
        }

        if sem.wait(timeout: .now() + timeoutSec) == .timedOut {
            proc.terminate()
            usleep(100_000)
            if proc.isRunning {
                kill(proc.processIdentifier, SIGKILL)
            }
            _ = readGroup.wait(timeout: .now() + 0.5)
            return (-2, "", "timed out")
        }

        _ = readGroup.wait(timeout: .now() + 1.0)
        let stdout = Self.trimTrailingNewlines(String(data: outData, encoding: .utf8) ?? "")
        let stderr = Self.trimTrailingNewlines(String(data: errData, encoding: .utf8) ?? "")
        return (proc.terminationStatus, stdout, stderr)
    }

    @discardableResult
    func runAdb(_ arguments: [String], timeoutSec: Double = 6.0) -> (Int32, String, String) {
        runProcess(adbPath, arguments: arguments, timeoutSec: timeoutSec)
    }

    private func listAdbDevices() -> (online: [String], staleOfflineTcp: [String]) {
        let (_, devOut, _) = runAdb(["devices"], timeoutSec: 4.0)
        var online: [String] = []
        var staleOfflineTcp: [String] = []
        for line in devOut.split(separator: "\n").dropFirst() {
            let parts = line.split(whereSeparator: { $0.isWhitespace })
            if parts.count >= 2 {
                let serial = String(parts[0])
                let state = String(parts[1])
                if state == "device" {
                    online.append(serial)
                } else if state == "offline" && serial.contains(":") {
                    staleOfflineTcp.append(serial)
                }
            }
        }
        return (online, staleOfflineTcp)
    }

    func listAdbDevicesDetailed() -> (devices: [[String: String]], staleOffline: [String], preferred: String?) {
        let cfg = currentConfig()
        let (_, devOut, _) = runAdb(["devices", "-l"], timeoutSec: 4.0)
        var devices: [[String: String]] = []
        var online: [String] = []
        var stale: [String] = []
        for line in devOut.split(separator: "\n").dropFirst() {
            let parts = line.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard parts.count >= 2 else { continue }
            let serial = parts[0]
            let state = parts[1]
            var meta: [String: String] = [:]
            for tok in parts.dropFirst(2) {
                if let col = tok.firstIndex(of: ":") {
                    meta[String(tok[..<col])] = String(tok[tok.index(after: col)...])
                }
            }
            if state == "device" { online.append(serial) }
            else if state == "offline" && serial.contains(":") { stale.append(serial) }
            devices.append([
                "serial": serial,
                "state": state,
                "transport": classifyTransport(serial),
                "model": meta["model"] ?? "",
                "device": meta["device"] ?? "",
                "transport_id": meta["transport_id"] ?? ""
            ])
        }
        return (devices, stale, pickPreferredSerial(online, config: cfg))
    }

    private func pickPreferredSerial(_ online: [String], config cfg: PixelBridgeConfig) -> String? {
        if online.isEmpty { return nil }
        let pinned = cfg.effectiveSerial
        if !pinned.isEmpty, let usb = online.first(where: { $0.caseInsensitiveCompare(pinned) == .orderedSame }) {
            return usb
        }
        if let firstUsb = online.first(where: { !$0.contains(":") }) {
            return firstUsb
        }
        if !cfg.lanIP.isEmpty, let lan = online.first(where: { $0.hasPrefix("\(cfg.lanIP):") }) {
            return lan
        }
        if !cfg.tailscaleIP.isEmpty, let ts = online.first(where: { $0.hasPrefix("\(cfg.tailscaleIP):") }) {
            return ts
        }
        return online.first
    }

    private static func addUnique(_ list: inout [String], _ val: String) {
        let trimmed = val.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.hasPrefix(":") else { return }
        if !list.contains(where: { $0.caseInsensitiveCompare(trimmed) == .orderedSame }) {
            list.append(trimmed)
        }
    }

    func classifyTransport(_ serial: String) -> String {
        let cfg = currentConfig()
        if serial.isEmpty { return "Offline" }
        let pinned = cfg.effectiveSerial
        if (!pinned.isEmpty && serial.caseInsensitiveCompare(pinned) == .orderedSame && !serial.contains(":")) || !serial.contains(":") {
            return "USB"
        }
        if (!cfg.tailscaleIP.isEmpty && serial.hasPrefix("\(cfg.tailscaleIP):")) || serial.hasPrefix("100.") {
            return "Tailscale"
        }
        return "Wi-Fi LAN"
    }

    /// Resolves active ADB serial (USB priority -> existing wireless -> `adb mdns services` / dns-sd fallback -> static port).
    func resolveOrReconnectADB(allowMDNS: Bool) -> String? {
        let cfg = currentConfig()
        let (online, staleOfflineTcp) = listAdbDevices()
        if let preferred = pickPreferredSerial(online, config: cfg) {
            setLastActiveSerial(preferred)
            return preferred
        }
        guard allowMDNS else { return nil }

        // Prune ghost offline wireless entries from prior port rotations
        for stale in staleOfflineTcp {
            _ = runAdb(["disconnect", stale], timeoutSec: 1.5)
        }

        // 1. Native `adb mdns services` (matches Windows PixelWin 1:1 and respects Pixel usbSerial priority)
        var targets: [String] = []
        let (_, mdnsOut, _) = runAdb(["mdns", "services"], timeoutSec: 4.0)
        for rawLine in mdnsOut.split(separator: "\n") {
            let trimmed = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.localizedCaseInsensitiveContains("_adb-tls-connect._tcp") else { continue }
            let parts = trimmed.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard parts.count >= 3 else { continue }
            let serviceName = parts[0]
            let endpoint = parts[parts.count - 1]
            let pinned = cfg.effectiveSerial
            let matchesPixel = !pinned.isEmpty && serviceName.localizedCaseInsensitiveContains(pinned)

            if let colon = endpoint.lastIndex(of: ":"),
               let port = Int(endpoint[endpoint.index(after: colon)...]) {
                if matchesPixel {
                    if !targets.contains(where: { $0.caseInsensitiveCompare(endpoint) == .orderedSame }) {
                        targets.insert(endpoint, at: 0)
                    }
                    if !cfg.lanIP.isEmpty { Self.addUnique(&targets, "\(cfg.lanIP):\(port)") }
                    if !cfg.tailscaleIP.isEmpty { Self.addUnique(&targets, "\(cfg.tailscaleIP):\(port)") }
                } else {
                    Self.addUnique(&targets, endpoint)
                    if !cfg.lanIP.isEmpty { Self.addUnique(&targets, "\(cfg.lanIP):\(port)") }
                    if !cfg.tailscaleIP.isEmpty { Self.addUnique(&targets, "\(cfg.tailscaleIP):\(port)") }
                }
            }
        }

        // 2. Fallback to macOS `dns-sd` if `adb mdns services` returned nothing
        if targets.isEmpty {
            let (_, dnsOut, _) = runProcess(
                "/bin/zsh",
                arguments: ["-c", """
                BOUT=$(perl -e 'alarm 2; exec @ARGV' dns-sd -B _adb-tls-connect._tcp local. 2>/dev/null || true)
                INST=$(echo "$BOUT" | awk '/Add/{print $7; exit}')
                if [ -n "$INST" ]; then
                  LOUT=$(perl -e 'alarm 2; exec @ARGV' dns-sd -L "$INST" _adb-tls-connect._tcp local. 2>/dev/null || true)
                  echo "$LOUT" | sed -n 's/.*can be reached at [^:]*:\\([0-9]*\\).*/\\1/p' | head -n 1
                fi
                """],
                timeoutSec: 5.5
            )
            let portStr = dnsOut.trimmingCharacters(in: .whitespacesAndNewlines)
            if let port = Int(portStr), port > 0 {
                if !cfg.lanIP.isEmpty { Self.addUnique(&targets, "\(cfg.lanIP):\(port)") }
                if !cfg.tailscaleIP.isEmpty { Self.addUnique(&targets, "\(cfg.tailscaleIP):\(port)") }
            }
        }

        // 3. Static fallback port (LAN -> Tailscale)
        if !cfg.lanIP.isEmpty { Self.addUnique(&targets, "\(cfg.lanIP):\(cfg.adbPort)") }
        if !cfg.tailscaleIP.isEmpty { Self.addUnique(&targets, "\(cfg.tailscaleIP):\(cfg.adbPort)") }

        for target in targets {
            let (rc, out, _) = runAdb(["connect", target], timeoutSec: 2.5)
            if rc == 0 && (out.localizedCaseInsensitiveContains("connected to")
                        || out.localizedCaseInsensitiveContains("already connected")) {
                let (updated, _) = listAdbDevices()
                if let found = pickPreferredSerial(updated, config: cfg) {
                    setLastActiveSerial(found)
                    return found
                }
            }
        }

        // 4. Tailscale DeskBeacon (:1822) self-heal: bounce sticky off-desk Wi-Fi when docked,
        //    re-enable Android Wireless Debugging, and connect directly to the discovered TLS port.
        if let healed = tryHealViaDeskBridge(config: cfg) {
            setLastActiveSerial(healed)
            return healed
        }

        let (finalOnline, _) = listAdbDevices()
        if let finalFound = pickPreferredSerial(finalOnline, config: cfg) {
            setLastActiveSerial(finalFound)
            return finalFound
        }
        return nil
    }

    // MARK: - Live Parallel Telemetry, Beam & DeskPresence Refresh (Only while popover is open)

    func refreshAll(autoConnect: Bool) {
        refreshLock.lock()
        if isRefreshing {
            refreshLock.unlock()
            return
        }
        isRefreshing = true
        refreshLock.unlock()

        probeQueue.async { [weak self] in
            guard let self = self else { return }
            defer {
                self.refreshLock.lock()
                self.isRefreshing = false
                self.refreshLock.unlock()
            }

            let group = DispatchGroup()
            var newTelemetry = PixelTelemetry()
            var newBeam = BeamPixelAudioState()
            var newDesk = DeskPresenceSnapshot()

            group.enter()
            self.probeQueue.async {
                newTelemetry = self.probeTelemetrySync(allowMDNS: autoConnect)
                group.leave()
            }

            group.enter()
            self.probeQueue.async {
                newBeam = self.probeBeamAudioSync()
                group.leave()
            }

            group.enter()
            self.probeQueue.async {
                newDesk = self.probeDeskPresenceSync()
                group.leave()
            }

            group.wait()

            DispatchQueue.main.async {
                self.applyBeamAudioState(newBeam, notifyMenuBar: false)
                self.deskPresence = newDesk
                self.telemetry = newTelemetry
                self.onMenuBarNeedsUpdate?()
            }
        }
    }

    func refreshStatus(autoConnect: Bool = true) {
        refreshAll(autoConnect: autoConnect)
    }

    func probeTelemetrySync(allowMDNS: Bool) -> PixelTelemetry {
        let cfg = currentConfig()
        guard let serial = resolveOrReconnectADB(allowMDNS: allowMDNS) else {
            var t = PixelTelemetry()
            t.connected = false
            t.transportLabel = "Offline"
            return t
        }

        let notifFlag = cfg.unredactedNotifications ? " --noredact" : ""
        let shellProbe =
            "echo ===BAT===; dumpsys battery | grep -E 'level:|temperature:|AC powered:|USB powered:|Wireless powered:'; " +
            "echo ===PWR===; dumpsys power | grep -E 'mWakefulness=' | head -n 1; " +
            "echo ===KEY===; dumpsys window policy | grep -E 'showing=|isStatusBarKeyguard' | head -n 2; " +
            "echo ===WARP===; ps -A | grep -q '[w]arpkm-android' && echo RUNNING || echo STOPPED; " +
            "echo ===NOTIF===; dumpsys notification\(notifFlag) | grep -E 'NotificationRecord\\(|android\\.title=|android\\.text=|android\\.bigText=' | head -n 240"

        let (rc, out, _) = runAdb(["-s", serial, "shell", shellProbe], timeoutSec: 7.0)
        if rc != 0 && out.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            var offline = PixelTelemetry()
            offline.connected = false
            offline.transportLabel = "Offline"
            return offline
        }

        var t = PixelTelemetry()
        t.connected = true
        t.serial = serial
        t.transportLabel = classifyTransport(serial)

        var section = ""
        var notifLines: [String] = []

        for rawLine in out.split(separator: "\n", omittingEmptySubsequences: false) {
            let ln = String(rawLine).trimmingCharacters(in: .whitespacesAndNewlines)
            if ln.hasPrefix("===") && ln.hasSuffix("===") {
                section = ln
                continue
            }
            switch section {
            case "===BAT===":
                if ln.hasPrefix("level:") {
                    t.batteryLevel = Int(ln.replacingOccurrences(of: "level:", with: "").trimmingCharacters(in: .whitespaces)) ?? -1
                } else if ln.hasPrefix("temperature:") {
                    if let rawT = Double(ln.replacingOccurrences(of: "temperature:", with: "").trimmingCharacters(in: .whitespaces)) {
                        t.tempC = rawT / 10.0
                    }
                } else if ln == "Wireless powered: true" {
                    t.chargingLabel = "Wireless"
                } else if ln == "USB powered: true" {
                    t.chargingLabel = "USB"
                } else if ln == "AC powered: true" {
                    t.chargingLabel = "AC"
                }
            case "===PWR===":
                if ln.localizedCaseInsensitiveContains("Awake") { t.screenOn = true }
            case "===KEY===":
                if ln.localizedCaseInsensitiveContains("true") { t.locked = true }
            case "===WARP===":
                if ln == "RUNNING" { t.warpPeerRunning = true }
            case "===NOTIF===":
                notifLines.append(String(rawLine))
            default:
                break
            }
        }
        t.notifications = Self.parseNotifications(notifLines, maxItems: 25)
        return t
    }

    static func parseNotifications(_ lines: [String], maxItems: Int) -> [PixelNotificationItem] {
        var items: [PixelNotificationItem] = []
        var seen = Set<String>()

        var curPkg = ""
        var curApp = ""
        var curKey = ""
        var curTitle = ""
        var curText = ""
        var curBigText = ""
        var skipRecord = false
        var inRecord = false

        func flushCurrent() {
            guard inRecord, !skipRecord, !curPkg.isEmpty else { return }
            let body = !curBigText.isEmpty ? curBigText : curText
            guard !curTitle.isEmpty || !body.isEmpty else { return }
            let title = curTitle.isEmpty ? curApp : curTitle
            let dedupe = "\(curApp)|\(title)|\(body)"
            guard seen.insert(dedupe).inserted else { return }
            let stableId = !curKey.isEmpty ? curKey : "\(curPkg)|\(title)"
            items.append(PixelNotificationItem(
                id: stableId,
                key: curKey,
                package: curPkg,
                app: curApp,
                title: title,
                text: body
            ))
        }

        let pkgRegex = try? NSRegularExpression(pattern: #"pkg=([^\s]+)"#)
        let keyRegex = try? NSRegularExpression(pattern: #"key=([^\s]+?)(?::\s+Notification\(|\s|$)"#)
        let webRegex = try? NSRegularExpression(pattern: #"groupKey=Web:([^\s)]+)"#)

        func firstCapture(_ regex: NSRegularExpression?, in text: String) -> String {
            guard let regex = regex else { return "" }
            let ns = text as NSString
            guard let m = regex.firstMatch(in: text, range: NSRange(location: 0, length: ns.length)),
                  m.numberOfRanges > 1 else { return "" }
            return ns.substring(with: m.range(at: 1))
        }

        for rawLine in lines {
            let ln = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if ln.contains("NotificationRecord(") {
                flushCurrent()
                if items.count >= maxItems { break }

                inRecord = true
                curPkg = ""
                curApp = ""
                curKey = ""
                curTitle = ""
                curText = ""
                curBigText = ""
                skipRecord = ln.contains("GROUP_SUMMARY") || ln.contains("AUTOGROUP_SUMMARY")

                curPkg = firstCapture(pkgRegex, in: ln)
                curKey = firstCapture(keyRegex, in: ln).trimmingCharacters(in: CharacterSet(charactersIn: ":"))

                let webDomain = firstCapture(webRegex, in: ln)
                if !webDomain.isEmpty {
                    curApp = webDomain
                } else if !curPkg.isEmpty {
                    curApp = curPkg.split(separator: ".").last.map(String.init) ?? curPkg
                }
                continue
            }

            if !inRecord || skipRecord { continue }

            if curTitle.isEmpty && ln.contains("android.title=") {
                let val = extractExtraValue(ln, marker: "android.title=")
                if !val.isEmpty { curTitle = val }
            } else if curText.isEmpty && ln.contains("android.text=") {
                let val = extractExtraValue(ln, marker: "android.text=")
                if !val.isEmpty { curText = val }
            } else if curBigText.isEmpty && ln.contains("android.bigText=") {
                let val = extractExtraValue(ln, marker: "android.bigText=")
                if !val.isEmpty { curBigText = val }
            }
        }

        if items.count < maxItems { flushCurrent() }
        return items
    }

    private static func extractExtraValue(_ line: String, marker: String) -> String {
        guard let range = line.range(of: marker) else { return "" }
        var val = String(line[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
        if let paren = val.firstIndex(of: "(") {
            if val.hasSuffix(")") {
                val = String(val[val.index(after: paren)..<val.index(before: val.endIndex)])
            } else {
                let prefix = String(val[..<paren]).trimmingCharacters(in: .whitespaces)
                if !prefix.isEmpty && prefix.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "." || $0 == "$" }) {
                    val = String(val[val.index(after: paren)...])
                }
            }
        }
        val = val.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = val.lowercased()
        if val.isEmpty || lower == "null" || lower == "contents hidden" || val == "String ()" {
            return ""
        }
        return val
    }

    // MARK: - Mirroring (Flicker-Free OpenGL on PG32UCDP, Codec-Selectable, scrcpy v5.0.1)

    func startMirror(mode: MirrorMode, codecOverride: String? = nil) {
        DispatchQueue.main.async { self.busyMessage = "Starting \(mode.label)…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.startMirrorSync(mode: mode, codecOverride: codecOverride)
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
        }
    }

    func startMirrorSync(
        mode: MirrorMode,
        codecOverride: String? = nil,
        bitrateOverride: String? = nil,
        resolutionOverride: String? = nil,
        maxFpsOverride: Int? = nil,
        includeAudioOverride: Bool? = nil
    ) -> (Bool, String) {
        _ = stopMirrorSync(killExternal: false)
        guard let serial = resolveOrReconnectADB(allowMDNS: true) else {
            return (false, "Pixel unreachable — check USB, LAN Wi-Fi, or Tailscale Wireless Debugging.")
        }

        let rawCodec = (codecOverride ?? currentVideoCodec()).lowercased()
        let codec = ["av1", "h265", "h264"].contains(rawCodec) ? rawCodec : "h264"
        let bitrate = (bitrateOverride?.isEmpty == false) ? bitrateOverride! : "12M"
        let maxFps = max(15, min(120, maxFpsOverride ?? 60))
        let flexRes = (resolutionOverride?.isEmpty == false) ? resolutionOverride! : "1280x960/240"
        let camRes = (resolutionOverride?.isEmpty == false) ? resolutionOverride! : "1920x1080"

        // Live anti-collision check against Beam.app's native Pixel audio mixer
        let liveBeam = probeBeamAudioSync()
        DispatchQueue.main.async { [weak self] in
            self?.applyBeamAudioState(liveBeam, notifyMenuBar: true)
        }
        let audioBusy = liveBeam.streaming
        let includeAudio = !audioBusy && (includeAudioOverride ?? currentMirrorIncludesAudio())

        var args: [String] = [
            "-s", serial,
            "--hwdec=disabled",
            "--render-driver=opengl",
        ]

        switch mode {
        case .screenOff:
            args += [
                "--video-codec=\(codec)",
                "--video-bit-rate=\(bitrate)",
                "--max-fps=\(maxFps)",
                "--keyboard=uhid",
                "--turn-screen-off",
                "--power-off-on-close",
                "--keep-active",
                "--window-title=Pixel Mirror",
            ]
            if !includeAudio { args.append("--no-audio") }
        case .screenOn:
            args += [
                "--video-codec=\(codec)",
                "--video-bit-rate=\(bitrate)",
                "--max-fps=\(maxFps)",
                "--keyboard=uhid",
                "--keep-active",
                "--window-title=Pixel Mirror",
            ]
            if !includeAudio { args.append("--no-audio") }
        case .flexDisplay:
            args += [
                "--new-display=\(flexRes)",
                "--flex-display",
                "--no-vd-destroy-content",
                "--video-codec=\(codec)",
                "--video-bit-rate=\(bitrate)",
                "--max-fps=\(maxFps)",
                "--keyboard=uhid",
                "--turn-screen-off",
                "--keep-active",
                "--window-title=Pixel Flex Display",
            ]
            if !includeAudio { args.append("--no-audio") }
        case .webcam:
            args += [
                "--video-source=camera",
                "--camera-facing=back",
                "--camera-size=\(camRes)",
                "--camera-fps=\(min(60, maxFps))",
                "--window-title=Pixel Camera",
            ]
            if !includeAudio { args.append("--no-audio") }
        }

        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: scrcpyPath)
        proc.arguments = args
        var env = ProcessInfo.processInfo.environment
        env["ADB"] = adbPath
        proc.environment = env
        proc.standardInput = FileHandle.nullDevice
        proc.standardOutput = FileHandle.nullDevice

        let errPipe = Pipe()
        proc.standardError = errPipe
        let errLock = NSLock()
        var errBuffer = ""
        var exitedEarly = false
        var earlyExitCode: Int32 = -1

        errPipe.fileHandleForReading.readabilityHandler = { fh in
            let data = fh.availableData
            if data.isEmpty {
                fh.readabilityHandler = nil
                return
            }
            if let chunk = String(data: data, encoding: .utf8) {
                errLock.lock()
                if errBuffer.count < 1500 {
                    errBuffer.append(chunk)
                }
                errLock.unlock()
            }
        }

        proc.terminationHandler = { [weak self] finishedProc in
            errPipe.fileHandleForReading.readabilityHandler = nil
            errLock.lock()
            exitedEarly = true
            earlyExitCode = finishedProc.terminationStatus
            errLock.unlock()

            guard let self = self else { return }
            var wasTracked = false
            self.procLock.lock()
            if self.mirrorProcess === finishedProc {
                self.mirrorProcess = nil
                self.cachedActiveMirrorMode = nil
                wasTracked = true
            }
            self.procLock.unlock()

            if wasTracked {
                DispatchQueue.main.async {
                    self.activeMirrorMode = nil
                    self.onMenuBarNeedsUpdate?()
                }
            }
        }

        do {
            try proc.run()
        } catch {
            errPipe.fileHandleForReading.readabilityHandler = nil
            let msg = "scrcpy launch failed: \(error.localizedDescription)"
            Self.log("[scrcpy] \(msg)")
            return (false, msg)
        }

        let pid = proc.processIdentifier
        procLock.lock()
        errLock.lock()
        let alreadyExited = exitedEarly
        errLock.unlock()
        if !alreadyExited {
            mirrorProcess = proc
            cachedActiveMirrorMode = mode
        }
        procLock.unlock()

        if !alreadyExited {
            DispatchQueue.main.async {
                self.activeMirrorMode = mode
                self.onMenuBarNeedsUpdate?()
            }
        }

        // Give scrcpy 450ms to surface instant startup failures (matching Windows PixelWin)
        usleep(450_000)

        errLock.lock()
        let failed = exitedEarly || !proc.isRunning
        let code = earlyExitCode
        let stderrText = errBuffer
        errLock.unlock()

        if failed {
            let lastLine = stderrText
                .split(separator: "\n")
                .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                .last(where: { !$0.isEmpty }) ?? "exit \(code)"
            let msg = "Mirror exited immediately: \(lastLine)"
            Self.log("[scrcpy] \(msg)")
            return (false, msg)
        }

        if mode == .webcam {
            let okMsg = "1080p60 Cam active (flicker-free OpenGL)"
            Self.log("[scrcpy] started pid=\(pid) mode=\(mode.rawValue) serial=\(serial)")
            return (true, okMsg)
        } else {
            let okMsg = "\(mode.label) active (\(codec.uppercased()) · OpenGL)"
            Self.log("[scrcpy] started pid=\(pid) mode=\(mode.rawValue) serial=\(serial) codec=\(codec)")
            return (true, okMsg)
        }
    }

    func stopMirror(killExternal: Bool = true) {
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.stopMirrorSync(killExternal: killExternal)
            self.showBanner(msg)
        }
    }

    @discardableResult
    func stopMirrorSync(killExternal: Bool = true) -> (Bool, String) {
        procLock.lock()
        let p = mirrorProcess
        mirrorProcess = nil
        cachedActiveMirrorMode = nil
        procLock.unlock()

        var stoppedAny = false
        if let p = p, p.isRunning {
            p.terminate()
            for _ in 0..<8 {
                if !p.isRunning { break }
                usleep(50_000)
            }
            if p.isRunning {
                kill(p.processIdentifier, SIGKILL)
            }
            stoppedAny = true
        }

        if killExternal && !stoppedAny {
            let (rc, _, _) = runProcess("/usr/bin/pkill", arguments: ["-x", "scrcpy"], timeoutSec: 2.0)
            if rc == 0 { stoppedAny = true }
        }

        DispatchQueue.main.async {
            self.activeMirrorMode = nil
            self.onMenuBarNeedsUpdate?()
        }
        return (stoppedAny, stoppedAny ? "Stopped scrcpy mirror window." : "No active mirror window.")
    }

    // MARK: - Thin Synced Control for Beam.app Native Pixel Audio Mixer (127.0.0.1:18420)

    private func requestBeamPixelAudioSync(path: String, method: String, timeoutSec: Double = 0.6) -> BeamPixelAudioState? {
        guard let url = URL(string: beamAPIBase + path) else { return nil }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: timeoutSec)
        req.httpMethod = method

        var resultData: Data?
        let sem = DispatchSemaphore(value: 0)
        let task = httpSession.dataTask(with: req) { data, resp, _ in
            if let http = resp as? HTTPURLResponse, http.statusCode == 200 {
                resultData = data
            }
            sem.signal()
        }
        task.resume()
        if sem.wait(timeout: .now() + timeoutSec + 0.1) == .timedOut {
            task.cancel()
        }

        guard let data = resultData,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        return BeamPixelAudioState(
            reachable: true,
            streaming: (json["streaming"] as? Bool) ?? false,
            connecting: (json["connecting"] as? Bool) ?? false,
            route: (json["output_route"] as? String) ?? "",
            status: (json["status"] as? String) ?? ""
        )
    }

    func probeBeamAudioSync() -> BeamPixelAudioState {
        requestBeamPixelAudioSync(path: "/pixel-audio", method: "GET", timeoutSec: 0.45) ?? BeamPixelAudioState()
    }

    func controlBeamAudioSync(_ action: String) -> (BeamPixelAudioState, String) {
        let norm = action.lowercased()
        if norm == "toggle" { return toggleBeamAudioSync() }
        let path = norm == "start" ? "/pixel-audio/start" : (norm == "stop" ? "/pixel-audio/stop" : "/pixel-audio")
        let method = path == "/pixel-audio" ? "GET" : "POST"
        if let st = requestBeamPixelAudioSync(path: path, method: method, timeoutSec: 0.9) {
            DispatchQueue.main.async { [weak self] in
                self?.applyBeamAudioState(st, notifyMenuBar: true)
            }
            return (st, st.status.isEmpty ? "Beam audio \(norm) OK" : st.status)
        }
        return (BeamPixelAudioState(reachable: false), "Beam unreachable on :18420 — open Beam.app")
    }

    private func applyBeamAudioState(_ st: BeamPixelAudioState, notifyMenuBar: Bool) {
        self.beamAppReachable = st.reachable
        self.beamAudioStreaming = st.streaming
        self.beamAudioConnecting = st.connecting
        self.beamAudioRoute = st.route
        if notifyMenuBar {
            self.onMenuBarNeedsUpdate?()
        }
    }

    func syncBeamAudioState() {
        probeQueue.async { [weak self] in
            guard let self = self else { return }
            let st = self.probeBeamAudioSync()
            DispatchQueue.main.async {
                self.applyBeamAudioState(st, notifyMenuBar: true)
            }
        }
    }

    func toggleBeamAudioSync() -> (BeamPixelAudioState, String) {
        var st = requestBeamPixelAudioSync(path: "/pixel-audio/toggle", method: "POST", timeoutSec: 0.9)
        if st == nil {
            _ = runProcess("/usr/bin/open", arguments: ["-gj", "-a", "/Applications/Beam.app"], timeoutSec: 3.0)
            for _ in 0..<12 {
                usleep(200_000)
                if requestBeamPixelAudioSync(path: "/pixel-audio", method: "GET", timeoutSec: 0.35) != nil {
                    st = requestBeamPixelAudioSync(path: "/pixel-audio/start", method: "POST", timeoutSec: 0.9)
                    break
                }
            }
        }

        if let st = st {
            let msg = (st.connecting || st.streaming)
                ? "Beam Pixel mixer: \(st.status.isEmpty ? "Connecting…" : st.status)"
                : "Stopped Pixel audio in Beam"
            return (st, msg)
        }
        return (BeamPixelAudioState(reachable: false), "Beam unreachable on :18420 — open Beam.app")
    }

    func toggleBeamAudio() {
        let wasStreaming = beamAudioStreaming
        DispatchQueue.main.async {
            self.busyMessage = wasStreaming ? "Stopping Beam audio…" : "Connecting Beam audio…"
        }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (st, msg) = self.toggleBeamAudioSync()
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.applyBeamAudioState(st, notifyMenuBar: true)
                self.lastBanner = msg
            }
        }
    }

    // MARK: - WarpKM Cursor & Quick Device Actions

    func jumpCursorToPixelSync() -> String {
        guard FileManager.default.isExecutableFile(atPath: warpkmCLIPath) else {
            return "WarpKM CLI not found at \(warpkmCLIPath)"
        }
        let (rc, out, err) = runProcess(warpkmCLIPath, arguments: ["jump", "pixel"], timeoutSec: 3.0)
        let combined = out.isEmpty ? err : out

        if combined.localizedCaseInsensitiveContains("offline") || combined.localizedCaseInsensitiveContains("not running") {
            let (started, startMsg) = ensureWarpPeerOnPixel()
            if !started { return startMsg }
            usleep(1_300_000)
            let (retryRc, retryOut, retryErr) = runProcess(warpkmCLIPath, arguments: ["jump", "pixel"], timeoutSec: 3.0)
            let retryCombined = retryOut.isEmpty ? retryErr : retryOut
            return (retryRc == 0 && retryCombined.localizedCaseInsensitiveContains("\"ok\":true"))
                ? "WarpKM cursor live on Pixel! (⌃⌥⌘⎋ to release)"
                : "Started Pixel peer — wait 1s & click Warp again."
        }

        if rc == 0 && (combined.localizedCaseInsensitiveContains("\"ok\":true") || combined.isEmpty) {
            return "WarpKM cursor live on Pixel! (push edge or ⌃⌥⌘⎋ to return)"
        }
        return combined.isEmpty ? "WarpKM jump failed (exit \(rc))." : "WarpKM: \(combined)"
    }

    func jumpCursorToPixel() {
        DispatchQueue.main.async { self.busyMessage = "Warping cursor to Pixel…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let msg = self.jumpCursorToPixelSync()
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
        }
    }

    func startWarpPeer() {
        DispatchQueue.main.async { self.busyMessage = "Restarting WarpKM UHID peer…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.ensureWarpPeerOnPixel()
            usleep(1_200_000)
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
            self.refreshAll(autoConnect: false)
        }
    }

    @discardableResult
    private func ensureWarpPeerOnPixel() -> (Bool, String) {
        guard let serial = resolveOrReconnectADB(allowMDNS: true) else {
            return (false, "Pixel ADB offline — cannot start WarpKM peer")
        }
        guard FileManager.default.fileExists(atPath: warpkmAndroidBin) else {
            return (false, "Missing \(warpkmAndroidBin)")
        }
        let peers = currentConfig().warpkmPeers
        let safePeers = peers.replacingOccurrences(of: "'", with: "")
        _ = runAdb(["-s", serial, "shell", "pkill -x warpkm-android 2>/dev/null || true"], timeoutSec: 3.0)
        let (pushRc, _, pushErr) = runAdb(["-s", serial, "push", warpkmAndroidBin, "/data/local/tmp/warpkm-android"], timeoutSec: 8.0)
        guard pushRc == 0 else {
            return (false, "WarpKM push failed: \(pushErr)")
        }
        let launchCmd = "chmod 755 /data/local/tmp/warpkm-android && rm -f /data/local/tmp/warpkm-android.log && setsid /data/local/tmp/warpkm-android -listen :48890 -peers '\(safePeers)' -role client -log /data/local/tmp/warpkm-android.log </dev/null >/dev/null 2>&1 &"
        let (runRc, _, runErr) = runAdb(["-s", serial, "shell", launchCmd], timeoutSec: 5.0)
        if runRc != 0 {
            return (false, "WarpKM launch failed: \(runErr)")
        }
        return (true, "WarpKM UHID cursor peer running on Pixel")
    }

    func sendKeyEventSync(_ keyCode: Int, label: String) -> (Bool, String) {
        guard let serial = resolveOrReconnectADB(allowMDNS: true) else {
            return (false, "Pixel offline — click Reconnect.")
        }
        let (rc, _, err) = runAdb(["-s", serial, "shell", "input", "keyevent", String(keyCode)], timeoutSec: 4.0)
        return rc == 0 ? (true, label) : (false, "Keyevent failed: \(err)")
    }

    func toggleWakeSleep() {
        let wasOn = telemetry.screenOn
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let kc = wasOn ? 223 : 224
            let (_, msg) = self.sendKeyEventSync(kc, label: wasOn ? "Pixel put to sleep" : "Pixel woken up")
            self.showBanner(msg)
            usleep(250_000)
            self.refreshAll(autoConnect: false)
        }
    }

    func lockPixel() {
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.sendKeyEventSync(223, label: "Pixel locked & screen off")
            self.showBanner(msg)
            usleep(250_000)
            self.refreshAll(autoConnect: false)
        }
    }

    func volumeUp() {
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.sendKeyEventSync(24, label: "Pixel Volume +")
            self.showBanner(msg)
        }
    }

    func volumeDown() {
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.sendKeyEventSync(25, label: "Pixel Volume −")
            self.showBanner(msg)
        }
    }

    func mediaPlayPause() {
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            guard let serial = self.resolveOrReconnectADB(allowMDNS: true) else {
                self.showBanner("Pixel offline.")
                return
            }
            let (rc, _, err) = self.runAdb(["-s", serial, "shell", "cmd", "media_session", "dispatch", "play-pause"], timeoutSec: 4.0)
            self.showBanner(rc == 0 ? "Toggled Pixel media play/pause" : "Media toggle failed: \(err)")
        }
    }

    func openTermuxSsh() {
        let cfg = currentConfig()
        let host = !cfg.tailscaleIP.isEmpty ? cfg.tailscaleIP : cfg.lanIP
        let target = cfg.termuxUser.isEmpty ? host : "\(cfg.termuxUser)@\(host)"
        let keyPart = FileManager.default.fileExists(atPath: meshSshKeyPath)
            ? "-i \"\(meshSshKeyPath)\" -o IdentitiesOnly=yes "
            : ""
        let sshCmd = "ssh -p \(cfg.termuxSshPort) \(keyPart)-o StrictHostKeyChecking=accept-new \(target)"

        actionQueue.async { [weak self] in
            guard let self = self else { return }
            if FileManager.default.fileExists(atPath: "/Applications/Ghostty.app") {
                _ = self.runProcess(
                    "/usr/bin/open",
                    arguments: ["-na", "/Applications/Ghostty.app", "--args", "-e", "/bin/zsh", "-lc", sshCmd],
                    timeoutSec: 4.0
                )
            } else {
                let escaped = sshCmd.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"")
                _ = self.runProcess(
                    "/usr/bin/osascript",
                    arguments: [
                        "-e", "tell application \"Terminal\" to do script \"\(escaped)\"",
                        "-e", "tell application \"Terminal\" to activate"
                    ],
                    timeoutSec: 4.0
                )
            }
            self.showBanner("Opened Termux SSH (\(target):\(cfg.termuxSshPort))")
        }
    }

    // MARK: - 3-Tier Clipboard Sync (Tasker HTTP -> Termux SSH -> Droidrun Portal)

    private func candidateHosts() -> [String] {
        let cfg = currentConfig()
        var hosts: [String] = []
        // Prefer WireGuard-encrypted Tailscale IP first for HTTP bridge (DeskBeacon :1822 binds Tailscale-only).
        Self.addUnique(&hosts, cfg.tailscaleIP)
        Self.addUnique(&hosts, cfg.lanIP)
        return hosts
    }

    private func tryTaskerPost(path: String, payload: [String: Any]) -> Bool {
        let cfg = currentConfig()
        guard let body = try? JSONSerialization.data(withJSONObject: payload) else { return false }
        let token = loadTaskerToken()

        for host in candidateHosts() {
            guard let url = URL(string: "http://\(host):\(cfg.taskerPort)\(path)") else { continue }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            if !token.isEmpty {
                req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
                req.setValue(token, forHTTPHeaderField: "X-Token")
            }
            req.httpBody = body

            var ok = false
            let sem = DispatchSemaphore(value: 0)
            let task = httpSession.dataTask(with: req) { _, resp, _ in
                if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) { ok = true }
                sem.signal()
            }
            task.resume()
            if sem.wait(timeout: .now() + 1.8) == .timedOut { task.cancel() }
            if ok { return true }
        }
        return false
    }

    private func tryTaskerGetClipboard() -> String? {
        let cfg = currentConfig()
        let token = loadTaskerToken()

        for host in candidateHosts() {
            guard let url = URL(string: "http://\(host):\(cfg.taskerPort)/clipboard/get") else { continue }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            if !token.isEmpty {
                req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
                req.setValue(token, forHTTPHeaderField: "X-Token")
            }

            var result: String? = nil
            let sem = DispatchSemaphore(value: 0)
            let task = httpSession.dataTask(with: req) { data, resp, _ in
                if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                   let data = data, let rawBody = String(data: data, encoding: .utf8) {
                    let body = Self.trimTrailingNewlines(rawBody)
                    if !body.isEmpty {
                        if body.trimmingCharacters(in: .whitespaces).hasPrefix("{"),
                           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                            result = (obj["text"] as? String) ?? (obj["clipboard"] as? String)
                        } else {
                            result = body
                        }
                    }
                }
                sem.signal()
            }
            task.resume()
            if sem.wait(timeout: .now() + 1.8) == .timedOut { task.cancel() }
            if let r = result, !r.isEmpty { return r }
        }
        return nil
    }

    private static func sameIpv4Prefix24(_ a: String, _ b: String) -> Bool {
        let pa = a.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ".")
        let pb = b.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ".")
        guard pa.count == 4, pb.count == 4 else { return false }
        return pa[0] == pb[0] && pa[1] == pb[1] && pa[2] == pb[2]
    }

    private func tryConnectBridgeTlsPort(_ tlsPort: Int, reportedLanIp: String, config cfg: PixelBridgeConfig) -> String? {
        guard tlsPort > 0 && tlsPort <= 65535 else { return nil }
        var healTargets: [String] = []
        if !cfg.lanIP.isEmpty && (reportedLanIp.isEmpty || Self.sameIpv4Prefix24(cfg.lanIP, reportedLanIp)) {
            Self.addUnique(&healTargets, "\(cfg.lanIP):\(tlsPort)")
        }
        if !cfg.tailscaleIP.isEmpty {
            Self.addUnique(&healTargets, "\(cfg.tailscaleIP):\(tlsPort)")
        }
        for target in healTargets {
            let (rc, out, _) = runAdb(["connect", target], timeoutSec: 2.5)
            if rc == 0 && (out.localizedCaseInsensitiveContains("connected to")
                        || out.localizedCaseInsensitiveContains("already connected")) {
                let (updated, _) = listAdbDevices()
                if let found = pickPreferredSerial(updated, config: cfg) {
                    return found
                }
            }
        }
        return nil
    }

    private func tryHealViaDeskBridge(config cfg: PixelBridgeConfig) -> String? {
        let token = loadTaskerToken()
        guard !token.isEmpty else { return nil }
        let hosts = candidateHosts()
        guard !hosts.isEmpty else { return nil }

        var activeBridgeHost = ""
        var wirelessDocked = false
        var reportedLanIp = ""
        var quickTlsPort = -1

        for host in hosts {
            guard let url = URL(string: "http://\(host):\(cfg.taskerPort)/status") else { continue }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            req.setValue(token, forHTTPHeaderField: "X-Token")

            var parsed: [String: Any]? = nil
            let sem = DispatchSemaphore(value: 0)
            let task = httpSession.dataTask(with: req) { data, resp, _ in
                if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                   let data = data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                    parsed = obj
                }
                sem.signal()
            }
            task.resume()
            if sem.wait(timeout: .now() + 1.8) == .timedOut { task.cancel() }
            if let obj = parsed {
                activeBridgeHost = host
                wirelessDocked = (obj["wireless_docked"] as? Bool) ?? false
                reportedLanIp = (obj["lan_ip"] as? String) ?? ""
                quickTlsPort = (obj["adb_tls_port"] as? Int) ?? -1
                break
            }
        }

        guard !activeBridgeHost.isEmpty else { return nil }

        let dockedOnWrongWifi = wirelessDocked
            && !cfg.lanIP.isEmpty
            && !reportedLanIp.isEmpty
            && !Self.sameIpv4Prefix24(cfg.lanIP, reportedLanIp)

        if !dockedOnWrongWifi && quickTlsPort > 0 {
            if let quick = tryConnectBridgeTlsPort(quickTlsPort, reportedLanIp: reportedLanIp, config: cfg) {
                return quick
            }
        }

        var allowActiveHeal = false
        var allowWifiBounce = false
        let now = Date()
        healLock.lock()
        if now.timeIntervalSince(lastBridgeHealTime) >= 15.0 {
            lastBridgeHealTime = now
            allowActiveHeal = true
        }
        if dockedOnWrongWifi && now.timeIntervalSince(lastWifiBounceTime) >= 90.0 {
            lastWifiBounceTime = now
            allowWifiBounce = true
        }
        healLock.unlock()

        if allowWifiBounce {
            Self.log("[heal] Pixel wirelessly docked on \(reportedLanIp) (expected \(cfg.lanIP) subnet); bouncing Wi-Fi via Termux SSH")
            let (sshOk, _) = tryTermuxSsh("nohup sh -c 'termux-wifi-enable false; sleep 3; termux-wifi-enable true' >/dev/null 2>&1 &")
            if sshOk {
                Thread.sleep(forTimeInterval: 6.5)
                reportedLanIp = ""
                allowActiveHeal = true
            }
        }

        guard allowActiveHeal else { return nil }

        guard let enableUrl = URL(string: "http://\(activeBridgeHost):\(cfg.taskerPort)/adb/enable") else { return nil }
        var req = URLRequest(url: enableUrl, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 6.5)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(token, forHTTPHeaderField: "X-Token")
        req.httpBody = Data("{}".utf8)

        var enableResp: [String: Any]? = nil
        let sem = DispatchSemaphore(value: 0)
        let task = bridgeHealSession.dataTask(with: req) { data, resp, _ in
            if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
               let data = data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                enableResp = obj
            }
            sem.signal()
        }
        task.resume()
        if sem.wait(timeout: .now() + 7.0) == .timedOut { task.cancel() }

        if let obj = enableResp, let tlsPort = obj["tls_port"] as? Int, tlsPort > 0 {
            let newLan = (obj["lan_ip"] as? String) ?? reportedLanIp
            if let healed = tryConnectBridgeTlsPort(tlsPort, reportedLanIp: newLan, config: cfg) {
                Self.log("[heal] Auto-recovered Wireless ADB via DeskBeacon -> \(healed)")
                return healed
            }
        }

        return nil
    }

    private func tryTermuxSsh(_ remoteCmd: String, stdinText: String? = nil) -> (Bool, String) {
        let cfg = currentConfig()
        var hosts: [String] = []
        Self.addUnique(&hosts, cfg.tailscaleIP)
        Self.addUnique(&hosts, cfg.lanIP)

        for host in hosts {
            let target = cfg.termuxUser.isEmpty ? host : "\(cfg.termuxUser)@\(host)"
            var args = [
                "-p", String(cfg.termuxSshPort),
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=2",
                "-o", "StrictHostKeyChecking=accept-new"
            ]
            if FileManager.default.fileExists(atPath: meshSshKeyPath) {
                args += ["-i", meshSshKeyPath, "-o", "IdentitiesOnly=yes"]
            }
            args += [target, remoteCmd]

            let (rc, out, _) = runProcess("/usr/bin/ssh", arguments: args, timeoutSec: 5.0, stdinText: stdinText)
            if rc == 0 { return (true, out) }
        }
        return (false, "")
    }

    func pushClipboardTextSync(_ txt: String) -> (Bool, String) {
        if tryTaskerPost(path: "/clipboard/set", payload: ["text": txt]) {
            return (true, "Sent \(txt.count) chars to Pixel clipboard (Tasker)")
        }
        let (sshOk, _) = tryTermuxSsh("termux-clipboard-set", stdinText: txt)
        if sshOk {
            return (true, "Sent \(txt.count) chars to Pixel clipboard (Termux)")
        }
        if let serial = resolveOrReconnectADB(allowMDNS: true) {
            let escaped = txt.replacingOccurrences(of: "'", with: "'\"'\"'")
            let (rc, out, err) = runAdb(
                ["-s", serial, "shell", "content call --uri content://com.droidrun.portal/ --method set_clipboard --arg '\(escaped)'"],
                timeoutSec: 5.0
            )
            if rc == 0
                && !out.localizedCaseInsensitiveContains("Could not find provider")
                && !err.localizedCaseInsensitiveContains("Could not find provider") {
                return (true, "Sent \(txt.count) chars to Pixel clipboard (Portal)")
            }
        }
        return (false, "Clipboard push failed (ensure Termux sshd :8022 or Tasker :1821 is active).")
    }

    func pullClipboardTextSync() -> (Bool, String, String) {
        if let t = tryTaskerGetClipboard(), !t.isEmpty {
            return (true, t, "Pulled \(t.count) chars from Pixel (Tasker)")
        }
        let (sshOk, sshOut) = tryTermuxSsh("termux-clipboard-get")
        if sshOk && !sshOut.isEmpty {
            return (true, sshOut, "Pulled \(sshOut.count) chars from Pixel (Termux)")
        }
        if let serial = resolveOrReconnectADB(allowMDNS: true) {
            let (rc, out, _) = runAdb(
                ["-s", serial, "shell", "content call --uri content://com.droidrun.portal/ --method get_clipboard"],
                timeoutSec: 5.0
            )
            if rc == 0, let r = out.range(of: "result=", options: .caseInsensitive) {
                let text = String(out[r.upperBound...]).trimmingCharacters(in: CharacterSet(charactersIn: "}] \n\r\""))
                if !text.isEmpty && !text.localizedCaseInsensitiveContains("error") {
                    return (true, text, "Pulled \(text.count) chars from Pixel (Portal)")
                }
            }
        }
        return (false, "", "Pixel clipboard empty (Android 17 background reads need Tasker or foreground Termux).")
    }

    func pushClipboardToPixel() {
        let txt = NSPasteboard.general.string(forType: .string) ?? ""
        guard !txt.isEmpty else {
            showBanner("Mac clipboard is empty.")
            return
        }
        DispatchQueue.main.async { self.busyMessage = "Sending clipboard to Pixel…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            defer { DispatchQueue.main.async { self.busyMessage = nil } }

            if self.tryTaskerPost(path: "/clipboard/set", payload: ["text": txt]) {
                self.showBanner("Sent \(txt.count) chars to Pixel clipboard (Tasker)")
                return
            }
            let (sshOk, _) = self.tryTermuxSsh("termux-clipboard-set", stdinText: txt)
            if sshOk {
                self.showBanner("Sent \(txt.count) chars to Pixel clipboard (Termux)")
                return
            }
            if let serial = self.resolveOrReconnectADB(allowMDNS: true) {
                let escaped = txt.replacingOccurrences(of: "'", with: "'\"'\"'")
                let (rc, out, err) = self.runAdb(
                    ["-s", serial, "shell", "content call --uri content://com.droidrun.portal/ --method set_clipboard --arg '\(escaped)'"],
                    timeoutSec: 5.0
                )
                if rc == 0
                    && !out.localizedCaseInsensitiveContains("Could not find provider")
                    && !err.localizedCaseInsensitiveContains("Could not find provider") {
                    self.showBanner("Sent \(txt.count) chars to Pixel clipboard (Portal)")
                    return
                }
            }
            self.showBanner("Clipboard push failed (ensure Termux sshd :8022 or Tasker :1821 is active).")
        }
    }

    func pullClipboardFromPixel() {
        DispatchQueue.main.async { self.busyMessage = "Reading Pixel clipboard…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            defer { DispatchQueue.main.async { self.busyMessage = nil } }

            func apply(_ text: String, source: String) {
                DispatchQueue.main.async {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(text, forType: .string)
                }
                self.showBanner("Pulled \(text.count) chars from Pixel (\(source))")
            }

            if let t = self.tryTaskerGetClipboard(), !t.isEmpty {
                apply(t, source: "Tasker")
                return
            }
            let (sshOk, sshOut) = self.tryTermuxSsh("termux-clipboard-get")
            if sshOk && !sshOut.isEmpty {
                apply(sshOut, source: "Termux")
                return
            }
            if let serial = self.resolveOrReconnectADB(allowMDNS: true) {
                let (rc, out, _) = self.runAdb(
                    ["-s", serial, "shell", "content call --uri content://com.droidrun.portal/ --method get_clipboard"],
                    timeoutSec: 5.0
                )
                if rc == 0, let r = out.range(of: "result=", options: .caseInsensitive) {
                    let text = String(out[r.upperBound...]).trimmingCharacters(in: CharacterSet(charactersIn: "}] \n\r\""))
                    if !text.isEmpty && !text.localizedCaseInsensitiveContains("error") {
                        apply(text, source: "Portal")
                        return
                    }
                }
            }
            self.showBanner("Pixel clipboard empty (Android 17 background reads need Tasker or foreground Termux).")
        }
    }

    // MARK: - Notification Actions

    func copyNotification(_ item: PixelNotificationItem) {
        let payload = item.text.isEmpty ? item.title : "\(item.title)\n\(item.text)"
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(payload, forType: .string)
        showBanner("Copied notification from \(item.app) to clipboard")
    }

    func openNotificationApp(_ item: PixelNotificationItem) {
        guard !item.package.isEmpty else { return }
        actionQueue.async { [weak self] in
            guard let self = self, let serial = self.resolveOrReconnectADB(allowMDNS: true) else {
                self?.showBanner("Pixel offline.")
                return
            }
            let (rc, _, err) = self.runAdb(
                ["-s", serial, "shell", "monkey", "-p", item.package, "-c", "android.intent.category.LAUNCHER", "1"],
                timeoutSec: 5.0
            )
            self.showBanner(rc == 0 ? "Opened \(item.app) on Pixel" : "Launch failed for \(item.package): \(err)")
        }
    }

    func dismissNotification(_ item: PixelNotificationItem) {
        guard !item.key.isEmpty else { return }
        DispatchQueue.main.async { self.busyMessage = "Dismissing \(item.app)…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            defer { DispatchQueue.main.async { self.busyMessage = nil } }
            guard let serial = self.resolveOrReconnectADB(allowMDNS: true) else {
                self.showBanner("Pixel offline.")
                return
            }
            let escapedKey = item.key.replacingOccurrences(of: "'", with: "'\"'\"'")
            let (rc, out, err) = self.runAdb(
                ["-s", serial, "shell", "cmd notification snooze --for 86400000 '\(escapedKey)'"],
                timeoutSec: 5.0
            )
            let hasErr = err.localizedCaseInsensitiveContains("Exception")
                || out.localizedCaseInsensitiveContains("Exception")
                || err.localizedCaseInsensitiveContains("Error")
            if rc == 0 && !hasErr {
                self.showBanner("Dismissed notification from \(item.app)")
            } else {
                let detail = !err.isEmpty ? err : out
                self.showBanner("Dismiss failed: \(detail)")
            }
            self.refreshAll(autoConnect: false)
        }
    }

    func reconnectWirelessADB() {
        guard canReconnect else { return }
        DispatchQueue.main.async { self.busyMessage = "Scanning USB, LAN mDNS & Tailscale…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let serial = self.resolveOrReconnectADB(allowMDNS: true)
            let msg: String
            if let s = serial {
                msg = "Connected: \(s) (\(self.classifyTransport(s)))"
            } else {
                msg = "Pixel not found on USB, LAN mDNS, or Tailscale."
            }
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
            self.refreshAll(autoConnect: false)
        }
    }

    // MARK: - DeskPresence BLE Proximity Integration

    private static func applyDeskPresenceDict(_ obj: [String: Any], into snap: inout DeskPresenceSnapshot, checkTimestampAge: Bool) {
        if checkTimestampAge {
            let ts = (obj["timestamp_ms"] as? Double) ?? 0
            let ageSec = Date().timeIntervalSince1970 - (ts / 1000.0)
            snap.running = ageSec >= -5 && ageSec < 95
        }
        snap.enabled = (obj["enabled"] as? Bool) ?? true
        snap.sleepMode = (obj["sleep_mode"] as? Bool) ?? false
        snap.accessibilityTrusted = (obj["accessibility_trusted"] as? Bool) ?? false
        snap.keychainSaved = (obj["keychain_password_saved"] as? Bool) ?? false
        snap.lastEvent = (obj["last_event"] as? String) ?? ""
        if let px = obj["pixel"] as? [String: Any] {
            let pxAge = (px["age_ms"] as? Int) ?? -1
            snap.pixelSeen = ((px["seen"] as? Bool) ?? false) && pxAge >= 0 && pxAge < 20000
            snap.pixelRssi = (px["ema_rssi"] as? Double) ?? -127
            snap.pixelDocked = (px["wireless_docked"] as? Bool) ?? false
            if !snap.sleepMode && ((px["sleep_mode_flag"] as? Bool) ?? false) {
                snap.sleepMode = true
            }
        }
    }

    func probeDeskPresenceSync() -> DeskPresenceSnapshot {
        let p = NSHomeDirectory() + "/.local/state/desk-presence/status.json"
        var snap = DeskPresenceSnapshot()
        if let data = FileManager.default.contents(atPath: p),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            Self.applyDeskPresenceDict(obj, into: &snap, checkTimestampAge: true)
        }
        if !snap.running, let url = URL(string: "\(deskPresenceAPIBase)/api/v1/status") {
            let req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 0.45)
            var parsed: [String: Any]? = nil
            let sem = DispatchSemaphore(value: 0)
            let task = httpSession.dataTask(with: req) { data, resp, _ in
                if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                   let data = data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                    parsed = obj
                }
                sem.signal()
            }
            task.resume()
            if sem.wait(timeout: .now() + 0.5) == .timedOut { task.cancel() }
            if let obj = parsed {
                snap.running = true
                Self.applyDeskPresenceDict(obj, into: &snap, checkTimestampAge: false)
            }
        }
        return snap
    }

    func syncDeskPresenceState() {
        probeQueue.async { [weak self] in
            guard let self = self else { return }
            let snap = self.probeDeskPresenceSync()
            DispatchQueue.main.async {
                self.deskPresence = snap
            }
        }
    }

    func setDeskPresenceEnabledSync(_ enable: Bool) -> (DeskPresenceSnapshot, String) {
        let flag = enable ? "--resume" : "--pause"
        var applied = false

        if FileManager.default.isExecutableFile(atPath: deskPresenceBinPath) {
            let (rc, _, _) = runProcess(deskPresenceBinPath, arguments: [flag], timeoutSec: 3.0)
            applied = (rc == 0)
            usleep(250_000)
        } else {
            let cfgPath = NSHomeDirectory() + "/.config/desk-presence/config.json"
            if let data = FileManager.default.contents(atPath: cfgPath),
               var obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                let key = obj.keys.contains("enabled") ? "enabled" : "Enabled"
                obj[key] = enable
                if let outData = try? JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted]) {
                    try? outData.write(to: URL(fileURLWithPath: cfgPath), options: .atomic)
                    applied = true
                    usleep(1_100_000)
                }
            }
        }

        let snap = probeDeskPresenceSync()
        if !applied && !snap.running {
            return (snap, "DeskPresence not installed or daemon offline.")
        }
        return (snap, enable ? "DeskPresence resumed" : "DeskPresence paused (no auto-lock/wake)")
    }

    func toggleDeskPresencePause() {
        let targetEnable = !deskPresence.enabled
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (snap, msg) = self.setDeskPresenceEnabledSync(targetEnable)
            DispatchQueue.main.async {
                self.deskPresence = snap
                self.lastBanner = msg
            }
        }
    }

    func setDeskPresenceSleepModeSync(_ active: Bool) -> (DeskPresenceSnapshot, String) {
        var appliedLocal = false
        if let url = URL(string: "\(deskPresenceAPIBase)/api/v1/sleep-mode") {
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try? JSONSerialization.data(withJSONObject: ["action": active ? "enable" : "disable"])
            let sem = DispatchSemaphore(value: 0)
            let task = httpSession.dataTask(with: req) { _, resp, _ in
                if let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) {
                    appliedLocal = true
                }
                sem.signal()
            }
            task.resume()
            if sem.wait(timeout: .now() + 1.8) == .timedOut { task.cancel() }
        }

        if !appliedLocal && FileManager.default.isExecutableFile(atPath: deskPresenceBinPath) {
            let (rc, _, _) = runProcess(deskPresenceBinPath, arguments: [active ? "--sleep-on" : "--sleep-off"], timeoutSec: 3.0)
            appliedLocal = (rc == 0)
        }

        let appliedPhone = tryTaskerPost(path: "/sleep/set", payload: ["active": active])
        if appliedLocal || appliedPhone {
            usleep(250_000)
        }

        var snap = probeDeskPresenceSync()
        if appliedLocal || appliedPhone {
            snap.sleepMode = active
        }
        if !appliedLocal && !appliedPhone && !snap.running {
            return (snap, "DeskPresence not installed or daemon offline.")
        }
        let msg = active
            ? "Bedtime Sleep Mode ON — displays dark & audio muted"
            : "Bedtime Sleep Mode OFF — desk awake"
        return (snap, msg)
    }

    func toggleDeskPresenceSleepMode() {
        let targetSleep = !deskPresence.sleepMode
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (snap, msg) = self.setDeskPresenceSleepModeSync(targetSleep)
            DispatchQueue.main.async {
                self.deskPresence = snap
                self.lastBanner = msg
            }
        }
    }

    // MARK: - Unified IPC Command Handler (1:1 Parity with Windows PixelWin)

    func handleIpcCommandSync(_ rawCommand: String, onToggle: @escaping () -> Void) -> String {
        let parts = rawCommand.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard let first = parts.first else { return "ok" }
        let json = parts.contains { $0.lowercased() == "--json" }
        let codecOverride = PixelIpcServer.extractCodecArg(parts)
        let cmd = first.trimmingCharacters(in: CharacterSet(charactersIn: "-")).lowercased()

        switch cmd {
        case "toggle":
            DispatchQueue.main.sync { onToggle() }
            return "OK: Pixel popover toggled"

        case "status":
            let group = DispatchGroup()
            var t = PixelTelemetry()
            var b = BeamPixelAudioState()
            var d = DeskPresenceSnapshot()
            var autoUpd = false
            var upd = UpdaterSnapshot()

            group.enter()
            probeQueue.async { t = self.probeTelemetrySync(allowMDNS: true); group.leave() }
            group.enter()
            probeQueue.async { b = self.probeBeamAudioSync(); group.leave() }
            group.enter()
            probeQueue.async { d = self.probeDeskPresenceSync(); group.leave() }
            group.enter()
            probeQueue.async {
                autoUpd = self.isAutoUpdateEnabledSync()
                upd = self.probeUpdaterStateSync()
                group.leave()
            }
            group.wait()

            DispatchQueue.main.async {
                self.applyBeamAudioState(b, notifyMenuBar: false)
                self.deskPresence = d
                self.telemetry = t
                self.onMenuBarNeedsUpdate?()
            }
            return PixelIpcServer.formatStatus(
                telemetry: t,
                activeMirror: currentMirrorMode(),
                trayRunning: true,
                json: json,
                beam: b,
                desk: d,
                videoCodec: currentVideoCodec(),
                mirrorIncludesAudio: currentMirrorIncludesAudio(),
                autoUpdateEnabled: autoUpd,
                updater: upd
            )

        case "notifications":
            let t = probeTelemetrySync(allowMDNS: true)
            DispatchQueue.main.async {
                self.telemetry = t
                self.onMenuBarNeedsUpdate?()
            }
            return PixelIpcServer.formatNotifications(telemetry: t, json: json, unredacted: currentConfig().unredactedNotifications)

        case "reconnect":
            let serial = resolveOrReconnectADB(allowMDNS: true)
            refreshAll(autoConnect: false)
            if let s = serial {
                return "Connected: \(s) (\(classifyTransport(s)))"
            }
            return "ERROR: Pixel not found."

        case "beam-audio":
            let (st, msg) = toggleBeamAudioSync()
            DispatchQueue.main.async {
                self.applyBeamAudioState(st, notifyMenuBar: true)
                self.lastBanner = msg
            }
            return st.reachable ? "OK: \(msg)" : "ERROR: \(msg)"

        case "warp":
            let msg = jumpCursorToPixelSync()
            showBanner(msg)
            return msg.localizedCaseInsensitiveContains("live on Pixel") ? "OK: \(msg)" : "ERROR: \(msg)"

        case "wake":
            let (ok, msg) = sendKeyEventSync(224, label: "Pixel woken up")
            showBanner(msg)
            refreshAll(autoConnect: false)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "sleep":
            let (ok, msg) = sendKeyEventSync(223, label: "Pixel put to sleep")
            showBanner(msg)
            refreshAll(autoConnect: false)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "lock":
            let (ok, msg) = sendKeyEventSync(223, label: "Pixel locked & screen off")
            showBanner(msg)
            refreshAll(autoConnect: false)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "desk-presence":
            let cur = probeDeskPresenceSync()
            let sub = parts.count > 1 ? parts[1].lowercased() : "toggle"
            if sub == "sleep" || sub == "sleep-toggle" || sub == "sleep-on" || sub == "sleep-off" {
                let targetSleep: Bool
                switch sub {
                case "sleep-on": targetSleep = true
                case "sleep-off": targetSleep = false
                default: targetSleep = !cur.sleepMode
                }
                let (sSnap, sMsg) = setDeskPresenceSleepModeSync(targetSleep)
                DispatchQueue.main.async {
                    self.deskPresence = sSnap
                    self.lastBanner = sMsg
                }
                return "OK: \(sMsg)"
            }
            let targetEnable: Bool
            switch sub {
            case "pause", "off": targetEnable = false
            case "resume", "on": targetEnable = true
            default: targetEnable = !cur.enabled
            }
            let (snap, msg) = setDeskPresenceEnabledSync(targetEnable)
            DispatchQueue.main.async {
                self.deskPresence = snap
                self.lastBanner = msg
            }
            return "OK: \(msg)"

        case "update":
            let checkOnly = parts.contains { let l = $0.lowercased(); return l == "--check" || l == "--check-only" }
            let (ok, msg) = checkAndTriggerUpdateSync(checkOnly: checkOnly, runInline: false)
            showBanner(msg)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "mirror":
            let sub = (parts.count > 1 && !parts[1].hasPrefix("--")) ? parts[1].lowercased() : "off"
            let mode: MirrorMode
            switch sub {
            case "on", "screenon": mode = .screenOn
            case "flex", "flexdisplay": mode = .flexDisplay
            case "cam", "webcam", "camera": mode = .webcam
            default: mode = .screenOff
            }
            let (ok, msg) = startMirrorSync(mode: mode, codecOverride: codecOverride)
            showBanner(msg)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "flex":
            let (ok, msg) = startMirrorSync(mode: .flexDisplay, codecOverride: codecOverride)
            showBanner(msg)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "webcam":
            let (ok, msg) = startMirrorSync(mode: .webcam)
            showBanner(msg)
            return ok ? "OK: \(msg)" : "ERROR: \(msg)"

        case "stop":
            let (_, msg) = stopMirrorSync(killExternal: true)
            showBanner(msg)
            return "OK: \(msg)"

        default:
            return "ERROR: Unknown command: \(cmd)"
        }
    }

    // MARK: - Auto-Update Integration (macos/update.sh & us.thisness.pixel-updater)

    static var updaterLaunchAgentPath: String {
        NSHomeDirectory() + "/Library/LaunchAgents/us.thisness.pixel-updater.plist"
    }

    static var updaterStatePath: String {
        NSHomeDirectory() + "/.local/state/pixel-updater/state.json"
    }

    func isAutoUpdateEnabledSync() -> Bool {
        FileManager.default.fileExists(atPath: Self.updaterLaunchAgentPath)
    }

    func resolveUpdateScriptPath() -> String? {
        let fm = FileManager.default
        let home = NSHomeDirectory()

        var candidates: [String] = [
            home + "/Projects/pixel/macos/update.sh",
            home + "/Projects/Pixel/macos/update.sh",
            home + "/Developer/Pixel/macos/update.sh"
        ]

        // Follow legacy ~/Developer/PixelApp symlink -> ../update.sh if present
        let legacyLink = home + "/Developer/PixelApp"
        if let resolved = try? fm.destinationOfSymbolicLink(atPath: legacyLink) {
            let absPath = resolved.hasPrefix("/") ? resolved : (home + "/Developer/" + resolved)
            let parent = (absPath as NSString).deletingLastPathComponent
            candidates.append(parent + "/update.sh")
        }

        // Fall back to the script recorded in an already-installed updater LaunchAgent plist
        if let data = fm.contents(atPath: Self.updaterLaunchAgentPath),
           let plist = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any],
           let progArgs = plist["ProgramArguments"] as? [String],
           progArgs.count >= 2 {
            candidates.append(progArgs[1])
        }

        for path in candidates {
            if fm.fileExists(atPath: path) {
                return path
            }
        }
        return nil
    }

    func probeUpdaterStateSync() -> UpdaterSnapshot {
        var snap = UpdaterSnapshot()
        guard let data = FileManager.default.contents(atPath: Self.updaterStatePath),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return snap
        }
        snap.status = (obj["status"] as? String) ?? "unknown"
        snap.currentSha = (obj["current_sha"] as? String) ?? ""
        snap.remoteSha = (obj["remote_sha"] as? String) ?? ""
        snap.pendingRestart = (obj["pending_restart"] as? Bool) ?? false
        snap.lastError = (obj["last_error"] as? String) ?? ""
        snap.lastCheckedUtc = (obj["last_checked_utc"] as? String) ?? ""
        snap.lastUpdatedUtc = (obj["last_updated_utc"] as? String) ?? ""
        return snap
    }

    func checkAndTriggerUpdateSync(checkOnly: Bool = false, runInline: Bool = false) -> (Bool, String) {
        guard let script = resolveUpdateScriptPath() else {
            return (false, "Updater script not found (expected macos/update.sh).")
        }

        if runInline {
            var args = [script]
            if checkOnly { args.append("--check") }
            let (rc, out, err) = runProcess("/bin/bash", arguments: args, timeoutSec: 120.0)
            let detail = !out.isEmpty ? out : err
            if detail.isEmpty {
                return (rc == 0, rc == 0 ? "Update complete." : "Update failed (exit \(rc)).")
            }
            return (rc == 0, detail)
        }

        // Fast ~120ms pre-check first; only spawn detached updater if an update/restart/retry is needed
        let (checkRc, checkOut, checkErr) = runProcess("/bin/bash", arguments: [script, "--check"], timeoutSec: 8.0)
        if checkRc != 0 {
            let err = !checkErr.isEmpty ? checkErr : checkOut
            return (false, err.isEmpty ? "Update check failed (offline?)." : "Update check failed: \(err)")
        }

        let line = checkOut
            .split(separator: "\n")
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .last(where: { !$0.isEmpty }) ?? ""

        if line.uppercased().hasPrefix("UP_TO_DATE") {
            let sha = line.count > 11 ? String(line.dropFirst(11)).trimmingCharacters(in: .whitespaces) : ""
            return (true, sha.isEmpty ? "Pixel.app is up to date." : "Pixel.app is up to date (\(sha)).")
        }

        if checkOnly {
            return (true, line)
        }

        // Prefer running inside the isolated us.thisness.pixel-updater LaunchAgent job when installed
        let isBuildFailed = line.uppercased().hasPrefix("BUILD_FAILED")
        if !isBuildFailed && isAutoUpdateEnabledSync() {
            let (kRc, _, _) = runProcess("/bin/launchctl", arguments: ["kickstart", "gui/\(getuid())/us.thisness.pixel-updater"], timeoutSec: 4.0)
            if kRc == 0 {
                return (true, "Updating Pixel.app in background (\(line))…")
            }
        }

        // Fallback: launch update.sh detached via nohup so reloading Pixel.app does not kill the updater or hang IPC
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/bin/bash")
        if isBuildFailed {
            proc.arguments = ["-c", "nohup /bin/bash \"$1\" --force >/dev/null 2>&1 </dev/null &", "_", script]
        } else {
            proc.arguments = ["-c", "nohup /bin/bash \"$1\" >/dev/null 2>&1 </dev/null &", "_", script]
        }
        proc.standardInput = FileHandle.nullDevice
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        do {
            try proc.run()
            proc.waitUntilExit()
            return (true, "Updating Pixel.app in background (\(line))…")
        } catch {
            return (false, "Failed to launch updater: \(error.localizedDescription)")
        }
    }

    func checkForUpdates() {
        DispatchQueue.main.async { self.busyMessage = "Checking for updates…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let (_, msg) = self.checkAndTriggerUpdateSync(checkOnly: false, runInline: false)
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
        }
    }

    private static func xmlEscape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
         .replacingOccurrences(of: "<", with: "&lt;")
         .replacingOccurrences(of: ">", with: "&gt;")
         .replacingOccurrences(of: "\"", with: "&quot;")
         .replacingOccurrences(of: "'", with: "&apos;")
    }

    private func applyAutoUpdate(_ on: Bool) {
        let path = Self.updaterLaunchAgentPath
        let uid = getuid()
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            if on {
                guard let script = self.resolveUpdateScriptPath() else {
                    DispatchQueue.main.async {
                        self.suppressAutoUpdateApply = true
                        self.autoUpdateEnabled = false
                        self.suppressAutoUpdateApply = false
                        self.lastBanner = "Updater script not found (run macos/install-autoupdate.sh)."
                    }
                    return
                }
                let dir = (path as NSString).deletingLastPathComponent
                let stateDir = NSHomeDirectory() + "/.local/state/pixel-updater"
                try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
                try? FileManager.default.createDirectory(atPath: stateDir, withIntermediateDirectories: true)
                let escapedScript = Self.xmlEscape(script)
                let escapedStateDir = Self.xmlEscape(stateDir)
                let plist = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                    <key>Label</key>
                    <string>us.thisness.pixel-updater</string>
                    <key>ProgramArguments</key>
                    <array>
                        <string>/bin/bash</string>
                        <string>\(escapedScript)</string>
                    </array>
                    <key>RunAtLoad</key>
                    <true/>
                    <key>StartInterval</key>
                    <integer>300</integer>
                    <key>ProcessType</key>
                    <string>Background</string>
                    <key>Nice</key>
                    <integer>10</integer>
                    <key>StandardOutPath</key>
                    <string>\(escapedStateDir)/launchd.out.log</string>
                    <key>StandardErrorPath</key>
                    <string>\(escapedStateDir)/launchd.err.log</string>
                </dict>
                </plist>
                """
                try? plist.write(toFile: path, atomically: true, encoding: .utf8)
                _ = self.runProcess("/bin/launchctl", arguments: ["bootout", "gui/\(uid)", path], timeoutSec: 4.0)
                _ = self.runProcess("/bin/launchctl", arguments: ["bootstrap", "gui/\(uid)", path], timeoutSec: 4.0)
            } else {
                _ = self.runProcess("/bin/launchctl", arguments: ["bootout", "gui/\(uid)", path], timeoutSec: 4.0)
                try? FileManager.default.removeItem(atPath: path)
            }
        }
    }

    // MARK: - Start at Login LaunchAgent

    static var launchAgentPath: String {
        NSHomeDirectory() + "/Library/LaunchAgents/us.thisness.pixelapp.plist"
    }

    private func applyStartAtLogin(_ on: Bool) {
        let path = Self.launchAgentPath
        if on {
            let dir = (path as NSString).deletingLastPathComponent
            try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
            let plist = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>Label</key>
                <string>us.thisness.pixelapp</string>
                <key>ProgramArguments</key>
                <array>
                    <string>/Applications/Pixel.app/Contents/MacOS/Pixel</string>
                </array>
                <key>RunAtLoad</key>
                <true/>
                <key>AbandonProcessGroup</key>
                <true/>
            </dict>
            </plist>
            """
            try? plist.write(toFile: path, atomically: true, encoding: .utf8)
        } else {
            try? FileManager.default.removeItem(atPath: path)
        }
    }
}
