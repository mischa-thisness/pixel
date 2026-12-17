<!-- oled-neon:hero:start -->
<p align="center">
  <img src="docs/assets/hero-banner.png" alt="Pixel Suite — ANDROID-TO-MESH CONTINUITY ENGINE" width="100%" />
</p>
<!-- oled-neon:hero:end -->

# Pixel — Cross-OS Android-to-Mesh Companion Suite (v2.0.0)

[![Release](https://img.shields.io/github/v/release/mischa-thisness/pixel?style=flat-square)](https://github.com/mischa-thisness/pixel/releases)
[![CI](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml/badge.svg)](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platforms](https://img.shields.io/badge/Platforms-macOS%20%7C%20Windows%2011%20%7C%20Linux%20%7C%20Android-222222?style=flat-square)](#quick-start)
[![MCP](https://img.shields.io/badge/MCP-18%20Tools%20%C2%B7%20HTTP%20%26%20Stdio-6E56CF?style=flat-square)](#ai-agent--mcp-integration)
[![Android Apps](https://img.shields.io/badge/Android%20Apps-Homelab%20%7C%20Warp%20%7C%20BeamPixel-00F5D4?style=flat-square)](#android-companion-apps)

100% Android-to-Mesh home combining **native desktop companions** (`Pixel.app` SwiftUI/AppKit on macOS + `PixelWin` .NET 8 WPF on Windows 11 for AV1/H.264 `scrcpy` mirroring, Flex Virtual Display, 1080p60 webcam, DeskBeacon `:1822` Wireless ADB self-heal, and Bedtime Sleep Mode parity), **focused native Android apps** (`android/Homelab`, `android/Warp`, and `android/BeamPixel`), **Android 17 AVF Debian Linux Terminal + Offline Field AI**, **autonomous APK deploy & drift-audit scripts**, and a **unified 18-tool MCP / REST / OpenAPI 3.1 / SSE server (`:18434` + `:1822`)**.

*(Display luminance sync now lives exclusively in the dedicated WARP / DeskLux suite — keeping `pixel` 100% focused on Android and Pixel continuity.)*

[Highlights](#highlights) · [Android Companion Apps](#android-companion-apps) · [AI Agent & MCP](#ai-agent--mcp-integration) · [Quick Start](#quick-start) · [Configuration](#configuration-configpixelconfigjson) · [Security Model](#security-model) · [Repository Layout](#repository-layout) · [Changelog](CHANGELOG.md)

Licensed under the [MIT License](LICENSE).

---

<!-- oled-neon:showcase:start -->
## Visual Showcase

<p align="center">
  <img src="docs/assets/showcase-desktop.png" alt="Pixel Suite Visual Showcase — macOS Pixel.app & Windows 11 PixelWin" width="100%" />
</p>
<!-- oled-neon:showcase:end -->

---

## Highlights

- **Focused Native Android Apps (`android/`):**
  - **`android/Homelab` (`v3.7.0`, launcher: `Homelab`):** Jetpack Compose Material 3 + Glance Material You companion hosting the always-on signed-BLE DeskBeacon & authenticated `:1822` Tailscale HTTP/MCP bridge, Shizuku UID 2000 zero-root shell bridge, SMS/MMS/RCS sync engine, 9 Material You widgets, 7 Quick Settings tiles, and runtime-provisionable peer/Home Assistant/Sonos/Homelab controls (zero hardcoded hosts or IPs).
  - **`android/Warp` (`v1.0.0`, `us.thisness.warp`, launcher: `Warp`):** Dedicated `#000000` OLED Material 3 4-tab remote cockpit (`Inputs | Displays | Sound | Room`) with an interactive multi-touch trackpad sending 26-byte `WKM1` binary UDP `:48890` packets + `/dev/uhid` status, 1-tap `Display Off & Mute` & calibrated nits presets via WARP `:18433`, local Sonos Beam UPnP `:1400` + `BeamPixel` launch, Home Assistant lights/plugs with safety locks, whole-room scenes (`Focus`, `Cinema`, `Sleep`), and a Quick Settings tile.
  - **`android/BeamPixel` (`us.thisness.beampixel`):** Low-latency `BLNK` UDP `:18422` lossless PCM audio streamer + Sonos Beam UPnP controller.

- **Pure Android Desktop Companions (`macos/PixelApp/` + `windows/PixelWin/`):**
  - Clean 2-tab (`Pixel | Alerts`) dark-glass 400×708 menu bar popover (macOS SwiftUI/AppKit) and system tray flyout (Windows 11 .NET 8 WPF) with 4-state SF Symbol icons, `⌃⌥⌘P` / `Ctrl+Alt+P` global hotkey, and embedded `:18434` Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE servers.
  - **Mirroring Modes (`scrcpy`):** Screen-Off Mirror, Screen-On Mirror, Flex Virtual Display (`1280x960/240`), and 1080p60 Back Camera Webcam — 3-way codec selector (`AV1` / `H.265` / `H.264`), flicker-free OpenGL on macOS (`--hwdec=disabled --render-driver=opengl`), hardware D3D11/NVDEC on Windows 11 (`--hwdec=auto`).
  - **Auto-Discovery & DeskBeacon `:1822` Self-Heal:** Picks USB first (or pinned `device_serial`), discovers rotating Wireless Debugging TLS ports via `adb mdns services`, prioritizes Tailscale IP, and self-heals dropped Wireless ADB via `:1822` `POST /adb/enable`.
  - **User-Isolated IPC & 1:1 Cross-OS Parity:** `0600` Unix domain socket (`/tmp/pixelapp-<uid>.sock`) on macOS and user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`) on Windows, with CI-verified 1:1 CLI and JSON schema parity.

- **Unified 18-Tool AI Agent & MCP Server (`mcp/pixel_mcp.py`, `v2.0.0`):**
  - Pure Python 3.9+ stdlib (zero pip dependencies), supporting stdio (both newline JSON and `Content-Length` framing) and `--http` Streamable HTTP MCP + REST v1 + OpenAPI 3.1 + SSE.
  - Fast-proxies the 12 core desktop tools to live `:18434/mcp` (with standalone ADB/scrcpy/Beam/config fallback) and unifies 6 direct `:1822` Homelab / Shizuku / UI-tree / AirPods / guardrailed ADB & Termux tools (`pixel_ui_tree`, `pixel_bridge_call`, `pixel_shizuku_inspect`, `pixel_airpods_handoff`, `pixel_adb_shell`, `pixel_termux_exec`). Retired `pixel_sms_*` tools are removed (owned by `messages-mesh`).

- **Android 17 AVF Debian Linux Terminal, Autonomous Deploy & Drift Audits (`scripts/`, `android/setup/`):**
  - **`scripts/pixel_vibe_deploy.py`:** Builds any Gradle project (or accepts `--apk`), pushes to `/sdcard/Download/`, silently installs & launches via `:1822/shizuku/action` (`install_apk` + `launch_pkg`) with automatic ADB fallback.
  - **`scripts/pixel_drift_audit.py`:** Zero-hardcoded-host telemetry & security-posture snapshot diff engine (tracks packages, sideloads, accessibility/notification listeners, sockets, BT devices, Dropbox crash/ANR alerts, RF/thermal rollups, and optional passive `net-sensor` stats).
  - **`android/setup/supercharge-pixel-linux.sh`:** Idempotent Android 17 AVF Debian Linux Terminal provisioning with `Ollama` ARM64 (`:11434`), RAM-aware `qwen2.5`/`llama3.2`, `whisper.cpp` NEON, key-only SSH `:2222`, and Tailscale `ts-up`.

---

## Android Companion Apps

| Module | Package | Purpose | Build Command |
|---|---|---|---|
| **`android/Homelab`** | `us.thisness.sovereigndeck` | DeskBeacon BLE + `:1822` bridge, Shizuku UID 2000, SMS/MMS sync, 9 widgets, 7 QS tiles | `cd android/Homelab && ./gradlew assembleDebug` |
| **`android/Warp`** | `us.thisness.warp` | True-black OLED 4-tab remote (`WKM1` UDP `:48890` trackpad, Displays `:18433`, Sonos `:1400`, HA Room/Scenes) | `cd android/Warp && ./gradlew assembleDebug` |
| **`android/BeamPixel`** | `us.thisness.beampixel` | Low-latency `BLNK` UDP `:18422` PCM audio streamer + Sonos Beam UPnP widget/tile | `cd android/BeamPixel && ./gradlew assembleDebug` |

All three apps ship with **zero hardcoded personal IPs, hostnames, or tokens** — configure endpoints at runtime via each app's Settings UI or ADB provisioning broadcast (`ProvisionReceiver` / `WarpProvisionReceiver` / `POST :1822/provision`).

---

## AI Agent & MCP Integration

Whenever `Pixel.app`, `PixelWin.exe`, or `python3 mcp/pixel_mcp.py --http` is running, your Android/Pixel device is controllable over **Streamable HTTP MCP**, **stdio MCP**, or **REST + SSE**.

### 1-Step MCP Connection

**Option A — Unified Stdio MCP (Recommended — All 18 Tools + `:18434` Fast Proxy + `:1822` Shizuku/UI-Tree):**
```json
{
  "mcpServers": {
    "pixel": {
      "command": "python3",
      "args": ["/path/to/pixel/mcp/pixel_mcp.py"]
    }
  }
}
```

**Option B — Embedded Streamable HTTP MCP (Zero Dependencies, 12 Core Tools on `:18434`):**
```json
{
  "mcpServers": {
    "pixel": {
      "url": "http://127.0.0.1:18434/mcp"
    }
  }
}
```
For **VS Code** (`.vscode/mcp.json`), use `"servers": { "pixel": { "type": "http", "url": "http://127.0.0.1:18434/mcp" } }`. Native zero-Python stdio is also built into `PixelWin.exe --mcp` and `/Applications/Pixel.app/Contents/MacOS/Pixel mcp`.

See [mcp/README.md](mcp/README.md) for the full 18-tool reference, REST/OpenAPI/SSE endpoints, Bearer auth, and self-test instructions (`python3 mcp/pixel_mcp.py --self-test`).

---

<!-- oled-neon:arch:start -->
## Architecture & Signal Flow

<p align="center">
  <img src="docs/assets/architecture.png" alt="Pixel Suite Architecture & Signal Flow" width="100%" />
</p>
<!-- oled-neon:arch:end -->

---

## Repository Layout

```text
pixel/
├── .github/workflows/ci.yml      # .NET 8 WPF build, cross-OS parity, MCP self-test & PII hygiene CI
├── android/
│   ├── Homelab/                  # Native Compose/Glance Homelab companion (:1822 bridge, BLE, Shizuku, widgets)
│   ├── Warp/                     # Native OLED Compose Warp remote (WKM1 UDP :48890 trackpad, Displays, Sound, Room)
│   ├── BeamPixel/                # Low-latency BLNK UDP :18422 PCM audio streamer + Sonos UPnP controls
│   ├── termux/                   # Config-driven Termux mesh CLI, shortcuts, Tasker scripts & auto-updater
│   └── setup/                    # Android 17 AVF Debian VM supercharger, Linux setup & AI voice bridge
├── macos/
│   ├── PixelApp/                 # Pure Android SwiftUI/AppKit 2-tab app (Pixel | Alerts), IPC & MCP (:18434)
│   ├── update.sh                 # Rollback-safe Git-pull auto-updater
│   ├── install-autoupdate.sh     # macOS LaunchAgent bootstrap (5-min poll)
│   ├── hammerspoon/              # Optional Flex Display, Full Mirror, AirPods handoff & ADB kill-switch
│   ├── launchagents/             # us.thisness.pixelapp.plist + us.thisness.pixel-updater.plist
│   └── raycast/                  # pixel-hud.sh Raycast launcher
├── windows/
│   ├── PixelWin/                 # Pure Android .NET 8 WPF 2-tab app (Pixel | Alerts), IPC & MCP (:18434)
│   ├── update.ps1                # Rollback-safe Git-pull auto-updater
│   ├── install-autoupdate.ps1    # Windows Scheduled Task bootstrap (5-min poll)
│   ├── bin/                      # Dynamic WinGet adb.cmd & scrcpy.cmd shims
│   ├── pixel_vibe_deploy.py      # Compatibility shim delegating to ../scripts/pixel_vibe_deploy.py
│   ├── raycast/                  # pixel-hud.ps1 Raycast launcher
│   └── build.ps1                 # Atomic publish, verification, rollback & tray restart
├── scripts/
│   ├── pixel_vibe_deploy.py      # Autonomous Gradle APK builder & Shizuku UID 2000 deployer (:1822 + ADB fallback)
│   └── pixel_drift_audit.py      # Config-driven posture & 24h telemetry drift audit engine
├── mcp/
│   ├── pixel_mcp.py              # Unified 18-tool Python 3.9+ stdio & HTTP MCP / REST / OpenAPI / SSE server (v2.0.0)
│   └── README.md                 # MCP client configs, 18 tools, REST/SSE API & guardrails
├── skills/pixel/SKILL.md         # Portable cross-agent skill definition
├── shared_icons/                 # Exported monochrome SF Symbols PNGs + SharedSymbolAssets.cs
├── config/
│   ├── config.example.json       # Shared ~/.config/pixel/config.json schema (NO secrets)
│   └── pixel-mesh.env.example    # Termux ~/.config/pixel-mesh/config.env template
├── llms.txt                      # Machine-readable AI discovery index
├── AGENTS.md                     # Developer / coding-agent quick context
├── CHANGELOG.md                  # Release history
├── SECURITY.md                   # Security model & vulnerability reporting
├── CONTRIBUTING.md               # Contribution & parity checklist
└── LICENSE                       # MIT License
```

---

## Quick Start

### Desktop Apps
- **macOS:** `./macos/PixelApp/build.sh && open /Applications/Pixel.app`
- **Windows 11:** `cd windows && .\build.ps1 && .\PixelWin\publish\PixelWin.exe --tray`
- **Cross-Platform MCP:** `python3 mcp/pixel_mcp.py --self-test && python3 mcp/pixel_mcp.py --http --port 18434`

### Android Apps (JDK 21 + Android SDK)
```bash
(cd android/Homelab && ./gradlew assembleDebug --no-daemon)
(cd android/Warp && ./gradlew assembleDebug --no-daemon)
```

### Autonomous APK Deploy & Drift Audit
```bash
python3 scripts/pixel_vibe_deploy.py --project ./android/Warp --json
python3 scripts/pixel_drift_audit.py --bridge-url http://<device-ip>:1822 --no-notify
```

---

## Configuration (`~/.config/pixel/config.json`)

`Pixel.app`, `PixelWin.exe`, `mcp/pixel_mcp.py`, and `scripts/` share `~/.config/pixel/config.json` (with read fallback to `~/.config/pixel-bridge/config.json`; see [config/config.example.json](config/config.example.json)):

1. **Zero-Config USB Auto-Detect:** Leave `"device_serial": ""` to auto-select the first online USB device.
2. **Wireless LAN & Tailscale ADB + `:1822` Bridge:** Set `"lan_ip"`, `"tailscale_ip"`, and `"bridge_port": 1822` (secrets in `~/.config/pixel/secrets.json` or `~/.config/pixel-bridge/secrets.json`).
3. **AI Agent & MCP Guardrails:**
   - `"agent_mcp_enabled"` (default `true`): Master kill switch for `/mcp` and `/api/v1/*`.
   - `"agent_mcp_port"` (default `18434`, env `PIXEL_MCP_PORT`): Loopback HTTP MCP/REST/SSE port.
   - `"agent_remote_token"` (default `""`, env `PIXEL_MCP_TOKEN`): Optional constant-time Bearer auth.
   - `"agent_allow_input"` (default `true`): Controls `pixel_input` injection.
   - `"agent_allow_shell"` (default `false`): Gates `pixel_adb_shell` and `pixel_termux_exec` (default disabled).
   - `"agent_allow_file_transfer"` (default `true`): Controls `pixel_files` (strictly confined to `/sdcard/` and `/storage/emulated/0/`).

---

## Security Model

- **Direct USB / LAN / Tailscale Transport:** All ADB, `scrcpy`, `:1822` bridge, `WKM1` UDP `:48890`, and `:18434` MCP traffic runs directly over USB, private LAN, or Tailscale.
- **Loopback-Only Default & CSRF Defense:** HTTP endpoints bind to `127.0.0.1` by default, reject browser `Origin:` headers (`403`), and send `Cache-Control: no-store`.
- **Least-Privilege Guardrails & Zero PII:** Strict `/sdcard/` path sandboxing, opt-in shell execution (`agent_allow_shell: false`), automatic token redaction, and zero hardcoded personal endpoints in source.

See [SECURITY.md](SECURITY.md) for details.
