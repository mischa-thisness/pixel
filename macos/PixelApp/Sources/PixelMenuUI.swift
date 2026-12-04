import SwiftUI
import AppKit

// Shared Dark Glass Design Tokens — 1:1 matched with PixelWin (Windows 11)
private enum PixelTheme {
    static let surfaceBg      = Color(red: 0.071, green: 0.086, blue: 0.118) // #12161E
    static let cardBg         = Color.white.opacity(0.055)
    static let cardBorder     = Color.white.opacity(0.095)
    static let pillBg         = Color.white.opacity(0.095)
    static let pillBorder     = Color.white.opacity(0.08)
    static let tabTrackBg     = Color.white.opacity(0.075)
    static let tabActiveBg    = Color.white.opacity(0.16)
    static let divider        = Color.white.opacity(0.11)

    static let textPrimary    = Color(red: 0.961, green: 0.969, blue: 0.980) // #F5F7FA
    static let textSecondary  = Color(red: 0.651, green: 0.690, blue: 0.745) // #A6B0BE

    static let accentBlue     = Color(red: 0.039, green: 0.518, blue: 1.000) // #0A84FF
    static let cyan           = Color(red: 0.392, green: 0.824, blue: 1.000) // #64D2FF
    static let cyanSoft       = Color(red: 0.392, green: 0.824, blue: 1.000).opacity(0.17)
    static let green          = Color(red: 0.188, green: 0.820, blue: 0.345) // #30D158
    static let greenSoft      = Color(red: 0.188, green: 0.820, blue: 0.345).opacity(0.17)
    static let amber          = Color(red: 1.000, green: 0.624, blue: 0.039) // #FF9F0A
    static let amberSoft      = Color(red: 1.000, green: 0.624, blue: 0.039).opacity(0.18)
    static let danger         = Color(red: 1.000, green: 0.271, blue: 0.227) // #FF453A
    static let dangerSoft     = Color(red: 1.000, green: 0.271, blue: 0.227).opacity(0.19)
}

private struct PixelButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        HoverBody(configuration: configuration)
    }

    private final class HoverBox: ObservableObject {
        @Published var hovered = false
    }

    private struct HoverBody: View {
        let configuration: Configuration
        @StateObject private var box = HoverBox()
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            configuration.label
                .opacity(!isEnabled ? 0.42 : (configuration.isPressed ? 0.68 : (box.hovered ? 0.86 : 1.0)))
                .animation(.easeOut(duration: 0.1), value: configuration.isPressed)
                .onHover { box.hovered = $0 }
        }
    }
}

struct PixelPopoverView: View {
    @ObservedObject var model: PixelModel
    @ObservedObject var deskLux: DeskLuxViewModel

    static let popoverSize = NSSize(width: 400, height: 708)

    var body: some View {
        VStack(spacing: 0) {
            headerBar
            Rectangle().fill(PixelTheme.divider).frame(height: 1)

            // Custom Capsule Segmented Tabs (1:1 identical across macOS & Windows)
            segmentedTabBar
                .padding(.horizontal, 14)
                .padding(.top, 10)
                .padding(.bottom, 8)

            // Dismissible Status Banner
            if let banner = model.lastBanner, !banner.isEmpty {
                bannerView(banner)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 8)
            }

            ScrollView(.vertical, showsIndicators: true) {
                VStack(spacing: 8) {
                    if model.selectedTab == 0 {
                        controlTab
                    } else if model.selectedTab == 1 {
                        DeskLuxPanelView(model: deskLux)
                    } else {
                        notificationsTab
                    }
                }
                .padding(.horizontal, 14)
                .padding(.top, 1)
                .padding(.bottom, 12)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Rectangle().fill(PixelTheme.divider).frame(height: 1)
            footerBar
        }
        .frame(width: Self.popoverSize.width, height: Self.popoverSize.height)
        .background(PixelTheme.surfaceBg)
        .foregroundColor(PixelTheme.textPrimary)
    }

    // MARK: - Header

    private var statusColor: Color {
        if model.activeMirrorMode != nil { return PixelTheme.cyan }
        if model.beamAudioStreaming || model.telemetry.connected { return PixelTheme.green }
        return PixelTheme.amber
    }

    private var statusSymbolName: String {
        if model.activeMirrorMode != nil { return "iphone.gen3.radiowaves.left.and.right" }
        if model.beamAudioStreaming { return "hifispeaker.fill" }
        if model.telemetry.connected { return "iphone.gen3" }
        return "iphone.gen3.slash"
    }

