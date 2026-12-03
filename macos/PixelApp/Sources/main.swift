import AppKit
import Carbon
import Darwin
import SwiftUI

private let pixelToggleNotification = NSNotification.Name("us.thisness.pixelapp.togglePopover")

/// Zero-TCC Carbon global hotkey (⌃⌥⌘P toggles the Pixel popover cleanly without Accessibility prompts).
final class PixelHotKeyManager {
    private static weak var sharedInstance: PixelHotKeyManager?
    private static let hkTogglePopover: UInt32 = 1

    private var handlerRef: EventHandlerRef?
    private var hotKeyRef: EventHotKeyRef?
    var onTogglePopover: (() -> Void)?

    func start() {
        stop()
        Self.sharedInstance = self

        var eventType = EventTypeSpec(
            eventClass: OSType(kEventClassKeyboard),
            eventKind: UInt32(kEventHotKeyPressed)
        )

        InstallEventHandler(
            GetApplicationEventTarget(),
            { _, event, _ -> OSStatus in
                var hkID = EventHotKeyID()
                let status = GetEventParameter(
                    event,
                    EventParamName(kEventParamDirectObject),
                    EventParamType(typeEventHotKeyID),
                    nil,
                    MemoryLayout<EventHotKeyID>.size,
                    nil,
                    &hkID
                )
                if status == noErr && hkID.id == PixelHotKeyManager.hkTogglePopover {
                    DispatchQueue.main.async {
                        PixelHotKeyManager.sharedInstance?.onTogglePopover?()
                    }
                }
                return noErr
            },
            1,
            &eventType,
            nil,
            &handlerRef
        )

        // ⌃⌥⌘P (kVK_ANSI_P = 35)
        let mods = UInt32(controlKey | optionKey | cmdKey)
        let hkID = EventHotKeyID(signature: OSType(0x50584C41), id: Self.hkTogglePopover) // 'PXLA'
        var ref: EventHotKeyRef?
        if RegisterEventHotKey(35, mods, hkID, GetApplicationEventTarget(), 0, &ref) == noErr {
            hotKeyRef = ref
        }
    }

    func stop() {
        if let ref = hotKeyRef {
            UnregisterEventHotKey(ref)
            hotKeyRef = nil
        }
        if let h = handlerRef {
            RemoveEventHandler(h)
            handlerRef = nil
        }
    }
}

final class PixelAppDelegate: NSObject, NSApplicationDelegate, NSPopoverDelegate {
    private var statusItem: NSStatusItem!
    private var popover: NSPopover!
    private var model: PixelModel!
    private var ipcServer: PixelIpcServer?
    private var agentServer: PixelAgentServer?
    private var hotKeyManager: PixelHotKeyManager!
    private var termSource: DispatchSourceSignal?
    private var intSource: DispatchSourceSignal?
    private var distToggleObserver: NSObjectProtocol?
    private var popoverKeyMonitor: Any?

