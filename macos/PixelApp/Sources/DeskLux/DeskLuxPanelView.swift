import AppKit
import SwiftUI

/// Custom smooth tactile luminance slider matching PixelWin's high-contrast track & glowing thumb.
struct LuxSlider: View {
    @Binding var value: Double
    let range: ClosedRange<Double>
    let accent: Color

    private var normalized: CGFloat {
        let span = max(0.0001, range.upperBound - range.lowerBound)
        return CGFloat(min(max((value - range.lowerBound) / span, 0.0), 1.0))
    }

    var body: some View {
        GeometryReader { geo in
            let w = max(1, geo.size.width)
            let thumbDiameter: CGFloat = 15
            let usable = max(1, w - thumbDiameter)
            let fillW = thumbDiameter / 2.0 + usable * normalized

            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.white.opacity(0.18))
                    .frame(height: 5)

                Capsule()
                    .fill(accent)
                    .frame(width: max(5, fillW), height: 5)

                Circle()
                    .fill(Color.white)
                    .overlay(Circle().stroke(Color.black.opacity(0.28), lineWidth: 1))
                    .shadow(color: .black.opacity(0.35), radius: 2, x: 0, y: 1)
                    .frame(width: thumbDiameter, height: thumbDiameter)
                    .offset(x: usable * normalized)
            }
            .frame(height: 20)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { drag in
                        let frac = min(max((drag.location.x - thumbDiameter / 2.0) / usable, 0.0), 1.0)
                        let mapped = range.lowerBound + Double(frac) * (range.upperBound - range.lowerBound)
                        value = mapped.rounded()
                    }
            )
        }
        .frame(height: 20)
    }
}

/// Embedded Displays (DeskLux 3-Display Nits Sync) panel inside unified Pixel.app — 1:1 parity with PixelWin.
struct DeskLuxPanelView: View {
    @ObservedObject var model: DeskLuxViewModel

    private let cardBg = Color.white.opacity(0.055)
    private let cardBorder = Color.white.opacity(0.095)
    private let pillBg = Color.white.opacity(0.095)
    private let tabTrackBg = Color.white.opacity(0.075)
    private let tabActiveBg = Color.white.opacity(0.16)
    private let gold = Color(red: 1.0, green: 0.72, blue: 0.30)
    private let cyan = Color(red: 0.392, green: 0.824, blue: 1.0)
    private let green = Color(red: 0.188, green: 0.820, blue: 0.345)
    private let violet = Color(red: 0.65, green: 0.55, blue: 0.98)
    private let coral = Color(red: 1.0, green: 0.42, blue: 0.42)
    private let textPrimary = Color(red: 0.961, green: 0.969, blue: 0.980)
    private let textSecondary = Color(red: 0.651, green: 0.690, blue: 0.745)

