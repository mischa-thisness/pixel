import AppKit
import Carbon
import Darwin
import SwiftUI

private let pixelToggleNotification = NSNotification.Name("us.thisness.pixelapp.togglePopover")

/// Zero-TCC Carbon global hotkeys (works without Accessibility permission):
///   - ⌃⌥⌘P toggles the Pixel tab
///   - ⌃⌥⌘D toggles the Displays (DeskLux) tab
@MainActor
final class PixelHotKeyManager {
    private static nonisolated(unsafe) weak var sharedInstance: PixelHotKeyManager?
    private static let hkTogglePixel: UInt32 = 1
    private static let hkToggleDisplays: UInt32 = 2

    private var handlerRef: EventHandlerRef?
    private var hotKeyRefs: [EventHotKeyRef] = []
    var onTogglePixel: (() -> Void)?
    var onToggleDisplays: (() -> Void)?
    private(set) var pixelHotkeyRegistered = false
    private(set) var displaysHotkeyRegistered = false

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
                if status == noErr {
                    let capturedID = hkID.id
                    DispatchQueue.main.async {
                        MainActor.assumeIsolated {
                            if capturedID == PixelHotKeyManager.hkTogglePixel {
                                PixelHotKeyManager.sharedInstance?.onTogglePixel?()
                            } else if capturedID == PixelHotKeyManager.hkToggleDisplays {
                                PixelHotKeyManager.sharedInstance?.onToggleDisplays?()
                            }
                        }
                    }
                }
                return noErr
            },
            1,
            &eventType,
            nil,
            &handlerRef
        )

        let mods = UInt32(controlKey | optionKey | cmdKey)

        // ⌃⌥⌘P (kVK_ANSI_P = 35)
        let pxID = EventHotKeyID(signature: OSType(0x50584C41), id: Self.hkTogglePixel) // 'PXLA'
        var pxRef: EventHotKeyRef?
        if RegisterEventHotKey(35, mods, pxID, GetApplicationEventTarget(), 0, &pxRef) == noErr, let r = pxRef {
            hotKeyRefs.append(r)
            pixelHotkeyRegistered = true
        }

        // ⌃⌥⌘D (kVK_ANSI_D = 2)
        let dlID = EventHotKeyID(signature: OSType(0x444C5558), id: Self.hkToggleDisplays) // 'DLUX'
        var dlRef: EventHotKeyRef?
        if RegisterEventHotKey(2, mods, dlID, GetApplicationEventTarget(), 0, &dlRef) == noErr, let r = dlRef {
            hotKeyRefs.append(r)
            displaysHotkeyRegistered = true
        }
    }

    func stop() {
        for ref in hotKeyRefs {
            UnregisterEventHotKey(ref)
        }
        hotKeyRefs.removeAll()
        pixelHotkeyRegistered = false
        displaysHotkeyRegistered = false
        if let h = handlerRef {
            RemoveEventHandler(h)
            handlerRef = nil
        }
    }
}

@MainActor
final class PixelAppDelegate: NSObject, NSApplicationDelegate, NSPopoverDelegate {
    private var statusItem: NSStatusItem!
    private var popover: NSPopover!
    private var model: PixelModel!
    private var deskLuxModel: DeskLuxViewModel!
    private var ipcServer: PixelIpcServer?
    private var agentServer: PixelAgentServer?
    private var deskLuxAgentServer: DeskLuxAgentServer?
    private var osdController: DeskLuxOsdController!
    private var calibrationStudio: CalibrationStudioController!
    private var hotKeyManager: PixelHotKeyManager!

    private var termSource: DispatchSourceSignal?
    private var intSource: DispatchSourceSignal?
    private var distToggleObserver: NSObjectProtocol?
    private var distCmdObserver: NSObjectProtocol?
    private var distRefreshObserver: NSObjectProtocol?
    private var distOsdObserver: NSObjectProtocol?
    private var distWillApplyObserver: NSObjectProtocol?
    private var distPatchObserver: NSObjectProtocol?
    private var screenParamsObserver: NSObjectProtocol?
    private var screenRefreshWork: DispatchWorkItem?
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
        deskLuxModel = DeskLuxViewModel()
        osdController = DeskLuxOsdController()
        calibrationStudio = CalibrationStudioController()

