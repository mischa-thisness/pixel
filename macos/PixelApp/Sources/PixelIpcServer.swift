import Foundation
import Darwin

/// User-isolated Unix Domain Socket IPC server + CLI runner. The socket lives in a per-user folder
/// (`~/Library/Application Support/PixelApp/pixelapp.sock`, folder 0700, socket 0600), never in the
/// shared /tmp, and both ends check the peer's uid.
/// 1:1 command & JSON schema parity with Windows PixelWin (`PixelIpcServer.cs`).
final class PixelIpcServer {
    /// Per-user socket folder. Falls back to the per-user temp folder (confstr DARWIN_USER_TEMP_DIR)
    /// when the Application Support path would not fit in sun_path (104 bytes).
    static var socketDir: String {
        let support = NSHomeDirectory() + "/Library/Application Support/PixelApp"
        if (support + "/pixelapp.sock").utf8.count < 100 { return support }
        var buf = [CChar](repeating: 0, count: Int(PATH_MAX))
        if confstr(_CS_DARWIN_USER_TEMP_DIR, &buf, buf.count) > 0 {
            let tmp = String(cString: buf)
            if !tmp.isEmpty { return (tmp as NSString).standardizingPath + "/PixelApp" }
        }
        return support
    }

    static var socketPath: String {
        socketDir + "/pixelapp.sock"
    }

    /// Socket path used by earlier releases; removed at start when it is ours.
    private static var legacySocketPath: String {
        "/tmp/pixelapp-\(getuid()).sock"
    }

    private static let cliCommands: Set<String> = [
        "toggle", "status", "mirror", "flex", "webcam", "stop", "reconnect", "notifications",
        "beam-audio", "warp", "wake", "sleep", "lock", "desk-presence", "update", "doctor", "mcp", "mcp-config", "help",
        "--toggle", "--status", "--mirror", "--flex", "--webcam", "--stop", "--reconnect",
        "--notifications", "--beam-audio", "--warp", "--wake", "--sleep", "--lock",
        "--desk-presence", "--update", "--doctor", "--mcp", "--mcp-config", "--help", "-h"
    ]

    private let handler: (String) -> String
    private let listenQueue = DispatchQueue(label: "us.thisness.pixelapp.ipc", qos: .userInitiated)
    private let stateLock = NSLock()
    private var listenFd: Int32 = -1
    private var stopped = false

    init(handler: @escaping (String) -> String) {
        self.handler = handler
        signal(SIGPIPE, SIG_IGN)
        start()
    }

    deinit {
        stop()
    }