    func applicationDidFinishLaunching(_ notification: Notification) {
        // Single-instance check: if another Pixel.app is already running, toggle its popover & exit cleanly
        if let bundleID = Bundle.main.bundleIdentifier {
            let running = NSRunningApplication.runningApplications(withBundleIdentifier: bundleID)
            if running.count > 1 {
                DistributedNotificationCenter.default().postNotificationName(
                    pixelToggleNotification,
                    object: nil,
                    userInfo: nil,
                    deliverImmediately: true
                )
                NSApp.terminate(nil)
                return
            }
        }

        NSApp.setActivationPolicy(.accessory)

        model = PixelModel()
        model.onMenuBarNeedsUpdate = { [weak self] in
            self?.updateStatusButton()
        }

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let btn = statusItem.button {
            btn.action = #selector(statusBarClicked(_:))
            btn.target = self
            btn.sendAction(on: [.leftMouseUp, .rightMouseUp])
        }

        let hosting = NSHostingController(rootView: PixelPopoverView(model: model))
        hosting.preferredContentSize = PixelPopoverView.popoverSize
        hosting.view.frame = NSRect(origin: .zero, size: PixelPopoverView.popoverSize)

        popover = NSPopover()
        popover.behavior = .transient
        popover.animates = true
        popover.appearance = NSAppearance(named: .darkAqua)
        popover.contentSize = PixelPopoverView.popoverSize
        popover.contentViewController = hosting
        popover.delegate = self

        updateStatusButton()

        hotKeyManager = PixelHotKeyManager()
        hotKeyManager.onTogglePopover = { [weak self] in
            self?.togglePopoverFromTrigger()
        }
        hotKeyManager.start()

        ipcServer = PixelIpcServer { [weak self] cmd in
            guard let self else { return "ERROR: app shutting down" }
            return self.model.handleIpcCommandSync(cmd) { [weak self] in
                self?.togglePopoverFromTrigger()
            }
        }

        agentServer = PixelAgentServer(model: model)
        agentServer?.start()

        let mcpState: String
        if let srv = agentServer, srv.isListening {
            mcpState = "http://127.0.0.1:\(srv.port)/mcp"
        } else {
            mcpState = "disabled (" + (agentServer?.startError ?? "not started") + ")"
            // Say it in the popover, not only in the log: MCP clients configured for this port reach
            // nothing (or another process) while the listener is down.
            if let err = agentServer?.startError, !err.isEmpty {
                model.lastBanner = "Agent API / MCP is off: \(err). Run 'pixel doctor'."
            }
        }
        PixelModel.log("[boot] Pixel.app v1.4.0 started pid=\(ProcessInfo.processInfo.processIdentifier) adb=\(model.adbPath.isEmpty ? "(not found)" : model.adbPath) scrcpy=\(model.scrcpyPath.isEmpty ? "(not found)" : model.scrcpyPath) ipc=\(PixelIpcServer.socketPath) mcp=\(mcpState)")

        distToggleObserver = DistributedNotificationCenter.default().addObserver(
            forName: pixelToggleNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.togglePopoverFromTrigger()
        }

        signal(SIGTERM, SIG_IGN)
        signal(SIGINT, SIG_IGN)
        let ts = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        ts.setEventHandler { [weak self] in
            self?.agentServer?.stop()
            self?.ipcServer?.stop()
            self?.model.shutdown()
            NSApp.terminate(nil)
        }
        ts.resume()
        termSource = ts

        let isrc = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
        isrc.setEventHandler { [weak self] in
            self?.agentServer?.stop()
            self?.ipcServer?.stop()
            self?.model.shutdown()
            NSApp.terminate(nil)
        }
        isrc.resume()
        intSource = isrc
    }

    func applicationWillTerminate(_ notification: Notification) {
        hotKeyManager?.stop()
        agentServer?.stop()
        agentServer = nil
        ipcServer?.stop()
        ipcServer = nil
        removePopoverKeyMonitor()
        if let obs = distToggleObserver {
            DistributedNotificationCenter.default().removeObserver(obs)
            distToggleObserver = nil
        }
        model?.shutdown()
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        showPopover()
        return true
    }