        model.onMenuBarNeedsUpdate = { [weak self] in
            self?.updateStatusButton()
        }
        deskLuxModel.onMenuBarNeedsUpdate = { [weak self] in
            self?.updateStatusButton()
            self?.deskLuxAgentServer?.broadcastSseStatus()
        }
        deskLuxModel.onOsdRequested = { [weak self] nits, maxNits, detail, title in
            self?.osdController.show(nits: nits, maxNits: maxNits, detail: detail, title: title)
        }
        deskLuxModel.onToggleCalibrationStudio = { [weak self] in
            guard let self else { return }
            self.popover.performClose(nil)
            self.calibrationStudio.toggle(model: self.deskLuxModel)
        }
        deskLuxModel.onBeforeDisplaysOff = { [weak self] in
            self?.popover.performClose(nil)
        }

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let btn = statusItem.button {
            btn.action = #selector(statusBarClicked(_:))
            btn.target = self
            btn.sendAction(on: [.leftMouseUp, .rightMouseUp])
        }

        let hosting = NSHostingController(rootView: PixelPopoverView(model: model, deskLux: deskLuxModel))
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
        hotKeyManager.onTogglePixel = { [weak self] in
            self?.togglePopoverFromTrigger(targetTab: 0)
        }
        hotKeyManager.onToggleDisplays = { [weak self] in
            self?.togglePopoverFromTrigger(targetTab: 1)
        }
        hotKeyManager.start()

        ipcServer = PixelIpcServer { [weak self] cmd in
            guard let self else { return "ERROR: app shutting down" }
            return self.model.handleIpcCommandSync(cmd) { [weak self] in
                Task { @MainActor in
                    self?.togglePopoverFromTrigger(targetTab: 0)
                }
            }
        }

        agentServer = PixelAgentServer(model: model)
        agentServer?.start()

        deskLuxAgentServer = DeskLuxAgentServer(coordinator: deskLuxModel.coordinator) { [weak self] in
            Task { @MainActor in
                await self?.deskLuxModel.refreshAll(showStatus: false)
            }
        }
        deskLuxAgentServer?.start()

        PixelModel.log(
            "[boot] Unified Pixel.app v1.5.0 started pid=\(ProcessInfo.processInfo.processIdentifier) " +
            "hk_p=\(hotKeyManager.pixelHotkeyRegistered) hk_d=\(hotKeyManager.displaysHotkeyRegistered) " +
            "adb=\(model.adbPath) scrcpy=\(model.scrcpyPath) ipc=\(PixelIpcServer.socketPath) " +
            "pixel_mcp=http://127.0.0.1:\(agentServer?.port ?? 18434)/mcp " +
            "desklux_mcp=http://127.0.0.1:\(deskLuxAgentServer?.port ?? 18432)/mcp"
        )