    var body: some View {
        VStack(spacing: 8) {
            // Compact Header Strip: Control | Calibrate sub-switch + Refresh + Peer Pill
            HStack(spacing: 6) {
                HStack(spacing: 2) {
                    subTabPill(title: "Control", index: 0)
                    subTabPill(title: "Calibrate", index: 1)
                }
                .padding(2)
                .background(tabTrackBg)
                .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))

                Spacer(minLength: 4)

                Button {
                    Task { await model.refreshAll(showStatus: true) }
                } label: {
                    if model.isRefreshing {
                        ProgressView()
                            .scaleEffect(0.55)
                            .frame(width: 24, height: 22)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(textPrimary)
                            .frame(width: 24, height: 22)
                    }
                }
                .buttonStyle(.plain)
                .background(pillBg)
                .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                .help("Refresh all 3 displays")

                let pillColor: Color = !model.syncPeer ? textSecondary : (model.legionOnline ? green : coral)
                Button {
                    Task { await model.refreshAll(showStatus: true) }
                } label: {
                    Text(model.legionHeaderPillText)
                        .font(.system(size: 9.8, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                        .foregroundColor(pillColor)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3.5)
                        .background(pillColor.opacity(0.17))
                        .clipShape(Capsule())
                }
                .buttonStyle(.plain)
                .help("Click to reconnect & refresh peer status")
            }

            if model.activeTab == 0 {
                controlSubTab
            } else {
                calibrateSubTab
            }
        }
    }

    private func subTabPill(title: String, index: Int) -> some View {
        let active = model.activeTab == index
        return Button {
            model.activeTab = index
        } label: {
            Text(title)
                .font(.system(size: 10.5, weight: .semibold))
                .foregroundColor(active ? textPrimary : textSecondary)
                .padding(.horizontal, 9)
                .padding(.vertical, 3.5)
                .background(active ? tabActiveBg : Color.clear)
                .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Control Sub-Tab

    private var controlSubTab: some View {
        VStack(spacing: 8) {
            // Master Unified Luminance Card
            VStack(spacing: 7) {
                HStack {
                    Text("ALL DISPLAYS · TARGET LUMINANCE")
                        .font(.system(size: 9.8, weight: .bold))
                        .foregroundColor(textSecondary)
                    Spacer()
                    Text("\(Int(model.targetNits.rounded())) nits")
                        .font(.system(size: 15.5, weight: .bold, design: .rounded))
                        .monospacedDigit()
                        .foregroundColor(gold)
                }

                HStack(spacing: 7) {
                    stepMiniButton(symbol: "minus") { model.stepBrightness(delta: -1, showOsd: true) }
                    LuxSlider(
                        value: Binding(
                            get: { model.targetNits },
                            set: { model.onMasterSliderChanged($0) }
                        ),
                        range: 15...model.masterMaxNits,
                        accent: gold
                    )
                    stepMiniButton(symbol: "plus") { model.stepBrightness(delta: 1, showOsd: true) }
                }

                // 6 Quick Preset Buttons
                HStack(spacing: 4) {
                    ForEach(DeskLuxConfig.orderedPresetKeys) { item in
                        let val = Int((model.config.presetValue(named: item.key) ?? 200).rounded())
                        let isActive = abs(model.targetNits - Double(val)) <= 2.5
                        let isMatch = item.key == "match"
                        Button {
                            model.applyPreset(item.key)
                        } label: {
                            VStack(spacing: 1) {
                                Text(item.label)
                                    .font(.system(size: 10, weight: .semibold))
                                Text("\(val)")
                                    .font(.system(size: 9, weight: .medium, design: .rounded))
                                    .monospacedDigit()
                                    .opacity(0.82)
                            }
                            .foregroundColor((isActive || isMatch) ? gold : textPrimary)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 4.5)
                            .background(
                                isActive
                                    ? gold.opacity(0.28)
                                    : (isMatch ? gold.opacity(0.15) : pillBg)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .strokeBorder(isActive ? gold.opacity(0.55) : Color.clear, lineWidth: 1)
                            )
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(11)
            .background(cardBg)
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(cardBorder, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

            // Display 1: ASUS PG32UCDP (Swift)
            displayCard(
                title: "ASUS PG32UCDP",
                subtitle: model.swiftBadge,
                readout: model.swiftReadout,
                accent: cyan,
                value: Binding(get: { model.swiftValue }, set: { model.onSwiftSliderChanged($0) }),
                range: model.swiftMin...max(model.swiftMin + 1, model.swiftMax),
                disabled: model.swiftOwner == "none"
            )

            // Display 2: MacBook Pro XDR (Retina)
            displayCard(
                title: "MacBook Pro XDR",
                subtitle: model.retinaBadge,
                readout: model.retinaReadout,
                accent: green,
                value: Binding(get: { model.retinaNits }, set: { model.onRetinaSliderChanged($0) }),
                range: model.retinaMinNits...model.retinaMaxNits,
                disabled: !model.retinaOnline
            )

            // Display 3: Legion Pro 7 OLED (Legion)
            displayCard(
                title: "Legion Pro 7 OLED",
                subtitle: model.legionBadge,
                readout: model.legionReadout,
                accent: violet,
                value: Binding(get: { model.legionWmi }, set: { model.onLegionSliderChanged($0) }),
                range: 0...100,
                disabled: !model.legionOnline
            )

            // 3-Pill Toggle Row
            HStack(spacing: 6) {
                togglePill(
                    title: "Sync Legion",
                    icon: "network",
                    active: model.syncPeer,
                    action: { model.toggleSyncPeer() }
                )
                togglePill(
                    title: model.capSwiftLabel,
                    icon: "lock.fill",
                    active: model.lockToSwiftMax,
                    action: { model.toggleLockToSwiftMax() }
                )
                togglePill(
                    title: "Follow Keys",
                    icon: "keyboard",
                    active: model.followLaptopKeys,
                    action: { model.toggleFollowLaptopKeys() }
                )
            }

            // Bottom Action Row: Match Mac (⌃⌥⌘L) + Mesh Displays-Off (Keep Machines Awake)
            HStack(spacing: 7) {
                Button {
                    model.syncFromCurrentRetina()
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "sparkles")
                            .font(.system(size: 10.5, weight: .semibold))
                        Text("Match Mac")
                            .font(.system(size: 10.8, weight: .semibold))
                            .lineLimit(1)
                    }
                    .foregroundColor(cyan)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .background(cyan.opacity(0.15))
                    .overlay(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .strokeBorder(cyan.opacity(0.30), lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
                .help("Sync Swift & Legion to current MacBook XDR brightness (⌃⌥⌘L)")

                Button {
                    model.turnOffAllDisplaysKeepAwake()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "moon.stars.fill")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(violet)
                        Text("Displays Off")
                            .font(.system(size: 10.8, weight: .semibold))
                            .foregroundColor(textPrimary)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        Text(model.syncPeer ? "Mesh · Awake" : "Local · Awake")
                            .font(.system(size: 9.2, weight: .semibold, design: .rounded))
                            .foregroundColor(cyan)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(cyan.opacity(0.14))
                            .clipShape(Capsule())
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7.5)
                    .frame(maxWidth: .infinity)
                    .background(
                        LinearGradient(
                            colors: [violet.opacity(0.16), cyan.opacity(0.11)],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .strokeBorder(violet.opacity(0.32), lineWidth: 1)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
                .help("Turn off ASUS PG32UCDP, MacBook Pro XDR, and Legion Pro 7 OLED while keeping both machines awake (audio stays on)")
            }
        }
    }

    // MARK: - Calibrate & Match Sub-Tab

    private var calibrateSubTab: some View {
        VStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 6) {
                Text("1. PICK ANCHOR LUMINANCE")
                    .font(.system(size: 9.8, weight: .bold))
                    .foregroundColor(gold)
                Text("Jump all 3 displays to an anchor point, open Calibration Studio, then nudge Retina & Legion to match Swift visually.")
                    .font(.system(size: 10.4))
                    .foregroundColor(textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 5) {
                    ForEach([100, 160, 240, 265], id: \.self) { anchor in
                        let isActive = model.isNearTarget(Double(anchor))
                        let isMatch = anchor == 240
                        Button("\(anchor) nits") {
                            model.setCalibrationAnchor(Double(anchor))
                        }
                        .buttonStyle(.plain)
                        .font(.system(size: 10.6, weight: .semibold, design: .rounded))
                        .foregroundColor((isActive || isMatch) ? gold : textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 5.5)
                        .background(isActive ? gold.opacity(0.28) : (isMatch ? gold.opacity(0.16) : pillBg))
                        .overlay(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .strokeBorder(isActive ? gold.opacity(0.55) : Color.clear, lineWidth: 1)
                        )
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                }
            }
            .padding(11)
            .background(cardBg)
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(cardBorder, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

            VStack(alignment: .leading, spacing: 7) {
                Text("2. MATCH & TRIM PER DISPLAY")
                    .font(.system(size: 9.8, weight: .bold))
                    .foregroundColor(cyan)

                HStack {
                    Text("Swift Reference (\(model.swiftOwner))")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundColor(textSecondary)
                    Spacer()
                    Text(model.swiftReadout)
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .foregroundColor(cyan)
                }

                VStack(spacing: 4) {
                    HStack {
                        Text("MacBook XDR (Retina)")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(textPrimary)
                        Spacer()
                        Text(model.retinaReadout)
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundColor(model.retinaOnline ? green : textSecondary)
                    }
                    HStack(spacing: 6) {
                        stepMiniButton(symbol: "minus") { model.onRetinaSliderChanged(model.retinaNits - 5) }
                            .disabled(!model.retinaOnline)
                        LuxSlider(
                            value: Binding(get: { model.retinaNits }, set: { model.onRetinaSliderChanged($0) }),
                            range: model.retinaMinNits...model.retinaMaxNits,
                            accent: model.retinaOnline ? green : textSecondary.opacity(0.4)
                        )
                        .disabled(!model.retinaOnline)
                        stepMiniButton(symbol: "plus") { model.onRetinaSliderChanged(model.retinaNits + 5) }
                            .disabled(!model.retinaOnline)
                    }
                    .opacity(model.retinaOnline ? 1.0 : 0.5)
                    HStack(spacing: 6) {
                        Text(String(format: "Scale: %.3fx", model.retinaScale))
                            .font(.system(size: 9.8, design: .monospaced))
                            .foregroundColor(textSecondary)
                        Spacer()
                        tinyTrimButton("−0.01") { model.adjustRetinaScale(by: -0.01) }
                        tinyTrimButton("+0.01") { model.adjustRetinaScale(by: 0.01) }
                    }
                }

                Divider().background(Color.white.opacity(0.08))

                VStack(spacing: 4) {
                    HStack {
                        Text("Legion OLED (WMI)")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(textPrimary)
                        Spacer()
                        Text(model.legionReadout)
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundColor(model.legionOnline ? violet : textSecondary)
                    }
                    HStack(spacing: 6) {
                        stepMiniButton(symbol: "minus") { model.onLegionSliderChanged(model.legionWmi - 1) }
                            .disabled(!model.legionOnline)
                        LuxSlider(
                            value: Binding(get: { model.legionWmi }, set: { model.onLegionSliderChanged($0) }),
                            range: 0...100,
                            accent: model.legionOnline ? violet : textSecondary.opacity(0.4)
                        )
                        .disabled(!model.legionOnline)
                        stepMiniButton(symbol: "plus") { model.onLegionSliderChanged(model.legionWmi + 1) }
                            .disabled(!model.legionOnline)
                    }
                    .opacity(model.legionOnline ? 1.0 : 0.5)
                    HStack(spacing: 6) {
                        Text("WMI Trim: \(model.legionTrimOffset >= 0 ? "+\(model.legionTrimOffset)" : "\(model.legionTrimOffset)")%")
                            .font(.system(size: 9.8, design: .monospaced))
                            .foregroundColor(textSecondary)
                        Spacer()
                        tinyTrimButton("−1%") { model.adjustLegionTrim(by: -1) }
                        tinyTrimButton("+1%") { model.adjustLegionTrim(by: 1) }
                    }
                }
            }
            .padding(11)
            .background(cardBg)
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(cardBorder, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

            HStack(spacing: 7) {
                Button {
                    model.onToggleCalibrationStudio?()
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "rectangle.split.2x1.fill")
                            .font(.system(size: 11))
                        Text("Calibration Studio")
                            .font(.system(size: 11, weight: .semibold))
                    }
                    .foregroundColor(cyan)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 7.5)
                    .background(cyan.opacity(0.18))
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)

                Button {
                    Task { await model.saveCalibrationPoint() }
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 11))
                        Text("Save Anchor + Sync")
                            .font(.system(size: 11, weight: .semibold))
                    }
                    .foregroundColor(gold)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 7.5)
                    .background(gold.opacity(0.20))
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                }
                .buttonStyle(.plain)
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(model.curveSummary)
                    .font(.system(size: 9.8, design: .monospaced))
                    .foregroundColor(textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                HStack {
                    Spacer()
                    Button {
                        Task { await model.pushConfigToLegion() }
                    } label: {
                        Label(model.pushConfigButtonLabel, systemImage: "arrow.up.forward.app")
                            .font(.system(size: 10.2, weight: .semibold))
                            .foregroundColor(textPrimary)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 4)
                            .background(pillBg)
                            .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.white.opacity(0.045))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
    }

    // MARK: - Helpers

    private func displayCard(
        title: String,
        subtitle: String,
        readout: String,
        accent: Color,
        value: Binding<Double>,
        range: ClosedRange<Double>,
        disabled: Bool
    ) -> some View {
        VStack(spacing: 4) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(title)
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(textPrimary)
                Text(subtitle)
                    .font(.system(size: 9.8, weight: .medium))
                    .foregroundColor(disabled ? textSecondary : accent.opacity(0.92))
                    .lineLimit(1)
                    .truncationMode(.tail)
                Spacer(minLength: 4)
                Text(readout)
                    .font(.system(size: 11.5, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .foregroundColor(disabled ? textSecondary : textPrimary)
            }

            LuxSlider(value: value, range: range, accent: disabled ? textSecondary.opacity(0.4) : accent)
                .disabled(disabled)
                .opacity(disabled ? 0.50 : 1.0)
        }
        .padding(.horizontal, 11)
        .padding(.vertical, 8)
        .background(cardBg)
        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(cardBorder, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    private func stepMiniButton(symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 10, weight: .bold))
                .foregroundColor(textPrimary)
                .frame(width: 22, height: 20)
                .background(pillBg)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private func tinyTrimButton(_ label: String, action: @escaping () -> Void) -> some View {
        Button(label, action: action)
            .buttonStyle(.plain)
            .font(.system(size: 9.8, weight: .semibold, design: .monospaced))
            .foregroundColor(textPrimary)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(pillBg)
            .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
    }

    private func togglePill(title: String, icon: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 9.8, weight: .semibold))
                Text(title)
                    .font(.system(size: 10.2, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundColor(active ? gold : textSecondary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6.5)
            .background(active ? gold.opacity(0.20) : pillBg)
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}