    // 1:1 matched 4-state SF Symbol & palette specification with PixelWin (Windows 11)
    private func updateStatusButton() {
        guard let btn = statusItem.button else { return }
        let symName: String
        let color: NSColor?
        if model.beamAudioStreaming {
            symName = "hifispeaker.fill"
            color = NSColor(calibratedRed: 48.0 / 255.0, green: 209.0 / 255.0, blue: 88.0 / 255.0, alpha: 1.0) // #30D158 systemGreen
        } else if model.activeMirrorMode != nil {
            symName = "iphone.gen3.radiowaves.left.and.right"
            color = NSColor(calibratedRed: 100.0 / 255.0, green: 210.0 / 255.0, blue: 255.0 / 255.0, alpha: 1.0) // #64D2FF systemCyan
        } else if model.telemetry.connected {
            symName = "iphone.gen3"
            color = nil // Template (white on dark menu bar, charcoal on light)
        } else {
            symName = "iphone.gen3.slash"
            color = NSColor(calibratedRed: 142.0 / 255.0, green: 142.0 / 255.0, blue: 147.0 / 255.0, alpha: 1.0) // #8E8E93 secondaryLabelColor
        }

        if let base = NSImage(systemSymbolName: symName, accessibilityDescription: "Pixel") {
            let sizeCfg = NSImage.SymbolConfiguration(pointSize: 14, weight: .medium).applying(.preferringMonochrome())
            let mono = base.withSymbolConfiguration(sizeCfg) ?? base
            if let c = color {
                let sz = mono.size
                let tinted = NSImage(size: sz, flipped: false) { rect in
                    mono.isTemplate = true
                    mono.draw(in: rect, from: .zero, operation: .sourceOver, fraction: 1.0)
                    c.setFill()
                    rect.fill(using: .sourceAtop)
                    return true
                }
                tinted.isTemplate = false
                btn.image = tinted
            } else {
                mono.isTemplate = true
                btn.image = mono
            }
        }

        if model.telemetry.connected {
            let bat = model.telemetry.batteryLevel >= 0 ? " · \(model.telemetry.batteryLevel)%" : ""
            let mir = model.activeMirrorMode.map { " · \($0.shortLabel)" } ?? ""
            let aud = model.beamAudioStreaming ? " · Beam Audio" : ""
            btn.toolTip = "Pixel 10 Pro XL (\(model.telemetry.transportLabel))\(bat)\(mir)\(aud)"
        } else {
            btn.toolTip = "Pixel — Pixel 10 Pro XL Offline (⌃⌥⌘P)"
        }
    }

