import Foundation
import AppKit
import Combine
import Darwin
import IOKit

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

    /// The pixel_sessions `session` value for this mode. MCP/REST payloads report active_mirror in this
    /// vocabulary on all three servers, so an agent can pass it straight back to pixel_sessions.
    var sessionName: String {
        switch self {
        case .screenOff: return "screen_off_mirror"
        case .screenOn: return "mirror"
        case .flexDisplay: return "flex_display"
        case .webcam: return "webcam"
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
    /// User-only: Tasker bridge auth, "bearer" (default, legacy) or "hmac" (signed requests; the token never crosses the wire).
    var taskerAuth: String = "bearer"
    /// User-only: also use lan_ip for the Tasker bridge (plain HTTP). Only honoured with taskerAuth "hmac". Off by default.
    var taskerAllowLan: Bool = false
    var portalHttpPort: Int = 8080
    var portalWsPort: Int = 8081
    var termuxSshPort: Int = 8022
    var termuxUser: String = ""
    /// User-only: show unredacted notification text in the menu bar UI and CLI. Off by default.
    var unredactedNotifications: Bool = false
    var warpkmPeers: String = ""
    /// User-only: where the WarpKM peer on the phone listens ("auto", "tailnet", "lan" or "all").
    var warpkmListen: String = "auto"
    /// User-only: expected SHA-256 (hex) of warpkm-android; when set, a different binary is not pushed.
    var warpkmAndroidSHA256: String = ""
    var agentMcpEnabled: Bool = true
    var agentMcpPort: Int = 18434
    var agentRemoteToken: String = ""
    var agentAllowInput: Bool = true
    var agentAllowFileTransfer: Bool = true
    /// User-only: lets pixel_sessions start the phone camera (webcam session). Off by default.
    var agentAllowCamera: Bool = false
    /// User-only: lets agents toggle Wi-Fi/Bluetooth and change the ADB transport (connect_wireless, switch_usb, pin_serial).
    var agentAllowConnectionChanges: Bool = true
    /// User-only: lets pixel_config / pixel_adb_connection change which device is targeted.
    var agentAllowDeviceConfig: Bool = false
    /// User-only: directory pixel_files may read from and write to (default ~/Pixel/Transfers).
    var transferDir: String = ""
    /// User-only: lets pixel_mesh_command set_host / remove_host change mesh_hosts. Off by default.
    var agentAllowMeshConfig: Bool = false
    /// User-only: hand agents unredacted notification text (independent of unredactedNotifications). Off by default.
    var agentUnredactedNotifications: Bool = false
    /// User-only: mask digit codes (one-time codes) in notification text handed to agents. On by default.
    var agentMaskNotificationCodes: Bool = true
    /// User-only: "read_only" (default) lets agents read state only; "full" also allows the tools and
    /// actions that change the phone or the config. Any other value means read_only.
    var agentToolProfile: String = "read_only"
    var meshHosts: [String: String] = [:]
    /// User-only: https origins (scheme://host[:port]) that may receive the mesh bearer token in probe_status.
    var meshTokenOrigins: [String] = []
    /// User-only ("adb_path"): absolute path of adb when it is not found automatically (the ADB environment variable wins).
    var adbPathOverride: String = ""
    /// User-only ("scrcpy_path"): absolute path of scrcpy when it is not found automatically (the SCRCPY environment variable wins).
    var scrcpyPathOverride: String = ""

    var effectiveSerial: String {
        !deviceSerial.isEmpty ? deviceSerial : usbSerial
    }

    /// Guardrail values used when the config file exists but cannot be trusted (unreadable, not
    /// valid JSON, or a value of the wrong type). Never fall back to the permissive defaults.
    static var failClosed: PixelBridgeConfig {
        var cfg = PixelBridgeConfig()
        cfg.agentMcpEnabled = false
        cfg.agentAllowInput = false
        cfg.agentAllowFileTransfer = false
        cfg.agentAllowCamera = false
        cfg.agentAllowConnectionChanges = false
        cfg.agentAllowDeviceConfig = false
        cfg.agentAllowMeshConfig = false
        cfg.unredactedNotifications = false
        cfg.agentUnredactedNotifications = false
        cfg.agentMaskNotificationCodes = true
        cfg.agentToolProfile = "read_only"
        return cfg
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
    @Published var unredactedNotifications: Bool = false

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
    private var _configError: String?
    private var _reportedConfigError: String?
    private let procLock = NSLock()
    private let refreshLock = NSLock()
    private let shutdownLock = NSLock()

    private var _config = PixelBridgeConfig()
    private var cachedSelectedCodec: String = "h264"
    private var cachedMirrorIncludesAudio: Bool = false
    private var _lastActiveSerial: String = ""
    private var mirrorProcess: Process? = nil
    private var cachedActiveMirrorMode: MirrorMode? = nil
    /// One mirror start at a time (menu, IPC and HTTP threads), so a second start cannot spawn a scrcpy while the
    /// first is still launching and leave one of them running untracked.
    private let mirrorStartLock = NSLock()
    /// Bumped by every stopMirrorSync (guarded by procLock); a start that sees it change while launching kills its
    /// own process instead of registering it, so a stop never has to wait for a slow start.
    private var mirrorGeneration: Int = 0
    private var refreshTimer: Timer? = nil
    private var isPopoverVisible: Bool = false
    private var isRefreshing: Bool = false
    private var isShutdown: Bool = false
    private var suppressLoginApply: Bool = false
    private var suppressAutoUpdateApply: Bool = false
    private var beamNotifObserver: NSObjectProtocol? = nil
    private var wakeObserver: NSObjectProtocol? = nil
    private var usbNotifyPort: IONotificationPortRef? = nil
    private var usbIterators: [io_iterator_t] = []
    private var hotplugRefreshPending: Bool = false
    private let publishesTelemetry: Bool

    // Newest telemetry sample from any probe, with the time it was taken. Server threads read this copy
    // under configLock; only the main thread touches the @Published `telemetry`.
    private var _lastTelemetry: PixelTelemetry? = nil
    private var _lastTelemetryAt: Date = .distantPast
    private let telemetryProbeLock = NSLock()

    private static let logLock = NSLock()
    private static let maxLogBytes: UInt64 = 1024 * 1024
    static var logPath: String { NSHomeDirectory() + "/Library/Logs/PixelApp.log" }

    private lazy var httpSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 1.5
        cfg.timeoutIntervalForResource = 2.0
        return URLSession(configuration: cfg)
    }()

    private let binLock = NSLock()
    private var _adbPath: String = ""
    private var _scrcpyPath: String = ""
    private var _versionsForAdb: String? = nil
    private var _versionsForScrcpy: String? = nil
    private var _adbVersion: [Int]? = nil
    private var _scrcpyVersion: [Int]? = nil
    private var _lastDeviceProblem: DeviceProblem? = nil

    /// Absolute path of adb, or "" when it is not installed (see refreshBinaryPaths()).
    var adbPath: String {
        binLock.lock()
        defer { binLock.unlock() }
        return _adbPath
    }

    /// Absolute path of scrcpy, or "" when it is not installed.
    var scrcpyPath: String {
        binLock.lock()
        defer { binLock.unlock() }
        return _scrcpyPath
    }
    private let warpkmCLIPath = NSHomeDirectory() + "/.local/bin/warpkm"
    private var warpkmAndroidBin: String { let p = NSHomeDirectory() + "/Projects/warpkm/dist/warpkm-android"; return FileManager.default.fileExists(atPath: p) ? p : (NSHomeDirectory() + "/.warpkm/warpkm-android") }
    private let deskPresenceBinPath = "/Applications/DeskPresence.app/Contents/MacOS/DeskPresence"
    private let beamAPIBase = "http://127.0.0.1:18420"
    private let meshSshKeyPath = NSHomeDirectory() + "/.ssh/id_ed25519_mesh"

    init(startBackgroundProbes: Bool = true) {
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
        self.publishesTelemetry = startBackgroundProbes
        loadConfig()
        refreshBinaryPaths()

        guard startBackgroundProbes else { return }

        // Instant zero-poll sync whenever Beam.app toggles/updates Pixel native audio mixer
        beamNotifObserver = DistributedNotificationCenter.default().addObserver(
            forName: NSNotification.Name("us.thisness.beam.pixelAudioChanged"),
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.syncBeamAudioState()
        }

        // The menu bar icon must not keep showing the state from before sleep or before the phone was
        // plugged in or pulled: re-probe on wake and on USB attach/detach (debounced, no polling).
        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.scheduleHotplugRefresh(delay: 3.0)
        }
        startUsbHotplugObserver()

        // One lightweight parallel probe on startup; no periodic background polling while popover is closed
        refreshAll(autoConnect: true)
        runStartupPreflight()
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
        if let obs = beamNotifObserver {
            DistributedNotificationCenter.default().removeObserver(obs)
            beamNotifObserver = nil
        }
        if let obs = wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(obs)
            wakeObserver = nil
        }
        stopUsbHotplugObserver()
        _ = stopMirrorSync(killExternal: false)
        httpSession.invalidateAndCancel()
        taskerSession.invalidateAndCancel()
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
                        } else if (updSnap.status == "failed" || updSnap.status == "dirty_skipped" || updSnap.status == "branch_skipped") && !updSnap.lastError.isEmpty {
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

    /// Why the config file was rejected by the most recent loadConfig() (nil when it is fine).
    /// While set, currentConfig() holds fail-closed values and the agent API is disabled.
    func currentConfigError() -> String? {
        configLock.lock()
        defer { configLock.unlock() }
        return _configError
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

    private static let tightenLock = NSLock()
    private static var tightenReported = Set<String>()

    /// Config, secrets and token files hold bearer tokens: make a group/world-readable one owner-only
    /// (0600). Links and other users' files are left alone. Same rule as tighten_secret_file in
    /// mcp/pixel_mcp.py.
    static func tightenSecretFile(_ path: String) {
        let fm = FileManager.default
        // attributesOfItem does not follow a final symlink, so a link is seen as a link and skipped.
        guard let attrs = try? fm.attributesOfItem(atPath: path),
              (attrs[.type] as? FileAttributeType) == .typeRegular,
              (attrs[.ownerAccountID] as? NSNumber)?.uint32Value == getuid(),
              let perms = (attrs[.posixPermissions] as? NSNumber)?.intValue,
              perms & 0o077 != 0 else { return }
        guard (try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: path)) != nil else { return }
        tightenLock.lock()
        let first = tightenReported.insert(path).inserted
        tightenLock.unlock()
        if first { log("[config] \(path) was readable by other accounts; set it to owner-only (0600)") }
    }

    static func resolvePrimaryConfigPath() -> String {
        if let envOverride = ProcessInfo.processInfo.environment["PIXEL_CONFIG_PATH"],
           !envOverride.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return envOverride.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return NSHomeDirectory() + "/.config/pixel/config.json"
    }

    /// The one file the config is read from: the primary config when it exists, else the legacy
    /// ~/.config/pixel-bridge/config.json (never with PIXEL_CONFIG_PATH). The files are not merged.
    /// Writes start from this file too, so the first write migrates a legacy config to the primary
    /// path. Same rule as config_source_path (mcp/pixel_mcp.py) and ResolveConfigSourcePath (C#).
    static func resolveConfigSourcePath() -> String {
        let primaryPath = resolvePrimaryConfigPath()
        let legacyPath = NSHomeDirectory() + "/.config/pixel-bridge/config.json"
        let hasEnvOverride = !(ProcessInfo.processInfo.environment["PIXEL_CONFIG_PATH"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let fm = FileManager.default
        if fm.fileExists(atPath: primaryPath) || hasEnvOverride { return primaryPath }
        return fm.fileExists(atPath: legacyPath) ? legacyPath : primaryPath
    }

    func loadConfig() {
        let fm = FileManager.default
        let cfgPath = Self.resolveConfigSourcePath()

        var cfg = PixelBridgeConfig()
        var configError: String? = nil
        var parsedObj: [String: Any]? = nil
        if fm.fileExists(atPath: cfgPath) {
            Self.tightenSecretFile(cfgPath)
            // A file that exists but is unreadable, not a JSON object, or holds a known key with the
            // wrong JSON type is not trusted at all.
            if let data = fm.contents(atPath: cfgPath),
               let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                if let typeError = PixelValidation.configTypeError(obj) {
                    configError = "\(cfgPath): \(typeError)"
                } else {
                    parsedObj = obj
                }
            } else {
                configError = "\(cfgPath): not readable as a JSON object"
            }
        }
        if configError != nil {
            // Fail closed: everything agent-facing is off until the user fixes the file.
            cfg = PixelBridgeConfig.failClosed
        }
        if let obj = parsedObj {
            if let s = obj["device_serial"] as? String { cfg.deviceSerial = s }
            if let s = obj["usb_serial"] as? String { cfg.usbSerial = s }
            if let ts = obj["tailscale_ip"] as? String { cfg.tailscaleIP = Self.sanitizeConfigString("tailscale_ip", ts) }
            if let lan = obj["lan_ip"] as? String { cfg.lanIP = Self.sanitizeConfigString("lan_ip", lan) }
            if let dns = obj["tailscale_dns"] as? String { cfg.tailscaleDNS = Self.sanitizeConfigString("tailscale_dns", dns) }
            if let ap = obj["adb_port"] as? Int, ap > 0 { cfg.adbPort = ap }
            if let tp = obj["tasker_port"] as? Int, tp > 0 { cfg.taskerPort = tp }
            if let ta = obj["tasker_auth"] as? String { cfg.taskerAuth = ta }
            if let tl = obj["tasker_allow_lan"] as? Bool { cfg.taskerAllowLan = tl }
            if let ph = obj["portal_http_port"] as? Int, ph > 0 { cfg.portalHttpPort = ph }
            if let pw = obj["portal_ws_port"] as? Int, pw > 0 { cfg.portalWsPort = pw }
            if let sp = obj["termux_ssh_port"] as? Int, sp > 0 { cfg.termuxSshPort = sp }
            if let tu = obj["termux_user"] as? String { cfg.termuxUser = Self.sanitizeConfigString("termux_user", tu) }
            if let unred = obj["unredacted_notifications"] as? Bool { cfg.unredactedNotifications = unred }
            if let wp = obj["warpkm_peers"] as? String { cfg.warpkmPeers = wp }
            if let wl = obj["warpkm_listen"] as? String { cfg.warpkmListen = wl }
            if let wh = obj["warpkm_android_sha256"] as? String { cfg.warpkmAndroidSHA256 = wh }
            if let en = obj["agent_mcp_enabled"] as? Bool { cfg.agentMcpEnabled = en }
            if let mp = obj["agent_mcp_port"] as? Int, mp >= 1024 && mp <= 65535 { cfg.agentMcpPort = mp }
            if let tok = obj["agent_remote_token"] as? String { cfg.agentRemoteToken = tok }
            if let ai = obj["agent_allow_input"] as? Bool { cfg.agentAllowInput = ai }
            if let af = obj["agent_allow_file_transfer"] as? Bool { cfg.agentAllowFileTransfer = af }
            if let ac = obj["agent_allow_camera"] as? Bool { cfg.agentAllowCamera = ac }
            if let acc = obj["agent_allow_connection_changes"] as? Bool { cfg.agentAllowConnectionChanges = acc }
            if let ad = obj["agent_allow_device_config"] as? Bool { cfg.agentAllowDeviceConfig = ad }
            if let td = obj["transfer_dir"] as? String { cfg.transferDir = td }
            if let mh = obj["mesh_hosts"] as? [String: Any] {
                var clean: [String: String] = [:]
                for (k, v) in mh {
                    if let s = v as? String, !s.isEmpty { clean[k.lowercased()] = s }
                }
                cfg.meshHosts = clean
            }
            if let am = obj["agent_allow_mesh_config"] as? Bool { cfg.agentAllowMeshConfig = am }
            if let aun = obj["agent_unredacted_notifications"] as? Bool { cfg.agentUnredactedNotifications = aun }
            if let amc = obj["agent_mask_notification_codes"] as? Bool { cfg.agentMaskNotificationCodes = amc }
            if let atp = obj["agent_tool_profile"] as? String { cfg.agentToolProfile = atp }
            if let mto = obj["mesh_token_origins"] as? [String] { cfg.meshTokenOrigins = mto }
            if let ap = obj["adb_path"] as? String { cfg.adbPathOverride = ap }
            if let sp = obj["scrcpy_path"] as? String { cfg.scrcpyPathOverride = sp }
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
        _configError = configError
        // Called on every request: report a given problem once, not on every load.
        let errorChanged = (configError != _reportedConfigError)
        _reportedConfigError = configError
        configLock.unlock()

        if errorChanged {
            if let configError {
                Self.log("[config] INVALID CONFIG FILE, agent API disabled until fixed: \(configError)")
                showBanner("Config file is invalid: agent API disabled until it is fixed (see log)")
            } else {
                Self.log("[config] config file is valid again")
            }
        }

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
            Self.tightenSecretFile(secPath)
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

    /// Host and user values end up in ssh/adb argument lists and URLs. A value that fails the
    /// shared validator (for example one that looks like a command-line option) is dropped on load.
    private static func sanitizeConfigString(_ key: String, _ value: String) -> String {
        let v = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if PixelValidation.isValidConfigString(key, v) { return v }
        log("[config] ignoring invalid \(key) (must be an IP address or hostname; termux_user must be a plain login name)")
        return ""
    }

    // MARK: - Dependency Preflight (adb / scrcpy paths, versions, device states)

    /// Re-resolves adb and scrcpy (ADB / SCRCPY env, "adb_path" / "scrcpy_path", Homebrew, MacPorts,
    /// ~/.local/bin, Android SDK, PATH). Runs at launch and on every reconnect, so installing a tool
    /// while the app runs is picked up without a restart. Cached versions are dropped when a path changes.
    func refreshBinaryPaths() {
        let cfg = currentConfig()
        let adb = PixelPreflight.resolveBinary("adb", configured: cfg.adbPathOverride) ?? ""
        let scrcpy = PixelPreflight.resolveBinary("scrcpy", configured: cfg.scrcpyPathOverride) ?? ""
        binLock.lock()
        let changed = adb != _adbPath || scrcpy != _scrcpyPath
        _adbPath = adb
        _scrcpyPath = scrcpy
        binLock.unlock()
        if changed {
            Self.log("[preflight] adb=\(adb.isEmpty ? "(not found)" : adb) scrcpy=\(scrcpy.isEmpty ? "(not found)" : scrcpy)")
        }
    }

    /// adb / scrcpy paths and versions. Versions are probed once per binary path and cached.
    func toolVersionsSync(refresh: Bool = false) -> ToolVersions {
        binLock.lock()
        let adb = _adbPath
        let scrcpy = _scrcpyPath
        let needAdb = refresh || _versionsForAdb != adb
        let needScrcpy = refresh || _versionsForScrcpy != scrcpy
        binLock.unlock()

        if needAdb {
            var text = ""
            if !adb.isEmpty {
                let (_, o, e) = runProcess(adb, arguments: ["version"], timeoutSec: 4.0)
                text = o + "\n" + e
            }
            let parsed = PixelPreflight.parseAdbVersion(text)
            binLock.lock()
            _versionsForAdb = adb
            _adbVersion = parsed
            binLock.unlock()
        }
        if needScrcpy {
            var text = ""
            if !scrcpy.isEmpty {
                let (_, o, e) = runProcess(scrcpy, arguments: ["--version"], timeoutSec: 5.0)
                text = o + "\n" + e
            }
            let parsed = PixelPreflight.parseScrcpyVersion(text)
            binLock.lock()
            _versionsForScrcpy = scrcpy
            _scrcpyVersion = parsed
            binLock.unlock()
        }

        binLock.lock()
        defer { binLock.unlock() }
        return ToolVersions(adbPath: _adbPath, adbVersion: _adbVersion, scrcpyPath: _scrcpyPath, scrcpyVersion: _scrcpyVersion)
    }

    /// What the last `adb devices` said when no device was usable (adb missing, unauthorized,
    /// no permissions, offline, ...), or nil when a device was online.
    func lastDeviceProblem() -> DeviceProblem? {
        binLock.lock()
        defer { binLock.unlock() }
        return _lastDeviceProblem
    }

    private func recordDeviceProblem(exitCode: Int32, stdout: String, stderr: String) {
        let problem = PixelPreflight.diagnoseDevices(adbFound: !adbPath.isEmpty, exitCode: exitCode, stdout: stdout, stderr: stderr)
        binLock.lock()
        _lastDeviceProblem = problem
        binLock.unlock()
    }

    /// A Wireless debugging connect to lan_ip failed with "No route to host" and no device is usable. On macOS 15+
    /// that is what a denied Local Network permission looks like, so say so instead of "Pixel not found".
    private func noteLocalNetworkBlocked() {
        binLock.lock()
        let replace = _lastDeviceProblem == nil || _lastDeviceProblem?.code == "no_device_found"
        if replace { _lastDeviceProblem = PixelPreflight.localNetworkBlocked() }
        binLock.unlock()
        if replace { Self.log("[adb] lan_ip unreachable (No route to host); Local Network permission may be off") }
    }

    /// Banner / CLI text for "no device": the specific reason and next step when known.
    func describeNoDevice() -> String {
        lastDeviceProblem()?.describe ?? "Pixel not found on USB, LAN mDNS, or Tailscale."
    }

    /// The error a mirror start returns instead of launching a missing or too-old scrcpy, or nil.
    func scrcpyLaunchBlockerSync() -> String? {
        if scrcpyPath.isEmpty { refreshBinaryPaths() }
        let v = toolVersionsSync()
        return PixelPreflight.scrcpyLaunchBlocker(found: !v.scrcpyPath.isEmpty, version: v.scrcpyVersion)
    }

    /// Launch preflight: a missing adb, or a missing / too-old scrcpy, gets a banner with the install
    /// command instead of every mode failing later with "Pixel not found" / "Mirror exited immediately".
    private func runStartupPreflight() {
        probeQueue.async { [weak self] in
            guard let self = self else { return }
            let v = self.toolVersionsSync()
            let msg: String? = v.adbPath.isEmpty
                ? PixelPreflight.adbNotFound().describe
                : PixelPreflight.scrcpyLaunchBlocker(found: !v.scrcpyPath.isEmpty, version: v.scrcpyVersion)
            Self.log("[preflight] adb=\(PixelPreflight.formatVersion(v.adbVersion)) scrcpy=\(PixelPreflight.formatVersion(v.scrcpyVersion))" + (msg.map { " problem: \($0)" } ?? ""))
            if let msg = msg {
                DispatchQueue.main.async {
                    if self.lastBanner == nil || self.lastBanner?.isEmpty == true {
                        self.lastBanner = msg
                    }
                }
            }
        }
    }

    /// Runs the doctor checks and copies the report (no serials, IPs or tokens) to the clipboard.
    func copyDiagnosticsReport(context: DoctorContext?) {
        DispatchQueue.main.async { self.busyMessage = "Running diagnostics…" }
        actionQueue.async { [weak self] in
            guard let self = self else { return }
            let report = PixelDoctor.run(model: self, context: context)
            let text = report.toText()
            DispatchQueue.main.async {
                let pb = NSPasteboard.general
                pb.clearContents()
                pb.setString(text, forType: .string)
                self.busyMessage = nil
                self.lastBanner = report.ok
                    ? "Diagnostics copied to the clipboard: no problems (\(report.warnings) warning(s))."
                    : "Diagnostics copied to the clipboard: \(report.failures) problem(s), \(report.warnings) warning(s)."
            }
        }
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
        let pinnedAdb = adbPath
        if !pinnedAdb.isEmpty { env["ADB"] = pinnedAdb }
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
        let adb = adbPath
        if adb.isEmpty { return (-1, "", "adb not found") }
        return runProcess(adb, arguments: arguments, timeoutSec: timeoutSec)
    }

    /// Runs adb with its binary stdout written straight into `output` (no decoding, nothing held in
    /// memory). Returns the exit code and stderr.
    func runAdbToFile(_ arguments: [String], output: FileHandle, timeoutSec: Double = 10.0) -> (Int32, String) {
        let adb = adbPath
        if adb.isEmpty { return (-1, "adb not found") }
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: adb)
        proc.arguments = arguments

        var env = ProcessInfo.processInfo.environment
        env["PATH"] = "/opt/homebrew/bin:/usr/local/bin:\(NSHomeDirectory())/.local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
        env["ADB"] = adb
        proc.environment = env

        let errPipe = Pipe()
        proc.standardOutput = output
        proc.standardError = errPipe
        // adb forwards stdin to the device; never let it read ours (the stdio MCP stream).
        proc.standardInput = FileHandle.nullDevice

        let sem = DispatchSemaphore(value: 0)
        proc.terminationHandler = { _ in sem.signal() }

        do {
            try proc.run()
        } catch {
            return (-1, error.localizedDescription)
        }

        let readGroup = DispatchGroup()
        var errData = Data()
        readGroup.enter()
        DispatchQueue.global(qos: .userInitiated).async {
            errData = errPipe.fileHandleForReading.readDataToEndOfFile()
            readGroup.leave()
        }

        if sem.wait(timeout: .now() + timeoutSec) == .timedOut {
            proc.terminate()
            usleep(100_000)
            if proc.isRunning {
                kill(proc.processIdentifier, SIGKILL)
            }
            _ = readGroup.wait(timeout: .now() + 0.5)
            return (-2, "timed out")
        }

        _ = readGroup.wait(timeout: .now() + 1.0)
        return (proc.terminationStatus, Self.trimTrailingNewlines(String(data: errData, encoding: .utf8) ?? ""))
    }

    private func listAdbDevices() -> (online: [String], staleOfflineTcp: [String]) {
        let (rc, devOut, devErr) = runAdb(["devices"], timeoutSec: 4.0)
        recordDeviceProblem(exitCode: rc, stdout: devOut, stderr: devErr)
        var online: [String] = []
        var staleOfflineTcp: [String] = []
        for line in devOut.split(separator: "\n") {
            guard let entry = PixelPreflight.parseDeviceLine(String(line)) else { continue }
            if entry.state == "device" {
                online.append(entry.serial)
            } else if entry.state == "offline" && PixelValidation.isNetworkSerial(entry.serial) {
                staleOfflineTcp.append(entry.serial)
            }
        }
        return (online, staleOfflineTcp)
    }

    func listAdbDevicesDetailed() -> (devices: [[String: String]], staleOffline: [String], preferred: String?) {
        let cfg = currentConfig()
        let (rc, devOut, devErr) = runAdb(["devices", "-l"], timeoutSec: 4.0)
        recordDeviceProblem(exitCode: rc, stdout: devOut, stderr: devErr)
        var devices: [[String: String]] = []
        var online: [String] = []
        var stale: [String] = []
        for line in devOut.split(separator: "\n") {
            guard let entry = PixelPreflight.parseDeviceLine(String(line)) else { continue }
            let parts = line.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            let serial = entry.serial
            let state = entry.state
            var meta: [String: String] = [:]
            for tok in parts.dropFirst(2) {
                if let col = tok.firstIndex(of: ":") {
                    meta[String(tok[..<col])] = String(tok[tok.index(after: col)...])
                }
            }
            if state == "device" { online.append(serial) }
            else if state == "offline" && PixelValidation.isNetworkSerial(serial) { stale.append(serial) }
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
        if let firstUsb = online.first(where: { !PixelValidation.isNetworkSerial($0) }) {
            return firstUsb
        }
        if !cfg.lanIP.isEmpty, let lan = online.first(where: { $0.hasPrefix("\(cfg.lanIP):") }) {
            return lan
        }
        if !cfg.tailscaleIP.isEmpty, let ts = online.first(where: { $0.hasPrefix("\(cfg.tailscaleIP):") }) {
            return ts
        }
        if !pinned.isEmpty {
            // A pinned phone is never swapped for some other network device.
            return online.first(where: { PixelValidation.mdnsInstanceMatchesPinned($0, pinned) })
        }
        return online.first
    }

    private static func isConfiguredDeviceHost(_ host: String, _ cfg: PixelBridgeConfig) -> Bool {
        let wanted = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if wanted.isEmpty { return false }
        return [cfg.lanIP, cfg.tailscaleIP, cfg.tailscaleDNS].contains { configured in
            let c = configured.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            return !c.isEmpty && c == wanted
        }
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
        if !PixelValidation.isNetworkSerial(serial) {
            return "USB"
        }
        if (!cfg.tailscaleIP.isEmpty && serial.hasPrefix("\(cfg.tailscaleIP):")) || serial.hasPrefix("100.") {
            return "Tailscale"
        }
        return "Wi-Fi LAN"
    }

    /// Resolves active ADB serial (USB priority -> existing wireless -> `adb mdns services` / dns-sd fallback -> static port).
    func resolveOrReconnectADB(allowMDNS: Bool) -> String? {
        // Pick up an adb installed (or removed) since the last look, without a restart.
        let currentAdb = adbPath
        if allowMDNS && (currentAdb.isEmpty || !FileManager.default.isExecutableFile(atPath: currentAdb)) {
            refreshBinaryPaths()
        }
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
            let matchesPixel = PixelValidation.mdnsInstanceMatchesPinned(serviceName, pinned)

            if let colon = endpoint.lastIndex(of: ":"),
               let port = Int(endpoint[endpoint.index(after: colon)...]) {
                // Only connect to an advertised endpoint on a configured device host (the pinned
                // phone's own advertisement first). An unconfigured address is never selected, and
                // connecting to it would hand adb's host authentication to whoever answers there.
                // Other services just lend their port to the configured hosts.
                if Self.isConfiguredDeviceHost(PixelValidation.hostOfEndpoint(endpoint), cfg) {
                    if matchesPixel {
                        if !targets.contains(where: { $0.caseInsensitiveCompare(endpoint) == .orderedSame }) {
                            targets.insert(endpoint, at: 0)
                        }
                    } else {
                        Self.addUnique(&targets, endpoint)
                    }
                }
                if !cfg.lanIP.isEmpty { Self.addUnique(&targets, "\(cfg.lanIP):\(port)") }
                if !cfg.tailscaleIP.isEmpty { Self.addUnique(&targets, "\(cfg.tailscaleIP):\(port)") }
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

        var lanNoRoute = false
        for target in targets {
            let (rc, out, err) = runAdb(["connect", target], timeoutSec: 2.5)
            if rc == 0 && (out.localizedCaseInsensitiveContains("connected to")
                        || out.localizedCaseInsensitiveContains("already connected")) {
                let (updated, _) = listAdbDevices()
                if let found = pickPreferredSerial(updated, config: cfg) {
                    setLastActiveSerial(found)
                    return found
                }
            }
            if !cfg.lanIP.isEmpty && target.hasPrefix(cfg.lanIP + ":") && PixelPreflight.isNoRouteToHost(out + "\n" + err) {
                lanNoRoute = true
            }
        }

        let (finalOnline, _) = listAdbDevices()
        if let finalFound = pickPreferredSerial(finalOnline, config: cfg) {
            setLastActiveSerial(finalFound)
            return finalFound
        }
        if lanNoRoute { noteLocalNetworkBlocked() }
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

            // Missing adb, an unaccepted USB debugging prompt or USB permissions need the user; say so
            // instead of only showing "Offline". An absent phone alone does not raise a banner here.
            let problem = (!newTelemetry.connected && autoConnect) ? self.lastDeviceProblem() : nil

            DispatchQueue.main.async {
                self.applyBeamAudioState(newBeam, notifyMenuBar: false)
                self.deskPresence = newDesk
                self.telemetry = newTelemetry
                if PixelPreflight.isActionable(problem), let p = problem,
                   self.lastBanner == nil || self.lastBanner?.isEmpty == true {
                    self.lastBanner = p.describe
                }
                self.onMenuBarNeedsUpdate?()
            }
        }
    }

    func refreshStatus(autoConnect: Bool = true) {
        refreshAll(autoConnect: autoConnect)
    }

    // MARK: - Telemetry cache shared by the menu bar, IPC and the agent server

    /// Probes the device and records the sample (with its time) as the newest telemetry.
    func probeTelemetrySync(allowMDNS: Bool) -> PixelTelemetry {
        let t = probeTelemetryUncached(allowMDNS: allowMDNS)
        configLock.lock()
        _lastTelemetry = t
        _lastTelemetryAt = Date()
        configLock.unlock()
        return t
    }

    /// The newest recorded sample and when it was taken, or nil before the first probe. Thread-safe.
    func lastTelemetrySample() -> (telemetry: PixelTelemetry, sampledAt: Date)? {
        configLock.lock()
        defer { configLock.unlock() }
        guard let t = _lastTelemetry else { return nil }
        return (t, _lastTelemetryAt)
    }

    /// The recorded sample when it is at most `maxAge` seconds old, otherwise one cheap probe (adb devices,
    /// no mDNS or reconnect) shared by concurrent callers. Used for status reads with refresh=false, so the
    /// agent resources and SSE frames never serve hours-old data and standalone `pixel mcp` (which has no
    /// menu bar refresh) reports the real device state.
    func recentTelemetrySync(maxAge: TimeInterval) -> (telemetry: PixelTelemetry, sampledAt: Date) {
        if let s = lastTelemetrySample(), Date().timeIntervalSince(s.sampledAt) <= maxAge { return s }
        telemetryProbeLock.lock()
        defer { telemetryProbeLock.unlock() }
        if let s = lastTelemetrySample(), Date().timeIntervalSince(s.sampledAt) <= maxAge { return s }
        let t = probeTelemetrySync(allowMDNS: false)
        publishLatestTelemetry()
        return lastTelemetrySample() ?? (t, Date())
    }

    /// A full probe (with reconnect / mDNS discovery) for refresh=true status reads.
    func freshTelemetrySync() -> (telemetry: PixelTelemetry, sampledAt: Date) {
        let t = probeTelemetrySync(allowMDNS: true)
        publishLatestTelemetry()
        return lastTelemetrySample() ?? (t, Date())
    }

    /// Hands the newest sample to the menu bar on the main thread, so the icon follows probes made for agents.
    private func publishLatestTelemetry() {
        guard publishesTelemetry else { return }
        DispatchQueue.main.async { [weak self] in
            guard let self = self, let s = self.lastTelemetrySample(), s.telemetry != self.telemetry else { return }
            self.telemetry = s.telemetry
            self.onMenuBarNeedsUpdate?()
        }
    }

    /// Coalesces bursts of wake / USB events into one refresh after `delay` seconds (main thread only).
    private func scheduleHotplugRefresh(delay: TimeInterval) {
        guard !hotplugRefreshPending else { return }
        hotplugRefreshPending = true
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self = self else { return }
            self.hotplugRefreshPending = false
            self.refreshAll(autoConnect: true)
        }
    }

    /// IOKit notifications for any USB device being attached or removed. The callbacks only schedule a
    /// refresh; whether the device was the phone is decided by the normal adb probe.
    private func startUsbHotplugObserver() {
        guard usbNotifyPort == nil, let port = IONotificationPortCreate(kIOMainPortDefault) else { return }
        IONotificationPortSetDispatchQueue(port, DispatchQueue.main)
        usbNotifyPort = port
        let refcon = Unmanaged.passUnretained(self).toOpaque()
        let callback: IOServiceMatchingCallback = { refcon, iterator in
            // Drain the iterator to re-arm the notification.
            var obj = IOIteratorNext(iterator)
            while obj != 0 {
                IOObjectRelease(obj)
                obj = IOIteratorNext(iterator)
            }
            guard let refcon = refcon else { return }
            Unmanaged<PixelModel>.fromOpaque(refcon).takeUnretainedValue().scheduleHotplugRefresh(delay: 2.0)
        }
        for kind in [kIOFirstMatchNotification, kIOTerminatedNotification] {
            var iterator: io_iterator_t = 0
            let kr = IOServiceAddMatchingNotification(port, kind, IOServiceMatching("IOUSBHostDevice"), callback, refcon, &iterator)
            guard kr == KERN_SUCCESS else { continue }
            // Arm the notification without treating the devices already present as new.
            var obj = IOIteratorNext(iterator)
            while obj != 0 {
                IOObjectRelease(obj)
                obj = IOIteratorNext(iterator)
            }
            usbIterators.append(iterator)
        }
    }

    private func stopUsbHotplugObserver() {
        for it in usbIterators { IOObjectRelease(it) }
        usbIterators.removeAll()
        if let port = usbNotifyPort {
            IONotificationPortDestroy(port)
            usbNotifyPort = nil
        }
    }

    private func probeTelemetryUncached(allowMDNS: Bool) -> PixelTelemetry {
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
        mirrorStartLock.lock()
        defer { mirrorStartLock.unlock() }
        return startMirrorSyncCore(
            mode: mode,
            codecOverride: codecOverride,
            bitrateOverride: bitrateOverride,
            resolutionOverride: resolutionOverride,
            maxFpsOverride: maxFpsOverride,
            includeAudioOverride: includeAudioOverride
        )
    }

    private func startMirrorSyncCore(
        mode: MirrorMode,
        codecOverride: String?,
        bitrateOverride: String?,
        resolutionOverride: String?,
        maxFpsOverride: Int?,
        includeAudioOverride: Bool?
    ) -> (Bool, String) {
        _ = stopMirrorSync(killExternal: false)
        procLock.lock()
        let generation = mirrorGeneration
        procLock.unlock()
        // A missing or too-old scrcpy fails every mode with only "Mirror exited immediately", so check first.
        if let blocker = scrcpyLaunchBlockerSync() {
            Self.log("[scrcpy] \(blocker)")
            return (false, blocker)
        }
        guard let serial = resolveOrReconnectADB(allowMDNS: true) else {
            return (false, lastDeviceProblem()?.describe ?? "Pixel unreachable — check USB, LAN Wi-Fi, or Tailscale Wireless Debugging.")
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
        let superseded = mirrorGeneration != generation
        if !alreadyExited && !superseded {
            mirrorProcess = proc
            cachedActiveMirrorMode = mode
        }
        procLock.unlock()

        if superseded {
            if proc.isRunning {
                proc.terminate()
                for _ in 0..<8 {
                    if !proc.isRunning { break }
                    usleep(50_000)
                }
                if proc.isRunning { kill(pid, SIGKILL) }
            }
            let msg = "Mirror start cancelled: a stop was requested while it was starting."
            Self.log("[scrcpy] \(msg)")
            return (false, msg)
        }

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
        mirrorGeneration += 1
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

        // No tracked process (e.g. started before an app restart): stop only scrcpy windows this app opens, never
        // another device's or another tool's scrcpy session.
        if killExternal && !stoppedAny {
            stoppedAny = stopExternalPixelMirrors()
        }

        DispatchQueue.main.async {
            self.activeMirrorMode = nil
            self.onMenuBarNeedsUpdate?()
        }
        return (stoppedAny, stoppedAny ? "Stopped scrcpy mirror window." : "No active mirror window.")
    }

    /// The --window-title values startMirrorSync passes to scrcpy.
    static let pixelMirrorWindowTitles = ["Pixel Mirror", "Pixel Flex Display", "Pixel Camera"]

    /// True when a scrcpy command line carries one of this app's window titles as a whole argument.
    static func isPixelMirrorCommandLine(_ commandLine: String) -> Bool {
        for title in pixelMirrorWindowTitles {
            let token = "--window-title=" + title
            if commandLine.hasSuffix(token) || commandLine.contains(token + " ") { return true }
        }
        return false
    }

    /// SIGTERMs the scrcpy processes whose command line has one of this app's window titles.
    private func stopExternalPixelMirrors() -> Bool {
        let (rc, out, _) = runProcess("/usr/bin/pgrep", arguments: ["-x", "scrcpy"], timeoutSec: 2.0)
        guard rc == 0 else { return false }
        let pids = out.split(whereSeparator: { $0 == "\n" || $0 == " " }).compactMap { Int32($0) }.filter { $0 > 0 }
        guard !pids.isEmpty else { return false }
        let (psRc, psOut, _) = runProcess(
            "/bin/ps",
            arguments: ["-ww", "-o", "pid=,command=", "-p", pids.map { String($0) }.joined(separator: ",")],
            timeoutSec: 2.0
        )
        guard psRc == 0 else { return false }
        var stopped = false
        for line in psOut.split(separator: "\n") {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard let space = trimmed.firstIndex(of: " "), let pid = Int32(trimmed[..<space]), pids.contains(pid) else { continue }
            let command = String(trimmed[space...]).trimmingCharacters(in: .whitespaces)
            if Self.isPixelMirrorCommandLine(command) && kill(pid, SIGTERM) == 0 {
                Self.log("[scrcpy] stopped untracked Pixel mirror pid=\(pid)")
                stopped = true
            }
        }
        return stopped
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
        let cfg = currentConfig()
        // Never listen on every interface of the phone unless the user asked for it ("all").
        guard let listenAddr = PixelValidation.warpkmListenAddress(mode: cfg.warpkmListen, tailscaleIP: cfg.tailscaleIP, lanIP: cfg.lanIP) else {
            return (false, "WarpKM peer not started: set tailscale_ip (Tailscale IP) or lan_ip (private IP) in the config file, or \"warpkm_listen\": \"all\"")
        }
        let expectedHash = cfg.warpkmAndroidSHA256.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !expectedHash.isEmpty {
            guard let actual = PixelValidation.sha256Hex(ofFile: warpkmAndroidBin), actual == expectedHash else {
                return (false, "WarpKM peer not pushed: \(warpkmAndroidBin) does not match warpkm_android_sha256")
            }
        }
        let peers = cfg.warpkmPeers
        let safePeers = peers.replacingOccurrences(of: "'", with: "")
        _ = runAdb(["-s", serial, "shell", "pkill -x warpkm-android 2>/dev/null || true"], timeoutSec: 3.0)
        let (pushRc, _, pushErr) = runAdb(["-s", serial, "push", warpkmAndroidBin, "/data/local/tmp/warpkm-android"], timeoutSec: 8.0)
        guard pushRc == 0 else {
            return (false, "WarpKM push failed: \(pushErr)")
        }
        let launchCmd = "chmod 755 /data/local/tmp/warpkm-android && rm -f /data/local/tmp/warpkm-android.log && setsid /data/local/tmp/warpkm-android -listen '\(listenAddr)' -peers '\(safePeers)' -role client -log /data/local/tmp/warpkm-android.log </dev/null >/dev/null 2>&1 &"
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
        let host = (!cfg.tailscaleIP.isEmpty ? cfg.tailscaleIP : cfg.lanIP).trimmingCharacters(in: .whitespacesAndNewlines)
        if host.isEmpty {
            showBanner("No Termux host configured (set tailscale_ip or lan_ip).")
            return
        }
        // ssh is described by an argument vector, never by an interpolated shell string, so config
        // values cannot be interpreted as shell or AppleScript syntax. Host and user also pass the
        // shared validator.
        guard let sshArgs = buildTermuxSshArgs(cfg: cfg, host: host, batchMode: false) else {
            showBanner("Termux SSH not opened: tailscale_ip/lan_ip or termux_user in the config is not a valid host or login name.")
            return
        }
        let user = cfg.termuxUser.trimmingCharacters(in: .whitespacesAndNewlines)
        let target = user.isEmpty ? host : "\(user)@\(host)"
        let sshArgv = ["/usr/bin/ssh"] + sshArgs

        actionQueue.async { [weak self] in
            guard let self = self else { return }
            if FileManager.default.fileExists(atPath: "/Applications/Ghostty.app") {
                // Ghostty runs everything after -e as the command and its arguments (no shell).
                _ = self.runProcess(
                    "/usr/bin/open",
                    arguments: ["-na", "/Applications/Ghostty.app", "--args", "-e"] + sshArgv,
                    timeoutSec: 4.0
                )
            } else {
                // Terminal's `do script` only takes a shell string. The script text below is constant:
                // the ssh argv is handed to `on run` and each element is shell-quoted by AppleScript's
                // `quoted form of`. The first argv element is a path, so osascript parses no options.
                _ = self.runProcess(
                    "/usr/bin/osascript",
                    arguments: [
                        "-e", "on run argv",
                        "-e", "set cmd to \"\"",
                        "-e", "repeat with a in argv",
                        "-e", "set cmd to cmd & quoted form of (a as text) & \" \"",
                        "-e", "end repeat",
                        "-e", "tell application \"Terminal\"",
                        "-e", "do script cmd",
                        "-e", "activate",
                        "-e", "end tell",
                        "-e", "end run"
                    ] + sshArgv,
                    timeoutSec: 4.0
                )
            }
            self.showBanner("Opened Termux SSH (\(target):\(cfg.termuxSshPort))")
        }
    }

    // MARK: - 3-Tier Clipboard Sync (Tasker HTTP -> Termux SSH -> Droidrun Portal)

    /// Hosts for the Tasker HTTP tier: the tailnet IP only, plus lan_ip when the user opted in with
    /// tasker_allow_lan and tasker_auth "hmac" (see PixelValidation.taskerHosts).
    private func taskerHosts() -> [String] {
        let cfg = currentConfig()
        return PixelValidation.taskerHosts(tailscaleIP: cfg.tailscaleIP, lanIP: cfg.lanIP,
                                           allowLan: cfg.taskerAllowLan, authMode: cfg.taskerAuth)
    }

    /// Tasker bridge requests: no proxy, no redirects (MeshNoRedirectDelegate), so auth headers and
    /// clipboard text only reach the validated host.
    private lazy var taskerSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 1.5
        cfg.timeoutIntervalForResource = 2.0
        cfg.connectionProxyDictionary = [:]
        return URLSession(configuration: cfg, delegate: MeshNoRedirectDelegate(), delegateQueue: nil)
    }()

    private static func addTaskerAuth(_ req: inout URLRequest, token: String, mode: String, path: String, body: Data) {
        for (name, value) in PixelValidation.taskerAuthHeaders(token: token, mode: mode, method: req.httpMethod ?? "GET",
                                                              path: path, body: body) {
            req.setValue(value, forHTTPHeaderField: name)
        }
    }

    private func tryTaskerPost(path: String, payload: [String: Any]) -> Bool {
        let cfg = currentConfig()
        guard let body = try? JSONSerialization.data(withJSONObject: payload) else { return false }
        let token = loadTaskerToken()
        let mode = PixelValidation.taskerAuthMode(cfg.taskerAuth)

        for host in taskerHosts() {
            guard let url = URL(string: "http://\(host):\(cfg.taskerPort)\(path)") else { continue }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            Self.addTaskerAuth(&req, token: token, mode: mode, path: path, body: body)
            req.httpBody = body

            var ok = false
            let sem = DispatchSemaphore(value: 0)
            let task = taskerSession.dataTask(with: req) { _, resp, _ in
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
        let mode = PixelValidation.taskerAuthMode(cfg.taskerAuth)

        for host in taskerHosts() {
            guard let url = URL(string: "http://\(host):\(cfg.taskerPort)/clipboard/get") else { continue }
            var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 1.5)
            req.httpMethod = "GET"
            Self.addTaskerAuth(&req, token: token, mode: mode, path: "/clipboard/get", body: Data())

            var result: String? = nil
            let sem = DispatchSemaphore(value: 0)
            let task = taskerSession.dataTask(with: req) { data, resp, _ in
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

    /// Builds the ssh argument vector for the Termux host. The login name goes through -l and the
    /// host follows an end-of-options marker, so neither can be parsed as an ssh option. Returns
    /// nil when the host or user fails validation.
    private func buildTermuxSshArgs(cfg: PixelBridgeConfig, host: String, batchMode: Bool) -> [String]? {
        let user = cfg.termuxUser.trimmingCharacters(in: .whitespacesAndNewlines)
        guard PixelValidation.isValidHost(host) else { return nil }
        if !user.isEmpty && !PixelValidation.isValidSshUser(user) { return nil }

        var args = ["-p", String(cfg.termuxSshPort)]
        if batchMode {
            args += ["-o", "BatchMode=yes", "-o", "ConnectTimeout=2"]
        }
        args += ["-o", "StrictHostKeyChecking=accept-new"]
        if FileManager.default.fileExists(atPath: meshSshKeyPath) {
            args += ["-i", meshSshKeyPath, "-o", "IdentitiesOnly=yes"]
        }
        if !user.isEmpty {
            args += ["-l", user]
        }
        args += ["--", host]
        return args
    }

    private func tryTermuxSsh(_ remoteCmd: String, stdinText: String? = nil) -> (Bool, String) {
        let cfg = currentConfig()
        var hosts: [String] = []
        Self.addUnique(&hosts, cfg.lanIP)
        Self.addUnique(&hosts, cfg.tailscaleIP)

        for host in hosts {
            guard var args = buildTermuxSshArgs(cfg: cfg, host: host, batchMode: true) else {
                Self.log("[ssh] skipping Termux SSH: host or termux_user failed validation")
                continue
            }
            args.append(remoteCmd)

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

    /// Value of the `result` key in `content call ... --method get_clipboard` output, else nil.
    /// The output is one Bundle, `Result: Bundle[{result=<text>}]`; the text may contain quotes,
    /// braces, newlines or the word "error", so it is taken verbatim between `result=` and the final
    /// `}]`. A Bundle that leads with an `error` key, has no `result` key, or is not a Bundle is a
    /// failure. Keep identical to pixel_mcp.py parse_portal_clipboard / PixelEngine.cs.
    static func parsePortalClipboard(_ out: String) -> String? {
        var text = out
        // isNewline, not == "\n": Swift treats "\r\n" as one Character that equals neither "\n" nor "\r".
        while let last = text.last, last.isNewline { text.removeLast() }
        guard let start = text.range(of: "Bundle[{"), text.hasSuffix("}]") else { return nil }
        let innerEnd = text.index(text.endIndex, offsetBy: -2)
        guard start.upperBound <= innerEnd else { return nil }
        let inner = String(text[start.upperBound..<innerEnd])
        if inner.hasPrefix("result=") { return String(inner.dropFirst("result=".count)) }
        if inner.hasPrefix("error=") { return nil }
        guard let r = inner.range(of: ", result=") else { return nil }
        return String(inner[r.upperBound...])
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
            if rc == 0, let text = Self.parsePortalClipboard(out), !text.isEmpty {
                return (true, text, "Pulled \(text.count) chars from Pixel (Portal)")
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
                if rc == 0, let text = Self.parsePortalClipboard(out), !text.isEmpty {
                    apply(text, source: "Portal")
                    return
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
            self.refreshBinaryPaths()
            let serial = self.resolveOrReconnectADB(allowMDNS: true)
            let msg: String
            if let s = serial {
                msg = "Connected: \(s) (\(self.classifyTransport(s)))"
            } else {
                msg = self.describeNoDevice()
            }
            DispatchQueue.main.async {
                self.busyMessage = nil
                self.lastBanner = msg
            }
            self.refreshAll(autoConnect: false)
        }
    }

    // MARK: - DeskPresence BLE Proximity Integration

    func probeDeskPresenceSync() -> DeskPresenceSnapshot {
        let p = NSHomeDirectory() + "/.local/state/desk-presence/status.json"
        var snap = DeskPresenceSnapshot()
        if let data = FileManager.default.contents(atPath: p),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            let ts = (obj["timestamp_ms"] as? Double) ?? 0
            let ageSec = Date().timeIntervalSince1970 - (ts / 1000.0)
            snap.running = ageSec >= -5 && ageSec < 15
            snap.enabled = (obj["enabled"] as? Bool) ?? true
            snap.accessibilityTrusted = (obj["accessibility_trusted"] as? Bool) ?? false
            snap.keychainSaved = (obj["keychain_password_saved"] as? Bool) ?? false
            snap.lastEvent = (obj["last_event"] as? String) ?? ""
            if let px = obj["pixel"] as? [String: Any] {
                let pxAge = (px["age_ms"] as? Int) ?? -1
                snap.pixelSeen = ((px["seen"] as? Bool) ?? false) && pxAge >= 0 && pxAge < 15000
                snap.pixelRssi = (px["ema_rssi"] as? Double) ?? -127
                snap.pixelDocked = (px["wireless_docked"] as? Bool) ?? false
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
            let tools = toolVersionsSync()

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
                updater: upd,
                tools: tools,
                deviceProblem: lastDeviceProblem()
            )

        case "notifications":
            let t = probeTelemetrySync(allowMDNS: true)
            DispatchQueue.main.async {
                self.telemetry = t
                self.onMenuBarNeedsUpdate?()
            }
            return PixelIpcServer.formatNotifications(telemetry: t, json: json, unredacted: currentConfig().unredactedNotifications)

        case "reconnect":
            refreshBinaryPaths()
            let serial = resolveOrReconnectADB(allowMDNS: true)
            let noDevice = describeNoDevice()
            refreshAll(autoConnect: false)
            if let s = serial {
                return "Connected: \(s) (\(classifyTransport(s)))"
            }
            return "ERROR: \(noDevice)"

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

        var candidates: [String] = []
        // The checkout build.sh recorded in Info.plist (PixelRepoDir) comes first, so a clone outside the
        // default folders works without install-autoupdate.sh. It gets the same owner/permission check.
        if let repoDir = Bundle.main.object(forInfoDictionaryKey: "PixelRepoDir") as? String, repoDir.hasPrefix("/") {
            candidates.append((repoDir as NSString).appendingPathComponent("macos/update.sh"))
        }
        candidates += [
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
            guard fm.fileExists(atPath: path) else { continue }
            let real = (path as NSString).resolvingSymlinksInPath
            if let problem = Self.updateScriptTrustProblem(real) {
                Self.log("[update] ignoring \(path): \(problem)")
                continue
            }
            return real
        }
        return nil
    }

    /// Why update.sh must not be run, or nil when it may: the script and its folder must belong to the
    /// current user and must not be writable by the group or by others (another account could edit it).
    static func updateScriptTrustProblem(_ path: String) -> String? {
        let fm = FileManager.default
        let dir = (path as NSString).deletingLastPathComponent
        for (label, item) in [("script", path), ("folder", dir)] {
            guard let attrs = try? fm.attributesOfItem(atPath: item),
                  let owner = (attrs[.ownerAccountID] as? NSNumber)?.uint32Value,
                  let perms = (attrs[.posixPermissions] as? NSNumber)?.intValue else {
                return "cannot read the \(label)'s owner and permissions"
            }
            if owner != getuid() { return "the \(label) is owned by another account" }
            if perms & 0o022 != 0 { return "the \(label) is writable by the group or others" }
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

    /// A LaunchAgent template from macos/launchagents/, which build.sh copies into Contents/Resources,
    /// with each placeholder replaced by its XML-escaped value. install-autoupdate.sh renders the same
    /// files, so neither job is defined twice. Returns nil when the template is missing, does not parse
    /// as a property list, or (with expectingArgument) does not run that program argument.
    static func renderLaunchAgentTemplate(_ name: String,
                                          replacements: [(String, String)] = [],
                                          expectingArgument: String? = nil) -> String? {
        guard let url = Bundle.main.url(forResource: name, withExtension: "plist"),
              var text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        for (placeholder, value) in replacements {
            text = text.replacingOccurrences(of: placeholder, with: xmlEscape(value))
        }
        guard let parsed = try? PropertyListSerialization.propertyList(from: Data(text.utf8), format: nil) as? [String: Any] else {
            return nil
        }
        if let expected = expectingArgument {
            guard let args = parsed["ProgramArguments"] as? [String], args.contains(expected) else { return nil }
        }
        return text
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
                // Render the bundled copy of macos/launchagents/us.thisness.pixel-updater.plist, the
                // same template install-autoupdate.sh renders, so the job is defined in one place.
                let repoDir = ((script as NSString).deletingLastPathComponent as NSString).deletingLastPathComponent
                guard let plist = Self.renderLaunchAgentTemplate(
                        "us.thisness.pixel-updater",
                        replacements: [("__REPO_DIR__", repoDir), ("__HOME__", NSHomeDirectory())],
                        expectingArgument: script) else {
                    DispatchQueue.main.async {
                        self.suppressAutoUpdateApply = true
                        self.autoUpdateEnabled = false
                        self.suppressAutoUpdateApply = false
                        self.lastBanner = "Updater LaunchAgent template missing or invalid (rebuild Pixel.app with macos/PixelApp/build.sh)."
                    }
                    return
                }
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
            guard let plist = Self.renderLaunchAgentTemplate("us.thisness.pixelapp") else {
                Self.log("[login] us.thisness.pixelapp.plist template missing or invalid in the app bundle")
                DispatchQueue.main.async {
                    self.lastBanner = "Start at Login template missing (rebuild Pixel.app with macos/PixelApp/build.sh)."
                }
                return
            }
            try? plist.write(toFile: path, atomically: true, encoding: .utf8)
        } else {
            try? FileManager.default.removeItem(atPath: path)
        }
    }
}
