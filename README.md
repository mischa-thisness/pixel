<!-- oled-neon:hero:start -->
<p align="center">
  <img src="docs/assets/hero-banner.png" alt="Pixel Suite — ANDROID CONTINUITY ENGINE" width="100%" />
</p>
<!-- oled-neon:hero:end -->

# Pixel — Unified Android Companion & 3-Display Nits Suite (v1.6.0)

[![Release](https://img.shields.io/github/v/release/mischa-thisness/pixel?style=flat-square)](https://github.com/mischa-thisness/pixel/releases)
[![CI](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml/badge.svg)](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platforms](https://img.shields.io/badge/Platforms-macOS%20%7C%20Windows%2011%20%7C%20Linux%20%7C%20Android-222222?style=flat-square)](#quick-start)
[![MCP](https://img.shields.io/badge/MCP-Streamable%20HTTP%20%26%20Stdio-6E56CF?style=flat-square)](#ai-agent--mcp-integration)
[![Mirroring](https://img.shields.io/badge/Mirroring-AV1_%2F_H.264_scrcpy_%C2%B7_Dual_MCP-00F5D4?style=flat-square)](#highlights)

Cross-OS native desktop companion (Swift + C# WPF) combining **Google Pixel / Android control** (`scrcpy` mirroring, Flex Virtual Display, 1080p60 webcam, DeskBeacon Wireless ADB/Wi-Fi self-heal, Bedtime Sleep Mode parity, Android 17 AVF Debian Linux Terminal + Offline Field AI, Couch-to-Pixel autonomous Gradle APK builder/deployer, Termux/Tasker mesh) with **built-in DeskLux 3-display nits-calibrated brightness sync** (Calibration Patch Studio + keep-awake Display-Off) and **dual native embedded MCP / REST / OpenAPI 3.1 / SSE AI-agent servers (`:18434` & `:18432`)** across **macOS**, **Windows 11**, **Linux**, and **Android**.

[Highlights](#highlights) · [AI Agent & MCP](#ai-agent--mcp-integration) · [Quick Start](#quick-start) · [Configuration](#configuration-configpixelconfigjson) · [Security Model](#security-model) · [Repository Layout](#repository-layout) · [Documentation](#documentation)

Licensed under the [MIT License](LICENSE).

---

<!-- oled-neon:showcase:start -->
## Visual Showcase

<p align="center">
  <img src="docs/assets/showcase-desktop.png" alt="Pixel Suite Visual Showcase — macOS Pixel.app & Windows 11 PixelWin" width="100%" />
</p>

<p align="center">
  <img src="docs/assets/showcase-unified.png" alt="Pixel v1.6.0 — Unified 3-Tab Displays Control, Dual Embedded MCP & DeskBeacon Wireless ADB Self-Heal" width="100%" />
</p>
<!-- oled-neon:showcase:end -->

---

## Highlights

- **AI-Native / Full Read & Write Dual Embedded MCP Control (Zero Dependencies):**
  - **Dual Embedded Streamable HTTP MCP (`http://127.0.0.1:18434/mcp` & `http://127.0.0.1:18432/mcp`):** Built directly into both macOS `Pixel.app` (Swift) and Windows `PixelWin.exe` (C# / .NET 8) — exposing **12 Pixel tools** on `:18434` and **10 DeskLux display-sync tools** on `:18432` from one resident process with zero Python/Node install.
  - **Universal Stdio & Standalone HTTP MCP:** Zero-dependency Python 3.9+ stdlib server (`mcp/pixel_mcp.py`, macOS/Windows/Linux, proxying live `:18434/mcp` with full standalone ADB/scrcpy/Beam/config fallback) + native zero-Python `PixelWin.exe --mcp` / `PixelWin.exe desk --mcp` (Windows) and `pixel mcp` (macOS).
  - **12 Pixel Tools + 10 DeskLux Display Tools + Live Resources & Prompts:** Full read/write control over ADB connections, scrcpy mirroring/Flex Display/webcam, Beam audio bridge, notifications, 3-tier clipboard sync, apps/URLs, guarded touch/key input, screenshots/UI XML capture, sandboxed `/sdcard/` file transfers, device system toggles, peer mesh hosts, multi-display nits brightness/presets/calibration/display-off, and config guardrails.
  - **Local REST API v1 + OpenAPI 3.1 + Live SSE Events:** `/api/v1/*`, `/openapi.json`, `/.well-known/agent.json`, and `/api/v1/events` real-time SSE stream on both `:18434` and `:18432`, plus repo-root [llms.txt](llms.txt) and portable [skills/pixel/SKILL.md](skills/pixel/SKILL.md).
  - **Built-In Safety Guardrails:** Loopback-only (`127.0.0.1`) default, browser `Origin:` CSRF blocking (`403`), `Cache-Control: no-store`, optional constant-time Bearer token (`agent_remote_token`), master kill switch (`agent_mcp_enabled`), `agent_allow_input` / `agent_allow_shell` (default `false`) / `/sdcard/` sandbox, and automatic secret redaction.

- **Android 17 AVF Debian Linux Terminal Supercharger & 100% Offline Field AI (`android/setup/supercharge-pixel-linux.sh` — v1.6.0):**
  - Zero-secret, idempotent provisioning script for Android 17's native pKVM Debian Linux Terminal (`com.android.virtualization.terminal`) with automatic Android 16/17 shared-storage detection (`/mnt/shared/Download` → `~/shared`) and a modern dev/agent toolchain (`git`, `rg`, `fd`, `fzf`, `tmux`, `python3`, `uv`, `node`, `mosh`, `openssh-server`).
  - **100% Offline Field AI:** Installs `Ollama` ARM64 listening on `0.0.0.0:11434` (exporting the private AVF TAP IP to `.pixel-linux-ip`), pulls RAM-aware `qwen2.5` (`qwen2.5:3b` / `llama3.2:1b` / `qwen2.5:0.5b`) via `offline-ai-setup`, compiles `whisper.cpp` with ARM64 NEON (`-j2` on low-RAM VMs) for offline speech-to-text, and exposes `offline-ai` and `offline-transcribe` helpers.
  - **Direct Remote Access & Host Bridge:** Configures key-only OpenSSH on port `2222`, installs Tailscale (`ts-up` with automatic kernel `/dev/net/tun` or userspace SOCKS5/HTTP `:1055` fallback), and ships a `pixel-bridge` CLI helper for authenticating to the Android host `:1822` bridge (`status`, `shizuku`, `agy`, `notify`).

- **Couch-to-Pixel Autonomous Gradle APK Builder & Shizuku UID 2000 Deployer (`windows/pixel_vibe_deploy.py` — v1.6.0):**
  - Config-driven Python CLI that builds any Gradle Android project (`gradlew assembleDebug` / `assembleRelease`) or accepts a pre-built `--apk`, auto-detects the package ID (`aapt2` / `build.gradle(.kts)`), resolves USB or DeskBeacon-healed Wireless ADB targets, and pushes the APK to `/sdcard/Download/`.
  - Silently installs and auto-launches the app via DeskBeacon `:1822/shizuku/action` (`install_apk` + `launch_pkg` under Shizuku UID 2000) with automatic `adb install -r -t` + `monkey` fallback, temporary APK cleanup (`--keep-apk` optional), and structured `--json` output for autonomous coding-agent build loops.

- **Unified 3-Tab Cross-OS Desktop Control Center (macOS `Pixel.app` + Windows `PixelWin`):**
  - Unified 400×708 dark-glass 3-tab popover/flyout (**`Pixel | Displays | Alerts`**) and 4-state SF Symbol menu bar / system tray icons across macOS and Windows 11, consolidating **DeskLux** directly into `Pixel.app` and `PixelWin` to eliminate a redundant resident tray/menu-bar daemon while keeping `DeskPresence` (`:18431`) strictly isolated.
  - **Built-In DeskLux 3-Display Nits Brightness Sync (`Displays` Tab + `desk` CLI):** Synchronizes perceptual nits across external 4K OLED (`HDR SDR-White` / `DDC/CI`), MacBook Pro XDR (`BetterDisplay`), and laptop OLED (`WMI` + calibrated LUT), with `Control` and `Calibrate` sub-views, Calibration Patch Studio, native OSD pill, keep-awake `Displays Off` / `Wake`, global hotkeys (`Ctrl+Alt+D / - / = / L` on Windows, zero-TCC Carbon `⌃⌥⌘D` on macOS), and unified `PixelWin.exe desk <status|set|step|preset|sync|calibrate|displays-off|wake>` CLI commands.
  - **Mirroring Modes (`scrcpy`):** Screen-Off Mirror, Screen-On Mirror, Flex Virtual Display (`1280x960/240`), and 1080p60 Back Camera Webcam — with 3-way codec selector (`AV1` / `H.265` / `H.264`), non-invasive `--keep-active`, and instant startup diagnostics. Uses flicker-free OpenGL on macOS (`--hwdec=disabled --render-driver=opengl`) and hardware D3D11/NVDEC on Windows 11 (`--hwdec=auto`).
  - **Auto-Discovery & DeskBeacon Wireless ADB/Wi-Fi Self-Heal:** Automatically picks USB devices first (or a pinned `device_serial`), discovers rotating Android Wireless Debugging TLS ports via `adb mdns services` / `dns-sd`, prioritizes Tailscale IP for the Android HTTP bridge (with Tailscale HTTP ATS enabled in `Pixel.app`), and self-heals dropped Wireless ADB / wrong-SSID Wi-Fi via **DeskBeacon** (`:1822` `POST /adb/enable` + optional Termux Wi-Fi recovery).
  - **Bedtime Sleep Mode Parity & Unified Local IPC/CLI (`pixel` on macOS / `PixelWin.exe` on Windows):** Full UI and CLI parity for DeskPresence Bedtime Sleep Mode (`desk-presence sleep-on|sleep-off|sleep-toggle`), secured via `0600` Unix domain socket (`/tmp/pixelapp-<uid>.sock`) and user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`) with 1:1 CI-enforced CLI and JSON schema parity.
  - **Ecosystem Integrations:** Works seamlessly alongside **WarpKM** direct cursor ([`mischa-thisness/warpkm`](https://github.com/mischa-thisness/warpkm)), **DeskPresence** BLE proximity & Tailscale `:1822` bridge ([`mischa-thisness/desk-presence`](https://github.com/mischa-thisness/desk-presence)), standalone **DeskLux** ([`mischa-thisness/desklux`](https://github.com/mischa-thisness/desklux)), and **Sonos Beam** 48 kHz raw-PCM Pixel audio mixer ([`mischa-thisness/sonos-beam`](https://github.com/mischa-thisness/sonos-beam)).
  - **Zero-Exposure Automatic Updates & Termux Mesh:** Rollback-safe Git `--ff-only` updaters across macOS, Windows, and Android Termux, plus config-driven Termux `mesh` CLI, Termux:Widget shortcuts, and Termux:Tasker scripts.

---

## AI Agent & MCP Integration

Whenever `Pixel.app`, `PixelWin.exe`, or `python3 mcp/pixel_mcp.py --http` is running, your Android/Pixel device and companion sessions are immediately controllable by any AI agent over **Streamable HTTP MCP**, **stdio MCP**, or **REST + SSE**.

### 1-Step MCP Connection

**Option A — Embedded Streamable HTTP MCP (Recommended · Zero Dependencies):**
Works with Antigravity, Cursor, Claude Code, Codex, Windsurf, and OpenAI Agents:
```json
{
  "mcpServers": {
    "pixel": {
      "url": "http://127.0.0.1:18434/mcp"
    }
  }
}
```
For **VS Code** (`.vscode/mcp.json`), use `"servers": { "pixel": { "type": "http", "url": "http://127.0.0.1:18434/mcp" } }`. The embedded DeskLux display-sync server is also served simultaneously on `http://127.0.0.1:18432/mcp` (exposing 10 `desklux_*` tools — see [`mischa-thisness/desklux`](https://github.com/mischa-thisness/desklux) for the full schema).

**Option B — Stdio MCP (Claude Desktop / Offline Fallback / Zero-Python):**
- **Cross-platform Python 3.9+ stdlib** (proxies live `:18434/mcp`, falls back to standalone ADB/scrcpy if desktop app is closed):
  ```json
  { "mcpServers": { "pixel": { "command": "python3", "args": ["/path/to/pixel/mcp/pixel_mcp.py"] } } }
  ```
- **Windows native (zero Python):**
  ```json
  { "mcpServers": { "pixel": { "command": "C:\\path\\to\\PixelWin.exe", "args": ["--mcp"] } } }
  ```
- **macOS native (zero Python):**
  ```json
  { "mcpServers": { "pixel": { "command": "/Applications/Pixel.app/Contents/MacOS/Pixel", "args": ["mcp"] } } }
  ```
- **CLI Config Generators:** Run `python3 mcp/pixel_mcp.py --print-config [http|stdio|claude|cursor|antigravity|codex|vscode]`, `pixel mcp-config`, or `PixelWin.exe --mcp-config`.

### MCP Tools, Resources & Prompts

| Tool | Read-Only | Controls |
|---|---|---|
| `pixel_status` | Yes | Live ADB state, battery %, charging, thermal °C, screen/lock, foreground app, IP/Tailscale IP, active sessions & guardrails |
| `pixel_sessions` | No | `status` / `start` / `stop` / `toggle` for `mirror`, `screen_off_mirror`, `flex_display`, `webcam`, and Beam `audio_bridge` |
| `pixel_adb_connection` | No | `list_devices`, `connect_wireless`, `switch_usb`, `reconnect` (USB/mDNS/LAN/Tailscale), `pin_serial` |
| `pixel_notifications` | No | `list` active notifications, `post` local notification, or `dismiss` by key |
| `pixel_clipboard` | No | `get` or `set` Android clipboard via Tasker HTTP → Termux SSH → Droidrun Portal |
| `pixel_apps` | No | `list_installed`, `foreground`, `launch`, `force_stop`, `open_url` |
| `pixel_input` | No | `tap`, `swipe`, `text`, `keyevent` over ADB (gated by `agent_allow_input`) |
| `pixel_capture` | Yes | Capture PNG `screenshot` (`screencap`) or accessibility `ui_xml` (`uiautomator dump`) |
| `pixel_files` | No | Safe `list`, `push`, `pull` strictly inside `/sdcard/` or `/storage/emulated/0/` |
| `pixel_system` | No | `wifi`, `bluetooth`, `dnd`, `brightness`, `stay_awake`, `wake`, `sleep`, `volume` |
| `pixel_mesh_command` | No | `list_hosts`, `set_host`, `remove_host`, and non-destructive `probe_status` for peer mesh hosts |
| `pixel_config` | No | `get` (secrets redacted) or `set` `~/.config/pixel/config.json` settings & guardrails |

- **4 Live Resources (`resources/read`):** `pixel://status`, `pixel://sessions`, `pixel://devices`, `pixel://config` *(secret tokens automatically redacted)*.
- **3 Built-In Prompts (`prompts/get`):** `start-flex-workspace`, `diagnose-adb-and-scrcpy`, `capture-and-triage-phone`.

### What Your AI Agent Can Do (Example Prompts)

- **Diagnose live phone telemetry & ADB transport (Read):** *"Check my Pixel's battery, thermal state, foreground app, active `scrcpy` sessions, and reconnect over Wireless Debugging if USB is unplugged."* → calls `pixel_status` and `pixel_adb_connection(action="reconnect")`.
- **Launch a Flex Virtual Display + Beam audio bridge (Write):** *"Start a 1280×960 Flex Display virtual workspace using H.264, launch my messaging app inside it, and route phone audio through Sonos Beam."* → calls `pixel_sessions(action="start", session="flex_display", ...)`, `pixel_apps(action="launch", ...)`, and `pixel_sessions(action="start", session="audio_bridge")`.
- **Triage notifications, clipboard & screen state (Read + Write):** *"List my unread notifications, capture a screenshot and UI XML tree of the current screen, and push this link to my Android clipboard."* → calls `pixel_notifications(action="list")`, `pixel_capture`, and `pixel_clipboard(action="set", ...)`.
- **Transfer files safely inside `/sdcard/` (Write + Guardrail):** *"Pull my latest voice memo from `/sdcard/Recordings/` or push a PDF into `/sdcard/Download/`."* → calls `pixel_files` (strict path sandbox rejects any access outside `/sdcard/` or `/storage/emulated/0/`).
- **Adjust device settings with strict execution guardrails (Write + Guardrail):** *"Enable Do Not Disturb and lower screen brightness to 30%."* → calls `pixel_system`, while raw shell access stays off by default (`agent_allow_shell: false`) and touch/key automation respects `agent_allow_input`.

### Local REST API v1, OpenAPI 3.1 & Real-Time SSE

All tools are also exposed as standard JSON HTTP endpoints on `http://127.0.0.1:18434`:
- **Discovery & Live Stream:** `GET /.well-known/agent.json`, `GET /openapi.json` (OpenAPI 3.1.0), `GET /api/v1/status`, `GET /api/v1/sessions`, `GET /api/v1/devices`, `GET /api/v1/config`, `GET /api/v1/events` (`text/event-stream` SSE).
- **Control (`POST`):** `/api/v1/tool/<tool_name>`, `/api/v1/sessions`, `/api/v1/adb`, `/api/v1/notifications`, `/api/v1/clipboard`, `/api/v1/apps`, `/api/v1/input`, `/api/v1/capture`, `/api/v1/files`, `/api/v1/system`, `/api/v1/mesh`, `/api/v1/config`.

```bash
# Inspect unified device & session state
curl -s http://127.0.0.1:18434/api/v1/status

# Start Flex Display virtual workspace
curl -s -X POST http://127.0.0.1:18434/api/v1/sessions \
  -H "Content-Type: application/json" \
  -d '{"action":"start","session":"flex_display","codec":"h264","resolution":"1280x960/240"}'

# Subscribe to real-time state updates (SSE)
curl -N http://127.0.0.1:18434/api/v1/events
```

See [mcp/README.md](mcp/README.md) for full schemas, Bearer auth, and self-test instructions (`python3 mcp/pixel_mcp.py --self-test`).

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
├── mcp/
│   ├── pixel_mcp.py              # Universal zero-dependency Python 3.9+ stdio & HTTP MCP server
│   └── README.md                 # MCP client configs, 12 tools, REST/SSE API & guardrails
├── skills/
│   └── pixel/SKILL.md            # Portable cross-agent skill definition
├── macos/
│   ├── PixelApp/                 # Native SwiftUI/AppKit 3-tab app (Pixel + Sources/DeskLux/), IPC & Dual MCP (:18434 & :18432)
│   ├── update.sh                 # Zero-exposure Git-pull auto-updater (rollback-safe)
│   ├── install-autoupdate.sh     # One-command macOS LaunchAgent bootstrap (5-min poll)
│   ├── hammerspoon/              # Optional Flex Display, Full Mirror, AirPods handoff & ADB kill-switch
│   ├── launchagents/             # us.thisness.pixelapp.plist + us.thisness.pixel-updater.plist
│   └── raycast/                  # pixel-hud.sh Raycast launcher
├── windows/
│   ├── PixelWin/                 # Native .NET 8 WPF 3-tab app (Pixel + Services/DeskLux/), IPC & Dual MCP (:18434 & :18432)
│   ├── update.ps1                # Zero-exposure Git-pull auto-updater (rollback-safe)
│   ├── install-autoupdate.ps1    # One-command Windows Scheduled Task bootstrap (5-min poll)
│   ├── bin/                      # Dynamic WinGet adb.cmd & scrcpy.cmd shims (single ADB daemon)
│   ├── pixel_vibe_deploy.py      # Couch-to-Pixel Gradle APK builder & Shizuku UID 2000 deployer (:1822 + ADB fallback)
│   ├── raycast/                  # pixel-hud.ps1 Raycast launcher
│   └── build.ps1                 # Atomic publish, verification, rollback & tray restart
├── android/
│   ├── termux/
│   │   ├── bin/mesh              # Config-driven Termux CLI (status, update, ask, exec, display, bookcast, apollo)
│   │   ├── boot/                 # Termux:Boot sshd + crond + wake-lock launcher
│   │   ├── shortcuts/            # Termux:Widget home-screen actions
│   │   ├── tasker/               # Termux:Tasker automation entrypoints
│   │   ├── update.sh             # Zero-exposure Termux updater (read-only deploy key, secret-safe)
│   │   ├── install-autoupdate.sh # Termux cronie + deploy-key bootstrap
│   │   └── termux.properties.example
│   └── setup/                    # Provisioning helpers (supercharge-pixel-linux.sh AVF Debian VM + Offline AI,
│                                 # finish_pixel_install.sh, linux-setup.sh, ai-voice-bridge/voice_bridge.py)
├── shared_icons/                 # Exported monochrome SF Symbols PNGs + SharedSymbolAssets.cs
├── config/
│   ├── config.example.json       # Shared ~/.config/pixel/config.json schema (NO secrets)
│   └── pixel-mesh.env.example    # Termux ~/.config/pixel-mesh/config.env template
├── llms.txt                      # Machine-readable AI discovery index
├── AGENTS.md                     # Developer / coding-agent quick context
├── SECURITY.md                   # Security model & vulnerability reporting
├── CONTRIBUTING.md               # Contribution & parity checklist
└── LICENSE                       # MIT License
```

---

## Quick Start

### 1. Prerequisites

| Platform | Required | Optional |
|---|---|---|
| **macOS** | macOS 14+ (Apple Silicon), Xcode Command Line Tools (`swiftc`), `adb`, `scrcpy` | Python 3.9+, `Hammerspoon`, `Beam.app`, `WarpKM`, `DeskPresence`, Raycast |
| **Windows 11** | Windows 11 (x64), [.NET 8 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/8.0) (or .NET 8 SDK to build), `adb`, `scrcpy` | Python 3.9+, `BeamWin`, `WarpKMWin`, `DeskPresence`, Raycast |
| **Linux / Headless** | Python 3.9+ (stdlib only), `adb` | `scrcpy`, KDE Connect / GSConnect |
| **Android** | Android 11+ with USB or Wireless Debugging enabled | Termux (`F-Droid`), Termux:Widget, Termux:Boot, Tasker, Tailscale |

### 2. Build & Run

#### macOS
```bash
git clone https://github.com/mischa-thisness/pixel.git
cd pixel
./macos/PixelApp/build.sh
open /Applications/Pixel.app
```
For optional 5-minute background auto-updates via LaunchAgent:
```bash
./macos/install-autoupdate.sh
```

#### Windows 11
```powershell
git clone https://github.com/mischa-thisness/pixel.git
cd pixel\windows
.\build.ps1
.\PixelWin\publish\PixelWin.exe --tray
```
For optional 5-minute background auto-updates via Scheduled Task:
```powershell
.\windows\install-autoupdate.ps1
```

#### Cross-Platform Headless / Linux MCP Server
```bash
python3 mcp/pixel_mcp.py --self-test
python3 mcp/pixel_mcp.py --http --port 18434
```

#### Android / Termux Mesh Companion
```bash
mkdir -p ~/.config/pixel-mesh
cp config/pixel-mesh.env.example ~/.config/pixel-mesh/config.env
# Edit ~/.config/pixel-mesh/config.env with your own peer URLs, then bootstrap:
bash ~/pixel/android/termux/install-autoupdate.sh
```

#### Android 17 AVF Debian Linux Terminal & Offline Field AI
Push `android/setup/supercharge-pixel-linux.sh` to `/sdcard/Download/` (plus optional `pixel-linux-authorized_keys.pub` and `pixel-linux-env.sh`), then run inside Android 17's Linux Terminal (`com.android.virtualization.terminal`):
```bash
bash /mnt/shared/Download/supercharge-pixel-linux.sh
offline-ai-setup                  # Pulls RAM-aware qwen2.5/llama3.2 + builds whisper.cpp NEON
ts-up pixel-linux                 # Connects VM to Tailscale (kernel TUN or userspace :1055)
```

#### Couch-to-Pixel Autonomous Gradle APK Builder & Shizuku Deployer
```bash
# Build Gradle debug APK, push to /sdcard/Download/, install via DeskBeacon :1822 Shizuku (or ADB fallback), and launch:
python3 windows/pixel_vibe_deploy.py --project /path/to/android-app --json
# Or deploy a pre-built APK directly:
python3 windows/pixel_vibe_deploy.py --apk /path/to/app-debug.apk --package com.example.app
```

---

## Configuration (`~/.config/pixel/config.json`)

Both `Pixel.app`, `PixelWin.exe`, and `mcp/pixel_mcp.py` share the exact same config schema at `~/.config/pixel/config.json` (with automatic read fallback to legacy `~/.config/pixel-bridge/config.json`; see [config/config.example.json](config/config.example.json)):

1. **Zero-Config USB Auto-Detect:** Leave `"device_serial": ""` (default) to automatically select the first online USB device (or set `PIXEL_ADB_SERIAL` / `"device_serial"` to pin a specific device).
2. **Wireless LAN & Tailscale ADB:** Set `"lan_ip"` (e.g. `"192.168.1.20"`) and/or `"tailscale_ip"` (e.g. `"100.64.0.20"`) for automatic rotating-port `adb mdns services` and WAN Tailscale reconnection.
3. **AI Agent & MCP Guardrails:**
   - `"agent_mcp_enabled"` (default `true`): Master kill switch for `/mcp` and `/api/v1/*`.
   - `"agent_mcp_port"` (default `18434`, env `PIXEL_MCP_PORT`): Loopback HTTP MCP/REST/SSE port.
   - `"agent_remote_token"` (default `""`, env `PIXEL_MCP_TOKEN`): Leave blank for loopback-only (`127.0.0.1`), or set a strong secret to require constant-time `Authorization: Bearer <token>`.
   - `"agent_allow_input"` (default `true`): Enable or block `pixel_input` tap/swipe/text/keyevent injection.
   - `"agent_allow_shell"` (default `false`): Raw shell execution remains disabled by default.
   - `"agent_allow_file_transfer"` (default `true`): Controls `pixel_files` (strictly confined to `/sdcard/` and `/storage/emulated/0/`).
4. **Termux Peer Mesh (`~/.config/pixel-mesh/config.env`):** Copy [config/pixel-mesh.env.example](config/pixel-mesh.env.example) and set `PIXEL_PRIMARY_URL`, `PIXEL_SECONDARY_URL`, `PIXEL_BOOKCAST_URL`, and `PIXEL_APOLLO_URL` for your own hosts.

---

## Security Model

- **Direct USB / LAN / Tailscale Transport:** All ADB, `scrcpy`, DeskBeacon (`:1822`), Termux, and dual MCP/REST/SSE (`:18434` & `:18432`) traffic runs directly over USB, private LAN, or Tailscale.
- **Loopback-Only Default & CSRF Defense:** All HTTP endpoints bind to `127.0.0.1` by default, reject browser `Origin:` headers (`403 browser_origin_forbidden`), and send `Cache-Control: no-store`.
- **Least-Privilege Guardrails & Secret Redaction:** `pixel_files` enforces strict `/sdcard/` sandboxing with traversal checks, `pixel_input` is gated by `agent_allow_input`, and `pixel://config` / `GET /api/v1/config` automatically redact secret tokens.
- **User-Isolated IPC:** macOS uses a `0600` Unix domain socket (`/tmp/pixelapp-<uid>.sock`); Windows uses a user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`).

See [SECURITY.md](SECURITY.md) for full details.

---

## AI Authorship & Provenance

This project — including its native platform implementations, embedded & stdio MCP/REST/OpenAPI/SSE server, CLI tooling, test suites, CI workflows, and documentation — was generated and built by **Gemini 4 Neon (Extra High / XHigh reasoning effort)** in **Google Antigravity**, under the direction, testing, and architectural review of Mischa.

---

## Documentation

- [mcp/README.md](mcp/README.md) — Streamable HTTP & stdio MCP setup, 12 tools, 4 resources, 3 prompts, REST/SSE API, and guardrails.
- [llms.txt](llms.txt) — Machine-readable index for LLMs and autonomous coding agents.
- [AGENTS.md](AGENTS.md) — Workspace context and cross-OS parity rules.
- [skills/pixel/SKILL.md](skills/pixel/SKILL.md) — Drop-in portable AI agent skill.
- [config/config.example.json](config/config.example.json) & [config/pixel-mesh.env.example](config/pixel-mesh.env.example) — Shared desktop and Termux mesh configuration templates.
- [CHANGELOG.md](CHANGELOG.md) — Release history and notable changes.
- [SECURITY.md](SECURITY.md) — Security architecture and reporting policy.
- [CONTRIBUTING.md](CONTRIBUTING.md) — Development workflow and PR verification checklist.
- [LICENSE](LICENSE) — MIT License.