    @objc private func statusBarClicked(_ sender: NSStatusBarButton) {
        guard let event = NSApp.currentEvent else {
            togglePopoverFromTrigger()
            return
        }
        if event.type == .rightMouseUp {
            if popover.isShown {
                popover.performClose(nil)
            }
            let menu = NSMenu()
            menu.addItem(withTitle: "Open Pixel (⌃⌥⌘P)", action: #selector(openPopoverMenu), keyEquivalent: "")
            menu.addItem(.separator())

            if let active = model.activeMirrorMode {
                menu.addItem(withTitle: "Stop \(active.label)", action: #selector(stopMirrorMenu), keyEquivalent: "")
            } else {
                menu.addItem(withTitle: "Mirror Pixel (Screen Off)", action: #selector(mirrorOffMenu), keyEquivalent: "")
                menu.addItem(withTitle: "Mirror Pixel (Screen On)", action: #selector(mirrorOnMenu), keyEquivalent: "")
                menu.addItem(withTitle: "Open Flex Display", action: #selector(flexMenu), keyEquivalent: "")
                menu.addItem(withTitle: "1080p60 Camera", action: #selector(webcamMenu), keyEquivalent: "")
            }

            menu.addItem(.separator())
            menu.addItem(withTitle: model.beamAudioStreaming ? "Stop Pixel → Beam Audio" : "Stream Pixel Audio → Beam", action: #selector(toggleBeamAudioMenu), keyEquivalent: "")
            menu.addItem(withTitle: "Warp Cursor to Pixel (WarpKM)", action: #selector(jumpCursorMenu), keyEquivalent: "")
            if model.deskPresence.running {
                menu.addItem(withTitle: model.deskPresence.enabled ? "Pause DeskPresence" : "Resume DeskPresence", action: #selector(toggleDeskPresenceMenu), keyEquivalent: "")
            }
            menu.addItem(withTitle: model.telemetry.screenOn ? "Sleep / Lock Pixel" : "Wake Pixel", action: #selector(wakeSleepMenu), keyEquivalent: "")
            menu.addItem(withTitle: "Open Termux SSH", action: #selector(termuxSshMenu), keyEquivalent: "")
            menu.addItem(withTitle: "Reconnect Wireless ADB", action: #selector(reconnectMenu), keyEquivalent: "")
            menu.addItem(withTitle: "Check for Updates", action: #selector(checkUpdatesMenu), keyEquivalent: "")
            menu.addItem(withTitle: "Copy Diagnostics Report", action: #selector(copyDiagnosticsMenu), keyEquivalent: "")
            menu.addItem(.separator())
            menu.addItem(withTitle: "Quit Pixel", action: #selector(quitMenu), keyEquivalent: "q")

            for item in menu.items { item.target = self }
            statusItem.menu = menu
            statusItem.button?.performClick(nil)
            statusItem.menu = nil
        } else {
            togglePopoverFromTrigger()
        }
    }

    private func togglePopoverFromTrigger() {
        if popover.isShown {
            popover.performClose(nil)
        } else {
            showPopover()
        }
    }

    private func showPopover() {
        guard let btn = statusItem.button else { return }
        model.setPopoverVisible(true)
        popover.contentSize = PixelPopoverView.popoverSize
        popover.show(relativeTo: btn.bounds, of: btn, preferredEdge: .minY)
        NSApp.activate(ignoringOtherApps: true)
        installPopoverKeyMonitor()
    }

    func popoverDidClose(_ notification: Notification) {
        removePopoverKeyMonitor()
        model.setPopoverVisible(false)
    }

    private func installPopoverKeyMonitor() {
        removePopoverKeyMonitor()
        popoverKeyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self, self.popover.isShown else { return event }
            if event.keyCode == 53 { // Escape
                self.popover.performClose(nil)
                return nil
            }
            let mods = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            if mods == .command, let ch = event.charactersIgnoringModifiers?.lowercased() {
                if ch == "1" {
                    self.model.selectedTab = 0
                    return nil
                } else if ch == "2" {
                    self.model.selectedTab = 1
                    return nil
                } else if ch == "r" {
                    self.model.reconnectWirelessADB()
                    return nil
                }
            }
            return event
        }
    }

    private func removePopoverKeyMonitor() {
        if let m = popoverKeyMonitor {
            NSEvent.removeMonitor(m)
            popoverKeyMonitor = nil
        }
    }

    @objc private func openPopoverMenu() { showPopover() }
    @objc private func mirrorOffMenu() { model.startMirror(mode: .screenOff) }
    @objc private func mirrorOnMenu() { model.startMirror(mode: .screenOn) }
    @objc private func flexMenu() { model.startMirror(mode: .flexDisplay) }
    @objc private func webcamMenu() { model.startMirror(mode: .webcam) }
    @objc private func stopMirrorMenu() { model.stopMirror() }
    @objc private func toggleBeamAudioMenu() { model.toggleBeamAudio() }
    @objc private func jumpCursorMenu() { model.jumpCursorToPixel() }
    @objc private func toggleDeskPresenceMenu() { model.toggleDeskPresencePause() }
    @objc private func wakeSleepMenu() { model.toggleWakeSleep() }
    @objc private func termuxSshMenu() { model.openTermuxSsh() }
    @objc private func reconnectMenu() { model.reconnectWirelessADB() }
    @objc private func checkUpdatesMenu() { model.checkForUpdates() }
    @objc private func copyDiagnosticsMenu() {
        let srv = agentServer
        let listening = srv?.isListening ?? false
        let ctx = DoctorContext(trayRunning: true, apiListening: listening,
                                apiPort: Int(srv?.port ?? 0), apiError: srv?.startError)
        model.copyDiagnosticsReport(context: ctx)
    }
    @objc private func quitMenu() {
        agentServer?.stop()
        ipcServer?.stop()
        model.shutdown()
        NSApp.terminate(nil)
    }
}

let cliArgs = Array(CommandLine.arguments.dropFirst())
if PixelIpcServer.isCliInvocation(cliArgs) {
    let exitCode = PixelIpcServer.runCli(cliArgs)
    if exitCode != -100 {
        exit(exitCode)
    }
}

let app = NSApplication.shared
let delegate = PixelAppDelegate()
app.delegate = delegate
app.run()