    private var headerBar: some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(statusColor.opacity(0.18))
                    .frame(width: 34, height: 34)
                Image(systemName: statusSymbolName)
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(statusColor)
            }

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text("Pixel 10 Pro XL")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(PixelTheme.textPrimary)
                    Text(model.telemetry.transportLabel.uppercased())
                        .font(.system(size: 9.2, weight: .bold))
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(statusColor.opacity(0.18))
                        .foregroundColor(statusColor)
                        .clipShape(Capsule())
                }
                if model.telemetry.connected {
                    let bat = model.telemetry.batteryLevel >= 0 ? "\(model.telemetry.batteryLevel)%" : "--"
                    let chg = model.telemetry.chargingLabel.isEmpty ? "" : " ⚡\(model.telemetry.chargingLabel)"
                    let tmp = model.telemetry.tempC > 0 ? String(format: " · %.1f°C", model.telemetry.tempC) : ""
                    let scr = model.telemetry.screenOn ? " · Awake" : " · Sleep"
                    let lck = model.telemetry.locked ? " · Locked" : " · Unlocked"
                    Text("\(bat)\(chg)\(tmp)\(scr)\(lck)")
                        .font(.system(size: 9.8, design: .monospaced))
                        .foregroundColor(PixelTheme.textSecondary)
                        .lineLimit(1)
                } else {
                    Text("Click Reconnect to scan USB, LAN & Tailscale")
                        .font(.system(size: 10.5))
                        .foregroundColor(PixelTheme.textSecondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 4)

            Button {
                model.reconnectWirelessADB()
            } label: {
                Group {
                    if model.busyMessage != nil {
                        ProgressView().controlSize(.small).scaleEffect(0.75)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(PixelTheme.textPrimary)
                    }
                }
                .frame(width: 30, height: 28)
                .background(PixelTheme.pillBg)
                .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(PixelTheme.pillBorder, lineWidth: 1))
                .cornerRadius(8)
            }
            .buttonStyle(PixelButtonStyle())
            .disabled(!model.canReconnect)
            .help("Reconnect ADB (USB → LAN mDNS → Tailscale) · ⌘R")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    // MARK: - Segmented Tabs

    private var notificationsTabTitle: String {
        let c = model.telemetry.notifications.count
        return c > 0 ? "Alerts (\(c))" : "Alerts"
    }

    private var segmentedTabBar: some View {
        HStack(spacing: 3) {
            tabPill(title: "Pixel", tag: 0)
            tabPill(title: "Displays", tag: 1)
            tabPill(title: notificationsTabTitle, tag: 2)
        }
        .padding(3)
        .background(PixelTheme.tabTrackBg)
        .cornerRadius(9)
    }

    private func tabPill(title: String, tag: Int) -> some View {
        let active = model.selectedTab == tag
        return Button {
            model.selectedTab = tag
            if tag == 1 {
                Task { await deskLux.refreshAll(showStatus: false) }
            }
        } label: {
            Text(title)
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundColor(active ? PixelTheme.textPrimary : PixelTheme.textSecondary)
                .frame(maxWidth: .infinity)
                .frame(height: 26)
                .background(active ? PixelTheme.tabActiveBg : Color.clear)
                .cornerRadius(7)
                .contentShape(Rectangle())
        }
        .buttonStyle(PixelButtonStyle())
    }

    // MARK: - Banner

    private func bannerView(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 7) {
            Image(systemName: "info.circle.fill")
                .font(.system(size: 11.5))
                .foregroundColor(PixelTheme.cyan)
                .padding(.top, 1)
            Text(text)
                .font(.system(size: 10.6))
                .foregroundColor(PixelTheme.textPrimary)
                .lineLimit(3)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 2)
            Button {
                model.lastBanner = nil
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 9.5, weight: .bold))
                    .foregroundColor(PixelTheme.textSecondary)
                    .frame(width: 18, height: 18)
            }
            .buttonStyle(PixelButtonStyle())
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .background(PixelTheme.cyanSoft)
        .cornerRadius(8)
    }

    // MARK: - Tab 0: Control

    private func codecPill(label: String, tag: String) -> some View {
        let active = model.selectedCodec == tag
        return Button {
            model.setCodec(tag)
        } label: {
            Text(label)
                .font(.system(size: 9.2, weight: .bold))
                .foregroundColor(active ? PixelTheme.cyan : PixelTheme.textSecondary)
                .padding(.horizontal, 7)
                .padding(.vertical, 2)
                .background(active ? PixelTheme.cyanSoft : Color.white.opacity(0.06))
                .cornerRadius(5)
        }
        .buttonStyle(PixelButtonStyle())
        .help("Flicker-Free OpenGL · \(label)")
    }

    private var controlTab: some View {
        VStack(spacing: 8) {
            // Card 1: Mirroring (1:1 codec picker parity with Windows PixelWin; OpenGL flicker-free backend)
            sectionCard(title: "Flicker-Free Mirroring", icon: "display", trailing: {
                HStack(spacing: 3) {
                    codecPill(label: "AV1", tag: "av1")
                    codecPill(label: "H.265", tag: "h265")
                    codecPill(label: "H.264", tag: "h264")
                }
            }) {
                HStack(spacing: 7) {
                    let isOffActive = model.activeMirrorMode == .screenOff
                    actionButton(
                        title: isOffActive ? "Stop Mirror" : "Mirror (Screen Off)",
                        icon: isOffActive ? "stop.fill" : "iphone.gen3.slash",
                        bg: isOffActive ? PixelTheme.danger : PixelTheme.accentBlue,
                        fg: .white,
                        height: 31
                    ) {
                        if isOffActive { model.stopMirror() } else { model.startMirror(mode: .screenOff) }
                    }
                    .frame(maxWidth: .infinity)

                    let isOnActive = model.activeMirrorMode == .screenOn
                    actionButton(
                        title: isOnActive ? "Stop" : "Screen On",
                        icon: isOnActive ? "stop.fill" : "iphone.gen3",
                        bg: isOnActive ? PixelTheme.dangerSoft : PixelTheme.pillBg,
                        fg: isOnActive ? PixelTheme.danger : PixelTheme.textPrimary,
                        height: 31
                    ) {
                        if isOnActive { model.stopMirror() } else { model.startMirror(mode: .screenOn) }
                    }
                    .frame(width: 118)
                }

                HStack(spacing: 7) {
                    let isFlexActive = model.activeMirrorMode == .flexDisplay
                    actionButton(
                        title: isFlexActive ? "Stop Flex" : "Flex Display",
                        icon: isFlexActive ? "stop.fill" : "macwindow.on.rectangle",
                        bg: isFlexActive ? PixelTheme.dangerSoft : PixelTheme.pillBg,
                        fg: isFlexActive ? PixelTheme.danger : PixelTheme.textPrimary,
                        height: 29
                    ) {
                        if isFlexActive { model.stopMirror() } else { model.startMirror(mode: .flexDisplay) }
                    }
                    .frame(maxWidth: .infinity)

                    let isCamActive = model.activeMirrorMode == .webcam
                    actionButton(
                        title: isCamActive ? "Stop Cam" : "1080p60 Cam",
                        icon: isCamActive ? "stop.fill" : "camera.fill",
                        bg: isCamActive ? PixelTheme.dangerSoft : PixelTheme.pillBg,
                        fg: isCamActive ? PixelTheme.danger : PixelTheme.textPrimary,
                        height: 29
                    ) {
                        if isCamActive { model.stopMirror() } else { model.startMirror(mode: .webcam) }
                    }
                    .frame(maxWidth: .infinity)
                }

                HStack {
                    Text("Forward Pixel audio inside mirror window")
                        .font(.system(size: 10.8))
                        .foregroundColor(model.beamAudioStreaming ? PixelTheme.textSecondary.opacity(0.6) : PixelTheme.textSecondary)
                    Spacer()
                    Toggle("", isOn: $model.mirrorIncludesAudio)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                        .disabled(model.beamAudioStreaming)
                }
                .padding(.top, 2)

                if model.beamAudioStreaming {
                    Text("Audio routed via Beam native mixer (mirror audio auto-muted).")
                        .font(.system(size: 9.8))
                        .foregroundColor(PixelTheme.green)
                } else {
                    Text("Tip: Press ⌥O / ⌥⇧O in mirror window to toggle Pixel OLED live.")
                        .font(.system(size: 9.8))
                        .foregroundColor(PixelTheme.textSecondary)
                }
            }

            // Card 2: WarpKM Direct Cursor
            sectionCard(title: "WarpKM Direct Cursor", icon: "cursorarrow.motionlines", trailing: {
                Text("No Mirror Needed")
                    .font(.system(size: 9.2, weight: .medium))
                    .foregroundColor(PixelTheme.textSecondary.opacity(0.8))
            }) {
                HStack(spacing: 7) {
                    Circle()
                        .fill(model.telemetry.warpPeerRunning ? PixelTheme.green : PixelTheme.textSecondary.opacity(0.4))
                        .frame(width: 7, height: 7)
                    Text(model.telemetry.warpPeerRunning
                         ? "UHID Mouse & Keyboard active on Pixel (UDP :48890)"
                         : "Pixel UHID peer not running")
                        .font(.system(size: 10.6))
                        .foregroundColor(PixelTheme.textSecondary)
                        .lineLimit(1)
                    Spacer()
                }
                HStack(spacing: 7) {
                    actionButton(
                        title: "Warp Cursor to Pixel",
                        icon: "cursorarrow.click.2",
                        bg: PixelTheme.cyanSoft,
                        fg: PixelTheme.cyan,
                        height: 29
                    ) {
                        model.jumpCursorToPixel()
                    }
                    .frame(maxWidth: .infinity)

                    actionButton(
                        title: "Restart Peer",
                        icon: "bolt.fill",
                        bg: PixelTheme.pillBg,
                        fg: PixelTheme.textPrimary,
                        height: 29
                    ) {
                        model.startWarpPeer()
                    }
                    .frame(width: 118)
                }
            }

            // Card 3: DeskPresence BLE Proximity & Bedtime Sleep Mode
            sectionCard(title: "DeskPresence BLE Proximity", icon: "wave.3.right.circle.fill") {
                HStack(spacing: 7) {
                    Circle()
                        .fill(model.deskPresence.sleepMode
                              ? PixelTheme.amber
                              : (model.deskPresence.running && model.deskPresence.enabled
                                 ? (model.deskPresence.pixelSeen ? PixelTheme.green : PixelTheme.amber)
                                 : PixelTheme.textSecondary.opacity(0.4)))
                        .frame(width: 7, height: 7)
                    if model.deskPresence.sleepMode {
                        Text("Sleep Mode ON · Displays dark & muted")
                            .font(.system(size: 10.6))
                            .foregroundColor(PixelTheme.amber)
                    } else if !model.deskPresence.running {
                        Text("DeskPresence daemon offline")
                            .font(.system(size: 10.6))
                            .foregroundColor(PixelTheme.textSecondary)
                    } else if !model.deskPresence.enabled {
                        Text("Paused (auto-lock & wake suspended)")
                            .font(.system(size: 10.6))
                            .foregroundColor(PixelTheme.amber)
                    } else if model.deskPresence.pixelSeen {
                        let dock = model.deskPresence.pixelDocked ? "Wireless Dock" : "Off Dock"
                        Text(String(format: "Pixel %.0f dBm · %@", model.deskPresence.pixelRssi, dock))
                            .font(.system(size: 10.6, design: .monospaced))
                            .foregroundColor(PixelTheme.textPrimary)
                    } else {
                        Text("Scanning for signed Pixel BLE beacon…")
                            .font(.system(size: 10.6))
                            .foregroundColor(PixelTheme.textSecondary)
                    }
                    Spacer()
                    Button {
                        model.toggleDeskPresencePause()
                    } label: {
                        Text(model.deskPresence.enabled ? "Pause" : "Resume")
                            .font(.system(size: 10.2, weight: .semibold))
                            .foregroundColor(PixelTheme.textPrimary)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 4)
                            .background(PixelTheme.pillBg)
                            .overlay(RoundedRectangle(cornerRadius: 6, style: .continuous).stroke(PixelTheme.pillBorder, lineWidth: 1))
                            .cornerRadius(6)
                    }
                    .buttonStyle(PixelButtonStyle())
                }

                let sleeping = model.deskPresence.sleepMode
                actionButton(
                    title: sleeping ? "Wake Desk (Exit Sleep Mode)" : "Bedtime Sleep Mode",
                    icon: sleeping ? "sun.max.fill" : "moon.fill",
                    bg: sleeping ? PixelTheme.amberSoft : PixelTheme.pillBg,
                    fg: sleeping ? PixelTheme.amber : PixelTheme.textPrimary,
                    height: 28,
                    fontSize: 11.2
                ) {
                    model.toggleDeskPresenceSleepMode()
                }
                .frame(maxWidth: .infinity)
                .help("Mute audio & keep displays dark across desk until woken")
            }

            // Card 4: Quick Actions
            sectionCard(title: "Quick Actions", icon: "wand.and.stars") {
                HStack(spacing: 7) {
                    let lbl = model.beamAudioStreaming
                        ? "Stop Beam Audio"
                        : (model.beamAudioConnecting ? "Connecting Beam…" : "Stream → Beam")
                    let sym = model.beamAudioStreaming ? "speaker.slash.fill" : "hifispeaker.fill"
                    actionButton(
                        title: lbl,
                        icon: sym,
                        bg: model.beamAudioStreaming ? PixelTheme.amberSoft : PixelTheme.greenSoft,
                        fg: model.beamAudioStreaming ? PixelTheme.amber : PixelTheme.green,
                        height: 29
                    ) {
                        model.toggleBeamAudio()
                    }
                    .frame(maxWidth: .infinity)

                    actionButton(
                        title: model.telemetry.screenOn ? "Sleep" : "Wake",
                        icon: model.telemetry.screenOn ? "moon.fill" : "sun.max.fill",
                        bg: PixelTheme.pillBg,
                        fg: PixelTheme.textPrimary,
                        height: 29
                    ) {
                        model.toggleWakeSleep()
                    }
                    .frame(width: 96)
                }

                Text(model.beamAudioStreaming
                     ? "Active in Beam (\(model.beamAudioRoute.isEmpty ? "48kHz PCM" : model.beamAudioRoute)) · Mix/mute/dup in Beam → Link"
                     : "Pixel audio mix, mute, buffer & speaker-dup live in Beam → Link.")
                    .font(.system(size: 9.6))
                    .foregroundColor(PixelTheme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                // Device Keys Row (Lock / Vol- / Vol+ / Termux SSH)
                HStack(spacing: 6) {
                    actionButton(title: "Lock", icon: "lock.fill", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 27, fontSize: 10.6) {
                        model.lockPixel()
                    }
                    actionButton(title: "Vol −", icon: "speaker.wave.1.fill", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 27, fontSize: 10.6) {
                        model.volumeDown()
                    }
                    actionButton(title: "Vol +", icon: "speaker.wave.3.fill", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 27, fontSize: 10.6) {
                        model.volumeUp()
                    }
                    actionButton(title: "Termux", icon: "terminal.fill", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 27, fontSize: 10.6) {
                        model.openTermuxSsh()
                    }
                    .help("Open Termux SSH session (:8022)")
                }

                // Clipboard Sync Row
                HStack(spacing: 7) {
                    actionButton(title: "Mac → Pixel Clip", icon: "doc.on.clipboard", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 28, fontSize: 11) {
                        model.pushClipboardToPixel()
                    }
                    actionButton(title: "Pixel → Mac Clip", icon: "arrow.down.doc", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary, height: 28, fontSize: 11) {
                        model.pullClipboardFromPixel()
                    }
                }

                Rectangle().fill(PixelTheme.divider).frame(height: 1).padding(.vertical, 2)

                HStack {
                    Text("Start Pixel at Login")
                        .font(.system(size: 10.8))
                        .foregroundColor(PixelTheme.textSecondary)
                    Spacer()
                    Toggle("", isOn: $model.startAtLogin)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                }

                HStack {
                    Text("Auto-Update from GitHub")
                        .font(.system(size: 10.8))
                        .foregroundColor(PixelTheme.textSecondary)
                    Spacer()
                    Toggle("", isOn: $model.autoUpdateEnabled)
                        .labelsHidden()
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                }
            }
        }
    }

    // MARK: - Tab 1: Live Notifications

    private var notificationsTab: some View {
        VStack(spacing: 8) {
            sectionCard(title: model.notificationsCardTitle, icon: "bell.badge.fill", trailing: {
                Button {
                    model.refreshStatus(autoConnect: true)
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 9.5, weight: .semibold))
                        Text("Refresh")
                            .font(.system(size: 10, weight: .semibold))
                    }
                    .foregroundColor(PixelTheme.textPrimary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(PixelTheme.pillBg)
                    .cornerRadius(6)
                }
                .buttonStyle(PixelButtonStyle())
            }) {
                if model.telemetry.notifications.isEmpty {
                    let emptyText = model.telemetry.connected
                        ? "No active notifications."
                        : (model.unredactedNotifications
                           ? "Connect Pixel to view unredacted notifications."
                           : "Connect Pixel to view notifications.")
                    Text(emptyText)
                        .font(.system(size: 11))
                        .foregroundColor(PixelTheme.textSecondary)
                        .padding(.vertical, 8)
                } else {
                    ForEach(model.telemetry.notifications) { item in
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 4) {
                                Text(item.appUpper)
                                    .font(.system(size: 9.2, weight: .bold, design: .monospaced))
                                    .foregroundColor(PixelTheme.cyan)
                                    .lineLimit(1)
                                Spacer(minLength: 4)
                                miniNotifBtn("Copy", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary) {
                                    model.copyNotification(item)
                                }
                                if !item.package.isEmpty {
                                    miniNotifBtn("Open", bg: PixelTheme.pillBg, fg: PixelTheme.textPrimary) {
                                        model.openNotificationApp(item)
                                    }
                                }
                                if item.canDismiss {
                                    miniNotifBtn("Dismiss", bg: PixelTheme.dangerSoft, fg: PixelTheme.danger) {
                                        model.dismissNotification(item)
                                    }
                                }
                            }
                            Text(item.title)
                                .font(.system(size: 11.6, weight: .semibold))
                                .foregroundColor(PixelTheme.textPrimary)
                                .lineLimit(2)
                            if !item.text.isEmpty {
                                Text(item.text)
                                    .font(.system(size: 10.6))
                                    .foregroundColor(PixelTheme.textSecondary)
                                    .lineLimit(3)
                            }
                        }
                        .padding(9)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color.white.opacity(0.05))
                        .cornerRadius(8)
                    }
                }
            }
        }
    }

    private func miniNotifBtn(_ label: String, bg: Color, fg: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 9.5, weight: .semibold))
                .foregroundColor(fg)
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(bg)
                .cornerRadius(5)
        }
        .buttonStyle(PixelButtonStyle())
    }

    // MARK: - Footer

    private var footerBar: some View {
        HStack(spacing: 8) {
            if let busy = model.busyMessage {
                Text(busy)
                    .font(.system(size: 10.2))
                    .foregroundColor(PixelTheme.cyan)
                    .lineLimit(1)
            } else if model.selectedTab == 1 && !deskLux.statusMessage.isEmpty {
                Text(deskLux.statusMessage)
                    .font(.system(size: 10))
                    .foregroundColor(PixelTheme.textSecondary)
                    .lineLimit(1)
            } else {
                let left = model.telemetry.serial.isEmpty ? "Pixel + DeskLux · ⌃⌥⌘P / D" : "\(model.telemetry.serial) · ⌃⌥⌘P / D"
                Text(left)
                    .font(.system(size: 10, design: .monospaced))
                    .foregroundColor(PixelTheme.textSecondary)
                    .lineLimit(1)
            }
            Spacer()
            Button {
                model.mediaPlayPause()
            } label: {
                Image(systemName: "playpause.fill")
                    .font(.system(size: 10.5, weight: .medium))
                    .foregroundColor(PixelTheme.textPrimary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(PixelTheme.pillBg)
                    .cornerRadius(6)
            }
            .buttonStyle(PixelButtonStyle())
            .help("Play / Pause Pixel Media")

            Button("Quit") {
                model.shutdown()
                NSApp.terminate(nil)
            }
            .buttonStyle(PixelButtonStyle())
            .font(.system(size: 11, weight: .medium))
            .foregroundColor(PixelTheme.textSecondary)
            .padding(.horizontal, 4)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
    }

    // MARK: - Shared Card & Button Builders

    private func actionButton(
        title: String,
        icon: String,
        bg: Color,
        fg: Color,
        height: CGFloat,
        fontSize: CGFloat = 11.4,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.system(size: fontSize - 0.4, weight: .semibold))
                Text(title)
                    .font(.system(size: fontSize, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundColor(fg)
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background(bg)
            .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(PixelTheme.pillBorder, lineWidth: 0.75))
            .cornerRadius(8)
            .contentShape(Rectangle())
        }
        .buttonStyle(PixelButtonStyle())
    }

    private func sectionCard<Content: View>(
        title: String,
        icon: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        sectionCard(title: title, icon: icon, trailing: { EmptyView() }, content: content)
    }

    private func sectionCard<Trailing: View, Content: View>(
        title: String,
        icon: String,
        @ViewBuilder trailing: () -> Trailing,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(PixelTheme.cyan)
                Text(title)
                    .font(.system(size: 11.4, weight: .semibold))
                    .foregroundColor(PixelTheme.textSecondary)
                Spacer(minLength: 4)
                trailing()
            }
            content()
        }
        .padding(11)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(PixelTheme.cardBg)
        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(PixelTheme.cardBorder, lineWidth: 1))
        .cornerRadius(10)
    }
}