        // Auto-detect display hot-plug / KVM input switching (PG32UCDP moving between Mac and Windows)
        screenParamsObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.screenRefreshWork?.cancel()
                let work = DispatchWorkItem { [weak self] in
                    Task { @MainActor in
                        await self?.deskLuxModel.refreshAll(showStatus: false)
                    }
                }
                self.screenRefreshWork = work
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.65, execute: work)
            }
        }

        let dnc = DistributedNotificationCenter.default()
        distToggleObserver = dnc.addObserver(forName: pixelToggleNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                self?.togglePopoverFromTrigger(targetTab: 0)
            }
        }
        distCmdObserver = dnc.addObserver(forName: DeskLuxNotifications.command, object: nil, queue: .main) { [weak self] note in
            let cmd = (note.object as? String)?.lowercased() ?? "toggle"
            Task { @MainActor in
                guard let self else { return }
                switch cmd {
                case "show":
                    self.showPopover(targetTab: 1)
                case "calibrate":
                    self.popover.performClose(nil)
                    self.calibrationStudio.toggle(model: self.deskLuxModel)
                case "displays-off":
                    self.deskLuxModel.turnOffAllDisplaysKeepAwake()
                default:
                    self.togglePopoverFromTrigger(targetTab: 1)
                }
            }
        }
        distWillApplyObserver = dnc.addObserver(forName: DeskLuxNotifications.willApply, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                self?.deskLuxModel.suppressRetinaFollow(seconds: 2.5)
            }
        }
        distRefreshObserver = dnc.addObserver(forName: DeskLuxNotifications.refresh, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                self?.deskLuxModel.suppressRetinaFollow(seconds: 1.8)
                await self?.deskLuxModel.refreshAll(showStatus: false)
            }
        }
        distPatchObserver = dnc.addObserver(forName: DeskLuxNotifications.patch, object: nil, queue: .main) { [weak self] note in
            let mode = (note.object as? String)?.lowercased() ?? "split"
            Task { @MainActor in
                guard let self else { return }
                self.popover.performClose(nil)
                self.calibrationStudio.applyRemotePatch(mode: mode, model: self.deskLuxModel)
            }
        }
        distOsdObserver = dnc.addObserver(forName: DeskLuxNotifications.osd, object: nil, queue: .main) { [weak self] note in
            guard let payload = note.object as? String else { return }
            let parts = payload.split(separator: "|", maxSplits: 3).map(String.init)
            guard parts.count >= 2, let nits = Double(parts[0]), let maxNits = Double(parts[1]) else { return }
            let detail = parts.count >= 3 ? parts[2] : "Swift · Retina · Legion"
            let title = parts.count >= 4 ? parts[3] : "Desk Brightness"
            Task { @MainActor in
                self?.osdController.show(nits: nits, maxNits: maxNits, detail: detail, title: title)
            }
        }

        signal(SIGTERM, SIG_IGN)
        signal(SIGINT, SIG_IGN)
        let ts = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        ts.setEventHandler { NSApp.terminate(nil) }
        ts.resume()
        termSource = ts

        let isrc = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
        isrc.setEventHandler { NSApp.terminate(nil) }
        isrc.resume()
        intSource = isrc

        // Initial background live query of all 3 displays
        Task {
            await deskLuxModel.refreshAll(showStatus: false)
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        hotKeyManager?.stop()
        deskLuxAgentServer?.stop()
        deskLuxAgentServer = nil
        agentServer?.stop()
        agentServer = nil
        ipcServer?.stop()
        ipcServer = nil
        calibrationStudio?.close(syncPeerOff: true)
        osdController?.hideImmediately()
        removePopoverKeyMonitor()
        screenRefreshWork?.cancel()
        if let o = screenParamsObserver { NotificationCenter.default.removeObserver(o) }
        let dnc = DistributedNotificationCenter.default()
        if let o = distToggleObserver { dnc.removeObserver(o) }
        if let o = distCmdObserver { dnc.removeObserver(o) }
        if let o = distRefreshObserver { dnc.removeObserver(o) }
        if let o = distOsdObserver { dnc.removeObserver(o) }
        if let o = distWillApplyObserver { dnc.removeObserver(o) }
        if let o = distPatchObserver { dnc.removeObserver(o) }
        deskLuxModel?.shutdown()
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
            color = NSColor(calibratedRed: 48.0 / 255.0, green: 209.0 / 255.0, blue: 88.0 / 255.0, alpha: 1.0)
        } else if model.activeMirrorMode != nil {
            symName = "iphone.gen3.radiowaves.left.and.right"
            color = NSColor(calibratedRed: 100.0 / 255.0, green: 210.0 / 255.0, blue: 255.0 / 255.0, alpha: 1.0)
        } else if model.telemetry.connected {
            symName = "iphone.gen3"
            color = nil
        } else {
            symName = "iphone.gen3.slash"
            color = NSColor(calibratedRed: 142.0 / 255.0, green: 142.0 / 255.0, blue: 147.0 / 255.0, alpha: 1.0)
        }

        if let base = NSImage(systemSymbolName: symName, accessibilityDescription: "Pixel & Displays") {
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

        let luxPart = " · \(Int(deskLuxModel.targetNits.rounded()))n"
        if model.telemetry.connected {
            let bat = model.telemetry.batteryLevel >= 0 ? " · \(model.telemetry.batteryLevel)%" : ""
            let mir = model.activeMirrorMode.map { " · \($0.shortLabel)" } ?? ""
            let aud = model.beamAudioStreaming ? " · Beam Audio" : ""
            btn.toolTip = "Pixel (\(model.telemetry.transportLabel))\(bat)\(mir)\(aud)\(luxPart)"
        } else {
            btn.toolTip = "Pixel + Displays\(luxPart) · Pixel Offline (⌃⌥⌘P / D)"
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
            showUnifiedContextMenu()
        } else {
            togglePopoverFromTrigger()
        }
    }

    private func showUnifiedContextMenu() {
        let menu = NSMenu()
        menu.addItem(withTitle: "Open Pixel (⌃⌥⌘P)", action: #selector(openPixelTabMenu), keyEquivalent: "")
        menu.addItem(withTitle: "Open Displays · \(Int(deskLuxModel.targetNits.rounded())) nits (⌃⌥⌘D)", action: #selector(openDisplaysTabMenu), keyEquivalent: "")
        menu.addItem(.separator())

        // Displays (DeskLux) Submenu
        let displaysItem = NSMenuItem(title: "Displays (DeskLux)", action: nil, keyEquivalent: "")
        let sub = NSMenu()
        sub.addItem(withTitle: "Calibration Studio…", action: #selector(menuToggleCalibration), keyEquivalent: "")
        sub.addItem(withTitle: "Turn Off All Displays (Keep Awake)", action: #selector(menuDisplaysOffKeepAwake), keyEquivalent: "")
        sub.addItem(withTitle: "Wake All Displays", action: #selector(menuWakeDisplays), keyEquivalent: "")
        sub.addItem(.separator())
        for item in DeskLuxConfig.orderedPresetKeys {
            let nits = Int((deskLuxModel.config.presetValue(named: item.key) ?? 200).rounded())
            let mi = NSMenuItem(
                title: "Preset: \(item.label) (\(nits) nits)",
                action: #selector(menuPresetDynamic(_:)),
                keyEquivalent: ""
            )
            mi.representedObject = item.key
            sub.addItem(mi)
        }
        sub.addItem(.separator())
        sub.addItem(withTitle: "Match All Displays to Mac XDR (⌃⌥⌘L)", action: #selector(menuSyncFromMac), keyEquivalent: "")
        sub.addItem(withTitle: "Sync All 3 Displays Now", action: #selector(menuSyncAllNow), keyEquivalent: "")
        sub.addItem(withTitle: "Refresh All 3 Displays", action: #selector(menuRefreshDisplays), keyEquivalent: "")
        sub.addItem(withTitle: deskLuxModel.pushConfigButtonLabel, action: #selector(menuPushConfig), keyEquivalent: "")
        for si in sub.items { si.target = self }
        displaysItem.submenu = sub
        menu.addItem(displaysItem)
        menu.addItem(withTitle: "Turn Off All Displays (Keep Awake)", action: #selector(menuDisplaysOffKeepAwake), keyEquivalent: "")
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
            menu.addItem(withTitle: model.deskPresence.sleepMode ? "Exit Bedtime Sleep Mode" : "Bedtime Sleep Mode", action: #selector(toggleDeskSleepModeMenu), keyEquivalent: "")
        }
        menu.addItem(withTitle: model.telemetry.screenOn ? "Sleep / Lock Pixel" : "Wake Pixel", action: #selector(wakeSleepMenu), keyEquivalent: "")
        menu.addItem(withTitle: "Open Termux SSH", action: #selector(termuxSshMenu), keyEquivalent: "")
        menu.addItem(withTitle: "Reconnect Wireless ADB", action: #selector(reconnectMenu), keyEquivalent: "")
        menu.addItem(withTitle: "Check for Updates", action: #selector(checkUpdatesMenu), keyEquivalent: "")
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit Pixel & Displays", action: #selector(quitMenu), keyEquivalent: "q")

        for item in menu.items {
            if item.submenu == nil { item.target = self }
        }
        statusItem.menu = menu
        statusItem.button?.performClick(nil)
        statusItem.menu = nil
    }

    private func togglePopoverFromTrigger(targetTab: Int? = nil) {
        if popover.isShown {
            if let tab = targetTab, model.selectedTab != tab {
                model.selectedTab = tab
                if tab == 1 {
                    Task { await deskLuxModel.refreshAll(showStatus: false) }
                }
                return
            }
            popover.performClose(nil)
        } else {
            showPopover(targetTab: targetTab)
        }
    }

    private func showPopover(targetTab: Int? = nil) {
        guard let btn = statusItem.button else { return }
        if let tab = targetTab {
            model.selectedTab = tab
        }
        model.setPopoverVisible(true)
        popover.contentSize = PixelPopoverView.popoverSize
        popover.show(relativeTo: btn.bounds, of: btn, preferredEdge: .minY)
        NSApp.activate(ignoringOtherApps: true)
        installPopoverKeyMonitor()
        if model.selectedTab == 1 {
            Task { await deskLuxModel.refreshAll(showStatus: false) }
        }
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
                    Task { await self.deskLuxModel.refreshAll(showStatus: false) }
                    return nil
                } else if ch == "3" {
                    self.model.selectedTab = 2
                    return nil
                } else if ch == "r" {
                    if self.model.selectedTab == 1 {
                        Task { await self.deskLuxModel.refreshAll(showStatus: true) }
                    } else {
                        self.model.reconnectWirelessADB()
                    }
                    return nil
                }
            }
            if self.model.selectedTab == 1 && mods.isEmpty {
                if event.keyCode == 27 || event.keyCode == 78 {
                    self.deskLuxModel.stepBrightness(delta: -1, showOsd: true)
                    return nil
                } else if event.keyCode == 24 || event.keyCode == 69 {
                    self.deskLuxModel.stepBrightness(delta: 1, showOsd: true)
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

    @objc private func openPixelTabMenu() { showPopover(targetTab: 0) }
    @objc private func openDisplaysTabMenu() { showPopover(targetTab: 1) }
    @objc private func menuToggleCalibration() { popover.performClose(nil); calibrationStudio.toggle(model: deskLuxModel) }
    @objc private func menuDisplaysOffKeepAwake() { deskLuxModel.turnOffAllDisplaysKeepAwake() }
    @objc private func menuWakeDisplays() { deskLuxModel.wakeAllDisplays() }
    @objc private func menuPresetDynamic(_ sender: NSMenuItem) {
        if let key = sender.representedObject as? String {
            deskLuxModel.applyPreset(key)
        }
    }
    @objc private func menuSyncFromMac() { deskLuxModel.syncFromCurrentRetina() }
    @objc private func menuSyncAllNow() { deskLuxModel.applyTargetImmediately(deskLuxModel.targetNits, showOsd: true, title: "Synced All Displays") }
    @objc private func menuRefreshDisplays() { Task { await deskLuxModel.refreshAll(showStatus: true) } }
    @objc private func menuPushConfig() { Task { await deskLuxModel.pushConfigToLegion() } }

    @objc private func mirrorOffMenu() { model.startMirror(mode: .screenOff) }
    @objc private func mirrorOnMenu() { model.startMirror(mode: .screenOn) }
    @objc private func flexMenu() { model.startMirror(mode: .flexDisplay) }
    @objc private func webcamMenu() { model.startMirror(mode: .webcam) }
    @objc private func stopMirrorMenu() { model.stopMirror() }
    @objc private func toggleBeamAudioMenu() { model.toggleBeamAudio() }
    @objc private func jumpCursorMenu() { model.jumpCursorToPixel() }
    @objc private func toggleDeskPresenceMenu() { model.toggleDeskPresencePause() }
    @objc private func toggleDeskSleepModeMenu() { model.toggleDeskPresenceSleepMode() }
    @objc private func wakeSleepMenu() { model.toggleWakeSleep() }
    @objc private func termuxSshMenu() { model.openTermuxSsh() }
    @objc private func reconnectMenu() { model.reconnectWirelessADB() }
    @objc private func checkUpdatesMenu() { model.checkForUpdates() }
    @objc private func quitMenu() {
        NSApp.terminate(nil)
    }
}

// 0. Unified DeskLux CLI fast-path (`pixel desk <status|set|step|preset|sync|calibrate|displays-off|...>`)
if let deskExit = DeskLuxCLI.tryRunDeskSubcommand(args: CommandLine.arguments) {
    exit(deskExit)
}

// 1. Pixel CLI fast-path
let cliArgs = Array(CommandLine.arguments.dropFirst())
if PixelIpcServer.isCliInvocation(cliArgs) {
    let exitCode = PixelIpcServer.runCli(cliArgs)
    if exitCode != -100 {
        exit(exitCode)
    }
}

MainActor.assumeIsolated {
    let app = NSApplication.shared
    let delegate = PixelAppDelegate()
    app.delegate = delegate
    app.run()
}