    private func start() {
        let path = Self.socketPath
        guard Self.prepareSocketDir() else {
            PixelModel.log("[ipc] socket folder \(Self.socketDir) is not owned by this user or not private; IPC disabled")
            return
        }
        Self.removeLegacySocket()
        // Inside our own 0700 folder, so a stale socket can only be ours.
        Darwin.unlink(path)

        let fd = Darwin.socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else {
            PixelModel.log("[ipc] socket() failed: errno=\(errno)")
            return
        }

        var one: Int32 = 1
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))

        guard var addr = Self.makeUnixAddress(path) else {
            Darwin.close(fd)
            return
        }

        // Restrictive umask so the socket is never reachable by others, not even between bind and chmod.
        let oldMask = umask(0o077)
        let bindRc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.bind(fd, saPtr, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        umask(oldMask)
        guard bindRc == 0 else {
            PixelModel.log("[ipc] bind(\(path)) failed: errno=\(errno)")
            Darwin.close(fd)
            return
        }

        _ = Darwin.chmod(path, mode_t(0o600))

        guard Darwin.listen(fd, 8) == 0 else {
            PixelModel.log("[ipc] listen() failed: errno=\(errno)")
            Darwin.close(fd)
            Darwin.unlink(path)
            return
        }

        stateLock.lock()
        listenFd = fd
        stopped = false
        stateLock.unlock()

        listenQueue.async { [weak self] in
            self?.acceptLoop(serverFd: fd)
        }
    }

    func stop() {
        stateLock.lock()
        let fd = listenFd
        listenFd = -1
        stopped = true
        stateLock.unlock()

        if fd >= 0 {
            _ = Darwin.shutdown(fd, SHUT_RDWR)
            Darwin.close(fd)
        }
        Darwin.unlink(Self.socketPath)
    }

    private func acceptLoop(serverFd: Int32) {
        while true {
            stateLock.lock()
            let isStopped = stopped
            stateLock.unlock()
            if isStopped { break }

            let clientFd = Darwin.accept(serverFd, nil, nil)
            if clientFd < 0 {
                if errno == EINTR { continue }
                stateLock.lock()
                let nowStopped = stopped
                stateLock.unlock()
                if nowStopped { break }
                usleep(50_000)
                continue
            }

            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                self?.handleClient(clientFd)
            }
        }
    }

    private func handleClient(_ fd: Int32) {
        defer { Darwin.close(fd) }
        var one: Int32 = 1
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        Self.setSocketTimeouts(fd: fd, recvSec: 3, sendSec: 5)
        guard Self.peerIsCurrentUser(fd) else {
            PixelModel.log("[ipc] rejected a client running as another user")
            return
        }

        var reqData = Data()
        var buf = [UInt8](repeating: 0, count: 1024)
        while reqData.count < 4096 {
            let n = Darwin.read(fd, &buf, buf.count)
            if n <= 0 { break }
            reqData.append(buf, count: n)
            if buf[0..<n].contains(UInt8(ascii: "\n")) { break }
        }

        let cmd = (String(data: reqData, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cmd.isEmpty else { return }

        let reply = handler(cmd) + "\n"
        if let outData = reply.data(using: .utf8) {
            Self.writeAll(fd: fd, data: outData)
        }
    }

    // MARK: - CLI Entrypoint

    static func isCliInvocation(_ args: [String]) -> Bool {
        guard let first = args.first else { return false }
        let lower = first.lowercased()
        if lower == "--tray" || lower == "--minimized" || lower == "--background" {
            return false
        }
        // Ignore macOS LaunchServices -psn_* process serial arguments
        if lower.hasPrefix("-psn_") {
            return false
        }
        return cliCommands.contains(lower)
    }

    /// Runs a CLI invocation. Returns -100 if caller should fall through to normal GUI launch (e.g. `toggle` when app isn't running).
    static func runCli(_ args: [String]) -> Int32 {
        signal(SIGPIPE, SIG_IGN)
        let primary = (args.first ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "-")).lowercased()
        if primary == "help" || primary == "h" {
            writeStdout(helpText)
            return 0
        }
        if primary == "mcp" {
            return PixelAgentServer.runStdioMcp()
        }
        if primary == "mcp-config" {
            let client = args.count > 1 ? args[1] : "http"
            writeStdout(PixelAgentServer.formatMcpClientConfig(client) + "\n")
            return 0
        }
        if primary == "doctor" {
            // Always runs in this process: it checks whether Pixel.app is reachable, so it must not depend on it.
            let doctorJson = args.contains { $0.lowercased() == "--json" }
            let model = PixelModel(startBackgroundProbes: false)
            defer { model.shutdown() }
            let report = PixelDoctor.run(model: model)
            writeStdout((doctorJson ? report.toJSON() : report.toText()) + "\n")
            return report.ok ? 0 : 1
        }

        var normalizedArgs = args
        if let first = normalizedArgs.first, first.hasPrefix("--") {
            normalizedArgs[0] = String(first.dropFirst(2))
        }
        let cmdLine = normalizedArgs.joined(separator: " ")

        // 1. Try talking to the running menu bar instance via Unix domain socket. Once the command
        //    has been sent it is never re-run standalone: a timeout or dropped reply is an error.
        if let reply = tryCallSocket(cmdLine) {
            writeStdout(reply)
            return reply.uppercased().hasPrefix("ERROR:") ? 1 : 0
        }

        // 2. Fallback when Pixel.app menu bar instance is not yet running
        if primary == "toggle" {
            return -100
        }

        return runStandaloneCli(args)
    }

    /// True when the menu bar app's socket accepts a connection. Connecting and closing without a
    /// command is a no-op for the app (it ignores empty requests).
    static func isAppReachable() -> Bool {
        let fd = Darwin.socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { return false }
        defer { Darwin.close(fd) }
        var one: Int32 = 1
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        guard isPrivateDir(socketDir), var addr = makeUnixAddress(socketPath) else { return false }
        let connRc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.connect(fd, saPtr, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        return connRc == 0 && peerIsCurrentUser(fd)
    }

    /// Seconds the CLI waits for Pixel.app's reply. Longer than the slowest command path (device
    /// discovery with an offline phone: adb, mDNS, dns-sd, two connects, about 22 s).
    private static func cliReplyTimeoutSeconds() -> Int {
        if let raw = ProcessInfo.processInfo.environment["PIXEL_CLI_TIMEOUT"],
           let s = Int(raw.trimmingCharacters(in: .whitespaces)), s > 0, s <= 3600 {
            return s
        }
        return 60
    }

    /// nil only when Pixel.app (running as this user) could not be reached, so the caller may run the
    /// command itself. After the command was sent, a timeout or a dropped connection returns an
    /// "ERROR:" reply instead, because the app may still be running it.
    private static func tryCallSocket(_ cmdLine: String) -> String? {
        let fd = Darwin.socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        defer { Darwin.close(fd) }

        let replyTimeout = cliReplyTimeoutSeconds()
        var one: Int32 = 1
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        setSocketTimeouts(fd: fd, recvSec: replyTimeout, sendSec: 3)

        guard isPrivateDir(socketDir), var addr = makeUnixAddress(socketPath) else { return nil }
        let connRc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.connect(fd, saPtr, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        guard connRc == 0 else { return nil }
        // Only send commands (and read replies) when Pixel.app itself, running as this user, answers.
        guard peerIsCurrentUser(fd) else { return nil }

        guard let payload = (cmdLine + "\n").data(using: .utf8) else { return nil }
        guard writeAll(fd: fd, data: payload) else {
            return "ERROR: could not send the command to Pixel.app (errno=\(errno)). See \(PixelModel.logPath)\n"
        }

        var respData = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        var readErrno: Int32 = 0
        while true {
            let n = Darwin.read(fd, &buf, buf.count)
            if n > 0 {
                respData.append(buf, count: n)
            } else if n < 0 && errno == EINTR {
                continue
            } else {
                if n < 0 { readErrno = errno }
                break
            }
        }
        if readErrno == EAGAIN || readErrno == EWOULDBLOCK {
            return "ERROR: Pixel.app did not answer within \(replyTimeout) s; the command may still be running there. " +
                "Set PIXEL_CLI_TIMEOUT to wait longer. See \(PixelModel.logPath)\n"
        }
        if readErrno != 0 {
            return "ERROR: the connection to Pixel.app failed before it replied (errno=\(readErrno)). See \(PixelModel.logPath)\n"
        }
        guard !respData.isEmpty else {
            return "ERROR: Pixel.app closed the connection without a reply. See \(PixelModel.logPath)\n"
        }
        return String(decoding: respData, as: UTF8.self)
    }

    private static func runStandaloneCli(_ args: [String]) -> Int32 {
        let json = args.contains { $0.lowercased() == "--json" }
        let cmd = (args.first ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "-")).lowercased()
        let model = PixelModel(startBackgroundProbes: false)
        defer { model.shutdown() }

        switch cmd {
        case "status":
            let t = model.probeTelemetrySync(allowMDNS: true)
            let b = model.probeBeamAudioSync()
            let d = model.probeDeskPresenceSync()
            let autoUpd = model.isAutoUpdateEnabledSync()
            let upd = model.probeUpdaterStateSync()
            writeStdout(formatStatus(
                telemetry: t,
                activeMirror: nil,
                trayRunning: false,
                json: json,
                beam: b,
                desk: d,
                videoCodec: model.selectedCodec,
                mirrorIncludesAudio: model.mirrorIncludesAudio,
                autoUpdateEnabled: autoUpd,
                updater: upd,
                tools: model.toolVersionsSync(),
                deviceProblem: model.lastDeviceProblem()
            ) + "\n")
            return t.connected ? 0 : 1

        case "reconnect":
            let serial = model.resolveOrReconnectADB(allowMDNS: true)
            if let serial {
                let transport = model.classifyTransport(serial)
                writeStdout("Connected: \(serial) (\(transport))\n")
                return 0
            } else {
                writeStdout(model.describeNoDevice() + "\n")
                return 1
            }

        case "notifications":
            let t = model.probeTelemetrySync(allowMDNS: true)
            writeStdout(formatNotifications(telemetry: t, json: json, unredacted: model.unredactedNotifications) + "\n")
            return t.connected ? 0 : 1

        case "stop":
            let (_, msg) = model.stopMirrorSync(killExternal: true)
            writeStdout(msg + "\n")
            return 0

        case "beam-audio":
            let (st, msg) = model.toggleBeamAudioSync()
            writeStdout(msg + "\n")
            return st.reachable ? 0 : 1

        case "warp":
            let msg = model.jumpCursorToPixelSync()
            writeStdout(msg + "\n")
            return msg.localizedCaseInsensitiveContains("live on Pixel") ? 0 : 1

        case "wake":
            let (ok, msg) = model.sendKeyEventSync(224, label: "Pixel woken up")
            writeStdout(msg + "\n")
            return ok ? 0 : 1

        case "sleep":
            let (ok, msg) = model.sendKeyEventSync(223, label: "Pixel put to sleep")
            writeStdout(msg + "\n")
            return ok ? 0 : 1

        case "lock":
            let (ok, msg) = model.sendKeyEventSync(223, label: "Pixel locked & screen off")
            writeStdout(msg + "\n")
            return ok ? 0 : 1

        case "desk-presence":
            let snap = model.probeDeskPresenceSync()
            let sub = args.count > 1 ? args[1].lowercased() : "toggle"
            let targetEnable: Bool
            switch sub {
            case "pause", "off": targetEnable = false
            case "resume", "on": targetEnable = true
            default: targetEnable = !snap.enabled
            }
            let (_, msg) = model.setDeskPresenceEnabledSync(targetEnable)
            writeStdout(msg + "\n")
            return 0

        case "update":
            let checkOnly = args.contains { let l = $0.lowercased(); return l == "--check" || l == "--check-only" }
            let (ok, msg) = model.checkAndTriggerUpdateSync(checkOnly: checkOnly, runInline: true)
            writeStdout(msg + "\n")
            return ok ? 0 : 1

        case "mirror", "flex", "webcam":
            writeStdout("Pixel.app menu bar daemon is not running. Launch /Applications/Pixel.app first to manage persistent mirror sessions.\n")
            return 1

        default:
            writeStdout(helpText)
            return 1
        }
    }

    // MARK: - Formatting (1:1 Schema Parity with Windows PixelWin)

    static func extractCodecArg(_ parts: [String]) -> String? {
        for i in 1..<parts.count {
            let lower = parts[i].lowercased()
            if lower == "--codec", i + 1 < parts.count {
                return parts[i + 1].lowercased()
            }
            if lower.hasPrefix("--codec=") {
                return String(lower.dropFirst(8))
            }
        }
        return nil
    }

    static func formatStatus(
        telemetry t: PixelTelemetry,
        activeMirror: MirrorMode?,
        trayRunning: Bool,
        json: Bool,
        beam: BeamPixelAudioState,
        desk: DeskPresenceSnapshot,
        videoCodec: String,
        mirrorIncludesAudio: Bool,
        autoUpdateEnabled: Bool = false,
        updater: UpdaterSnapshot = UpdaterSnapshot(),
        tools: ToolVersions? = nil,
        deviceProblem: DeviceProblem? = nil
    ) -> String {
        if json {
            let activeMirrorVal: Any = activeMirror?.rawValue ?? NSNull()
            let adbVersion = PixelPreflight.formatVersion(tools?.adbVersion)
            let scrcpyVersion = PixelPreflight.formatVersion(tools?.scrcpyVersion)
            let problemCode = t.connected ? "" : (deviceProblem?.code ?? "")
            let payload: [String: Any] = [
                "tray_running": trayRunning,
                "connected": t.connected,
                "serial": t.serial,
                "transport": t.transportLabel,
                "battery_percent": t.batteryLevel,
                "charging": t.chargingLabel,
                "temp_c": (t.tempC * 10.0).rounded() / 10.0,
                "screen_on": t.screenOn,
                "locked": t.locked,
                "warp_peer_running": t.warpPeerRunning,
                "active_mirror": activeMirrorVal,
                "video_codec": videoCodec,
                "mirror_includes_audio": mirrorIncludesAudio,
                "beam_audio_reachable": beam.reachable,
                "beam_audio_streaming": beam.streaming,
                "beam_audio_route": beam.route,
                "desk_presence_running": desk.running,
                "desk_presence_enabled": desk.enabled,
                "desk_presence_pixel_seen": desk.pixelSeen,
                "desk_presence_rssi": (desk.pixelRssi * 10.0).rounded() / 10.0,
                "desk_presence_docked": desk.pixelDocked,
                "notification_count": t.notifications.count,
                "auto_update_enabled": autoUpdateEnabled,
                "updater_status": updater.status,
                "pending_restart": updater.pendingRestart,
                "adb_version": adbVersion,
                "scrcpy_version": scrcpyVersion,
                "device_problem": problemCode
            ]
            if let data = try? JSONSerialization.data(withJSONObject: payload, options: [.prettyPrinted, .sortedKeys]),
               let str = String(data: data, encoding: .utf8) {
                return str
            }
            return "{}"
        }

        let updSuffix: String
        if updater.pendingRestart {
            updSuffix = " (pending restart)"
        } else if updater.status == "failed" || updater.status == "dirty_skipped" || updater.status == "branch_skipped" {
            updSuffix = " (\(updater.status))"
        } else {
            updSuffix = ""
        }
        let updLabel = (autoUpdateEnabled ? "On" : "Off") + updSuffix

        if !t.connected {
            let trayStr = trayRunning ? "running" : "standalone"
            let mirStr = activeMirror?.label ?? "none"
            let audStr = beam.streaming ? "on" : "off"
            let problemLines = deviceProblem.map { "\n  \($0.describe)\n  Run 'pixel doctor' for a full check." } ?? ""
            return "Pixel 10 Pro XL: OFFLINE (tray=\(trayStr), mirror=\(mirStr), beam_audio=\(audStr), auto_update=\(updLabel))" + problemLines
        }

        let bat = t.batteryLevel >= 0 ? "\(t.batteryLevel)%" : "--"
        let chg = t.chargingLabel.isEmpty ? "" : " (\(t.chargingLabel))"
        let tmp = t.tempC > 0 ? String(format: " | %.1f°C", t.tempC) : ""
        let scr = t.screenOn ? "Awake" : "Asleep"
        let lck = t.locked ? "Locked" : "Unlocked"
        let warp = t.warpPeerRunning ? "Running" : "Stopped"
        let mir = activeMirror?.label ?? "None"
        let aud = beam.streaming ? (beam.route.isEmpty ? "Streaming" : beam.route) : "Off"
        let dp: String
        if !desk.running { dp = "Offline" }
        else if !desk.enabled { dp = "Paused" }
        else if desk.pixelSeen { dp = String(format: "%.0f dBm", desk.pixelRssi) }
        else { dp = "Scanning" }

        return """
        Pixel 10 Pro XL [\(t.transportLabel) · \(t.serial)]
          Battery: \(bat)\(chg)\(tmp) | Screen: \(scr) · \(lck)
          WarpKM: \(warp) | Mirror: \(mir) (\(videoCodec.uppercased())) | Beam Audio: \(aud) | DeskPresence: \(dp)
          Notifications: \(t.notifications.count) | Tray: \(trayRunning ? "Running" : "Standalone") | Auto-Update: \(updLabel)
        """
    }

    static func formatNotifications(telemetry t: PixelTelemetry, json: Bool, unredacted: Bool = true) -> String {
        if json {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted]
            if let data = try? encoder.encode(t.notifications),
               let str = String(data: data, encoding: .utf8) {
                return str
            }
            return "[]"
        }

        if !t.connected { return "Pixel offline." }
        if t.notifications.isEmpty { return "No active notifications." }

        let modeLabel = unredacted ? "unredacted" : "standard"
        var lines = ["Pixel Notifications (\(t.notifications.count), \(modeLabel)):"]
        for n in t.notifications {
            lines.append("  [\(n.appUpper)] \(n.title)")
            if !n.text.isEmpty {
                lines.append("    \(n.text)")
            }
        }
        return lines.joined(separator: "\n")
    }

    // MARK: - Low-Level POSIX Helpers

    // MARK: - Socket folder and peer checks

    /// Creates the socket folder (0700) when missing. False when it exists but is a symlink, is owned by
    /// another user, or is reachable by the group or others and cannot be tightened.
    private static func prepareSocketDir() -> Bool {
        let dir = socketDir
        var st = stat()
        if lstat(dir, &st) != 0 {
            let oldMask = umask(0o077)
            defer { umask(oldMask) }
            do {
                try FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true,
                                                        attributes: [.posixPermissions: 0o700])
            } catch {
                return false
            }
            guard lstat(dir, &st) == 0 else { return false }
        }
        guard (st.st_mode & S_IFMT) == S_IFDIR, st.st_uid == getuid() else { return false }
        if (st.st_mode & 0o077) != 0 {
            guard chmod(dir, 0o700) == 0 else { return false }
        }
        return true
    }

    /// A real directory owned by this user with no group/other access (checked by the CLI before connecting).
    private static func isPrivateDir(_ dir: String) -> Bool {
        var st = stat()
        guard lstat(dir, &st) == 0 else { return false }
        return (st.st_mode & S_IFMT) == S_IFDIR && st.st_uid == getuid() && (st.st_mode & 0o077) == 0
    }

    /// The connected peer runs as this user (getpeereid). Used by both the server and the CLI.
    private static func peerIsCurrentUser(_ fd: Int32) -> Bool {
        var uid: uid_t = 0
        var gid: gid_t = 0
        guard getpeereid(fd, &uid, &gid) == 0 else { return false }
        return uid == getuid()
    }

    /// Removes the /tmp socket of earlier releases when it is ours, so a stale CLI fails fast.
    private static func removeLegacySocket() {
        var st = stat()
        let legacy = legacySocketPath
        if lstat(legacy, &st) == 0, (st.st_mode & S_IFMT) == S_IFSOCK, st.st_uid == getuid() {
            Darwin.unlink(legacy)
        }
    }

    private static func makeUnixAddress(_ path: String) -> sockaddr_un? {
        var addr = sockaddr_un()
        addr.sun_len = UInt8(MemoryLayout<sockaddr_un>.size)
        addr.sun_family = sa_family_t(AF_UNIX)
        let utf8 = Array(path.utf8CString)
        let maxLen = MemoryLayout.size(ofValue: addr.sun_path)
        guard utf8.count <= maxLen else { return nil }
        withUnsafeMutableBytes(of: &addr.sun_path) { rawBuf in
            for (i, byte) in utf8.enumerated() {
                rawBuf[i] = UInt8(bitPattern: byte)
            }
        }
        return addr
    }

    private static func setSocketTimeouts(fd: Int32, recvSec: Int, sendSec: Int) {
        var rtv = timeval(tv_sec: recvSec, tv_usec: 0)
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &rtv, socklen_t(MemoryLayout<timeval>.size))
        var stv = timeval(tv_sec: sendSec, tv_usec: 0)
        _ = Darwin.setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &stv, socklen_t(MemoryLayout<timeval>.size))
    }

    @discardableResult
    private static func writeAll(fd: Int32, data: Data) -> Bool {
        return data.withUnsafeBytes { rawBuf -> Bool in
            guard let base = rawBuf.baseAddress else { return true }
            var offset = 0
            while offset < rawBuf.count {
                let n = Darwin.write(fd, base.advanced(by: offset), rawBuf.count - offset)
                if n > 0 {
                    offset += n
                } else if n < 0 && errno == EINTR {
                    continue
                } else {
                    return false
                }
            }
            return true
        }
    }

    private static func writeStdout(_ text: String) {
        if let data = text.data(using: .utf8) {
            FileHandle.standardOutput.write(data)
        }
    }

    private static let helpText = """
    Pixel — Android & Pixel macOS Menu Bar, Mirroring & MCP Suite (v1.4.0)

    Usage:
      pixel toggle                                    Toggle Pixel menu bar popover
      pixel status [--json]                           Show live Pixel, Mirror, Beam Audio & DeskPresence status
      pixel mirror [off|on|flex|cam] [--codec av1|h265|h264]
                                                      Launch flicker-free OpenGL scrcpy mirror window
      pixel flex [--codec av1|h265|h264]              Launch scrcpy Flex Display (1280x960/240)
      pixel webcam                                    Launch Pixel 1080p60 back-camera webcam window
      pixel stop                                      Stop active scrcpy mirror window
      pixel reconnect                                 Auto-discover USB / mDNS LAN / Tailscale ADB
      pixel notifications [--json]                    Dump live Pixel notifications
      pixel beam-audio                                Toggle Pixel audio streaming to Beam.app (:18420)
      pixel warp                                      Warp cursor to Pixel via WarpKM
      pixel wake | sleep | lock                       Control Pixel screen power / lock state
      pixel desk-presence [pause|resume|toggle]       Control DeskPresence BLE proximity daemon
      pixel update [--check]                          Check for and apply GitHub auto-updates
      pixel doctor [--json]                           Check adb/scrcpy (paths, versions), the phone, config, app, agent API and updater
      pixel mcp                                       Run native stdio MCP server (proxies :18434 + standalone fallback)
      pixel mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
                                                      Print ready-to-paste MCP client JSON snippet

    Global Hotkey (when Pixel.app is running):
      ⌃⌥⌘P                                            Toggle Pixel Popover

    """
}
