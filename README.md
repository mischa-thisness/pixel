<!-- sovereign-studio:hero:start -->
<p align="center">
  <img src="docs/assets/hero-banner.png" alt="Pixel Suite — ANDROID CONTINUITY ENGINE" width="100%" />
</p>
<!-- sovereign-studio:hero:end -->

# Pixel — Cross-Platform Android & Pixel Companion Suite (v1.4.0)

[![Release](https://img.shields.io/github/v/release/mischa-thisness/pixel?style=flat-square)](https://github.com/mischa-thisness/pixel/releases)
[![CI](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml/badge.svg)](https://github.com/mischa-thisness/pixel/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](LICENSE)
[![Platforms](https://img.shields.io/badge/Platforms-macOS%20%7C%20Windows%2011%20%7C%20Linux%20%7C%20Android-222222?style=flat-square)](#quick-start)
[![MCP](https://img.shields.io/badge/MCP-Streamable%20HTTP%20%26%20Stdio-6E56CF?style=flat-square)](#ai-agent--mcp-integration)
[![Zero Cloud](https://img.shields.io/badge/Cloud-Zero%20Cloud%20Local%20ADB-16A34A?style=flat-square)](#security-model)

Zero-cloud desktop companion, `scrcpy` mirroring / Flex Virtual Display / webcam controller, Android Termux/Tasker mesh companion, and **native embedded MCP / REST / OpenAPI 3.1 / SSE AI-agent server** for **Google Pixel** and Android devices across **macOS**, **Windows 11**, **Linux**, and **Android**.

[Highlights](#highlights) · [AI Agent & MCP](#ai-agent--mcp-integration) · [Quick Start](#quick-start) · [Configuration](#configuration-configpixelconfigjson) · [Security Model](#security-model) · [Repository Layout](#repository-layout) · [Documentation](#documentation)

Licensed under the [MIT License](LICENSE).

---

<!-- sovereign-studio:showcase:start -->
## Visual Showcase

<p align="center">
  <img src="docs/assets/showcase-desktop.png" alt="Pixel Suite Visual Showcase" width="100%" />
</p>
<!-- sovereign-studio:showcase:end -->

---

## Highlights

- **AI-Native / Full Read & Write MCP Control (Zero Dependencies):**
  - **Embedded Streamable HTTP MCP (`http://127.0.0.1:18434/mcp`):** Built directly into both macOS `Pixel.app` (Swift) and Windows `PixelWin.exe` (C# / .NET 8) — connect Claude Code, Cursor, Antigravity, Codex, VS Code, Windsurf, or OpenAI Agents with zero Python/Node install.
  - **Universal Stdio & Standalone HTTP MCP:** Zero-dependency Python 3.9+ stdlib server (`mcp/pixel_mcp.py`, macOS/Windows/Linux, proxying live `:18434/mcp` with full standalone ADB/scrcpy/Beam/config fallback) + native zero-Python `PixelWin.exe --mcp` (Windows) and `pixel mcp` (macOS).
  - **12 Intent-Shaped Tools + 4 Live Resources + 3 Prompts:** Full read/write control over ADB connections, scrcpy mirroring/Flex Display/webcam, Beam audio bridge, notifications, 3-tier clipboard sync, apps/URLs, guarded touch/key input, screenshots/UI XML capture, sandboxed `/sdcard/` file transfers, device system toggles, peer mesh hosts, and config guardrails.
  - **Local REST API v1 + OpenAPI 3.1 + Live SSE Events:** `/api/v1/*`, `/openapi.json`, `/.well-known/agent.json`, and `/api/v1/events` real-time SSE stream, plus repo-root [llms.txt](llms.txt) and portable [skills/pixel/SKILL.md](skills/pixel/SKILL.md).
  - **Built-In Safety Guardrails:** Loopback-only (`127.0.0.1`) default, browser `Origin:` CSRF blocking (`403`), `Cache-Control: no-store`, mandatory constant-time Bearer token on every route (generated on first run, `~/.config/pixel/agent-token`), user-only guardrails that the API itself cannot change (kill switch `agent_mcp_enabled`, `agent_allow_input`, `agent_allow_file_transfer`, `agent_allow_camera`, `agent_allow_connection_changes`), `/sdcard/` sandbox, and automatic secret redaction.

- **1:1 Cross-OS Desktop Control Center (macOS `Pixel.app` + Windows `PixelWin`):**
  - Unified 400×708 dark-glass popover/flyout and 4-state SF Symbol menu bar / system tray icons across macOS and Windows 11.
  - **Mirroring Modes (`scrcpy`):** Screen-Off Mirror, Screen-On Mirror, Flex Virtual Display (`1280x960/240`), and 1080p60 Back Camera Webcam — with 3-way codec selector (`AV1` / `H.265` / `H.264`), non-invasive `--keep-active`, and instant startup diagnostics. Uses flicker-free OpenGL on macOS (`--hwdec=disabled --render-driver=opengl`) and hardware D3D11/NVDEC on Windows 11 (`--hwdec=auto`).
  - **Auto-Discovery ADB Reconnect:** Automatically picks USB devices first (or a pinned `device_serial`), then discovers rotating Android Wireless Debugging TLS ports via `adb mdns services` / `dns-sd`, falling back to configured LAN and Tailscale IPs.
  - **Unified Local IPC & CLI (`pixel` on macOS / `PixelWin.exe` on Windows):** Secured via `0600` Unix domain socket in a private `0700` folder (`~/Library/Application Support/PixelApp/pixelapp.sock`, peer uid checked on both ends) and user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`) with 1:1 CI-enforced CLI and JSON schema parity.
  - **Ecosystem Integrations:** Works seamlessly alongside **WarpKM** direct cursor ([`mischa-thisness/warpkm`](https://github.com/mischa-thisness/warpkm)), **DeskPresence** BLE proximity ([`mischa-thisness/desk-presence`](https://github.com/mischa-thisness/desk-presence)), and **Sonos Beam** 48 kHz raw-PCM Pixel audio mixer ([`mischa-thisness/sonos-beam`](https://github.com/mischa-thisness/sonos-beam)).
  - **Zero-Exposure Automatic Updates & Termux Mesh:** Rollback-safe Git `--ff-only` updaters across macOS, Windows, and Android Termux, plus config-driven Termux `mesh` CLI, Termux:Widget shortcuts, and Termux:Tasker scripts.

---

## AI Agent & MCP Integration

Whenever `Pixel.app`, `PixelWin.exe`, or `python3 mcp/pixel_mcp.py --http` is running, your Android/Pixel device and companion sessions are controllable by any AI agent that holds the API token, over **Streamable HTTP MCP**, **stdio MCP**, or **REST + SSE**.

**Authentication (required):** every HTTP request, including requests from `127.0.0.1`, must send `Authorization: Bearer <token>`. On first start the server generates a random 256-bit token and stores it in an owner-only file next to the config file (`~/.config/pixel/agent-token`). `PIXEL_MCP_TOKEN` or `"agent_remote_token"` in the config file replace the generated token when set. The stdio servers read the token themselves, and the `mcp-config` / `--print-config` commands print a ready-to-paste client config that includes it (treat that output as a secret).

### 1-Step MCP Connection

**Option A — Embedded Streamable HTTP MCP (Recommended · Zero Dependencies):**
Works with Antigravity, Cursor, Claude Code, Codex, Windsurf, and OpenAI Agents:
```json
{
  "mcpServers": {
    "pixel": {
      "url": "http://127.0.0.1:18434/mcp",
      "headers": { "Authorization": "Bearer <contents of ~/.config/pixel/agent-token>" }
    }
  }
}
```
Generate this with the real token filled in: `pixel mcp-config http` (macOS), `PixelWin.exe --mcp-config http` (Windows) or `python3 mcp/pixel_mcp.py --print-config http`.
For **VS Code** (`.vscode/mcp.json`), use `"servers": { "pixel": { "type": "http", "url": "http://127.0.0.1:18434/mcp", "headers": { "Authorization": "Bearer <token>" } } }` (`--print-config vscode`).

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
| `pixel_status` | Yes | Live ADB state, battery %, charging, thermal °C, screen/lock, foreground app, IP/Tailscale IP, active sessions & guardrails, plus a `preflight` block (adb/scrcpy versions, why no device is usable and the fix); `diagnostics=true` adds the full doctor report |
| `pixel_sessions` | No | `status` / `start` / `stop` / `toggle` for `mirror`, `screen_off_mirror`, `flex_display`, `webcam`, and Beam `audio_bridge` |
| `pixel_adb_connection` | No | `list_devices`, `connect_wireless`, `switch_usb`, `reconnect` (USB/mDNS/LAN/Tailscale), `pin_serial` |
| `pixel_notifications` | No | `list` active notifications, `post` local notification, or `dismiss` by key |
| `pixel_clipboard` | No | `get` or `set` Android clipboard via Tasker HTTP → Termux SSH → Droidrun Portal |
| `pixel_apps` | No | `list_installed`, `foreground`, `launch`, `force_stop`, `open_url` |
| `pixel_input` | No | `tap`, `swipe`, `text`, `keyevent` over ADB (gated by `agent_allow_input`) |
| `pixel_capture` | Yes | Capture PNG `screenshot` (`screencap`) or accessibility `ui_xml` (`uiautomator dump`); one `adb exec-out` call each, saved under `<temp>/pixel-captures` (pruned to 24 h / newest 100) unless `output_path` is given |
| `pixel_files` | No | Safe `list`, `push`, `pull` strictly inside `/sdcard/` or `/storage/emulated/0/`; local files only inside `~/Pixel/Transfers` (`transfer_dir`) |
| `pixel_system` | No | `wifi`, `bluetooth`, `dnd`, `brightness`, `stay_awake`, `wake`, `sleep`, `volume` |
| `pixel_mesh_command` | No | `list_hosts`, `set_host`, `remove_host`, and non-destructive `probe_status` for peer mesh hosts |
| `pixel_config` | No | `get` (secrets redacted) or `set` device endpoint settings in `~/.config/pixel/config.json` (ports, Termux user, codec, audio device names). Guardrails, tokens and mesh hosts are user-only and cannot be set here |

- **4 Live Resources (`resources/read`):** `pixel://status`, `pixel://sessions`, `pixel://devices`, `pixel://config` *(secret tokens automatically redacted)*.
- **3 Built-In Prompts (`prompts/get`):** `start-flex-workspace`, `diagnose-adb-and-scrcpy`, `capture-and-triage-phone`.

### What Your AI Agent Can Do (Example Prompts)

- **Diagnose live phone telemetry & ADB transport (Read):** *"Check my Pixel's battery, thermal state, foreground app, active `scrcpy` sessions, and reconnect over Wireless Debugging if USB is unplugged."* → calls `pixel_status` and `pixel_adb_connection(action="reconnect")`.
- **Launch a Flex Virtual Display + Beam audio bridge (Write):** *"Start a 1280×960 Flex Display virtual workspace using H.264, launch my messaging app inside it, and route phone audio through Sonos Beam."* → calls `pixel_sessions(action="start", session="flex_display", ...)`, `pixel_apps(action="launch", ...)`, and `pixel_sessions(action="start", session="audio_bridge")`.
- **Triage notifications, clipboard & screen state (Read + Write):** *"List my unread notifications, capture a screenshot and UI XML tree of the current screen, and push this link to my Android clipboard."* → calls `pixel_notifications(action="list")`, `pixel_capture`, and `pixel_clipboard(action="set", ...)`.
- **Transfer files safely inside `/sdcard/` (Write + Guardrail):** *"Pull my latest voice memo from `/sdcard/Recordings/` or push a PDF into `/sdcard/Download/`."* → calls `pixel_files` (strict path sandbox rejects any access outside `/sdcard/` or `/storage/emulated/0/` on the phone, and outside `~/Pixel/Transfers` on the computer).
- **Adjust device settings with strict execution guardrails (Write + Guardrail):** *"Enable Do Not Disturb and lower screen brightness to 30%."* → calls `pixel_system`, with every argument allow-listed or passed as a single quoted word (there is no raw shell tool), while touch/key automation respects `agent_allow_input`.

### Local REST API v1, OpenAPI 3.1 & Real-Time SSE

All tools are also exposed as standard JSON HTTP endpoints on `http://127.0.0.1:18434`:
- **Discovery & Live Stream:** `GET /.well-known/agent.json`, `GET /openapi.json` (OpenAPI 3.1.0), `GET /api/v1/status`, `GET /api/v1/sessions`, `GET /api/v1/devices`, `GET /api/v1/config`, `GET /api/v1/events` (`text/event-stream` SSE).
- **Control (`POST`):** `/api/v1/tool/<tool_name>`, `/api/v1/sessions`, `/api/v1/adb`, `/api/v1/notifications`, `/api/v1/clipboard`, `/api/v1/apps`, `/api/v1/input`, `/api/v1/capture`, `/api/v1/files`, `/api/v1/system`, `/api/v1/mesh`, `/api/v1/config`.

```bash
# Every request needs the bearer token (generated on first start)
AUTH="Authorization: Bearer $(cat ~/.config/pixel/agent-token)"

# Inspect unified device & session state
curl -s -H "$AUTH" http://127.0.0.1:18434/api/v1/status

# Start Flex Display virtual workspace
curl -s -X POST http://127.0.0.1:18434/api/v1/sessions \
  -H "$AUTH" -H "Content-Type: application/json" \
  -d '{"action":"start","session":"flex_display","codec":"h264","resolution":"1280x960/240"}'

# Subscribe to real-time state updates (SSE)
curl -N -H "$AUTH" http://127.0.0.1:18434/api/v1/events
```

See [mcp/README.md](mcp/README.md) for full schemas, Bearer auth, and self-test instructions (`python3 mcp/pixel_mcp.py --self-test`).

---

<!-- sovereign-studio:arch:start -->
## Architecture & Signal Flow

<p align="center">
  <img src="docs/assets/architecture.png" alt="Pixel Suite Architecture & Signal Flow" width="100%" />
</p>
<!-- sovereign-studio:arch:end -->

---

## Repository Layout

```text
pixel/
├── .github/workflows/ci.yml      # .NET 8 WPF build, cross-OS parity, MCP self-test & PII hygiene CI
├── .github/workflows/release.yml # Tag-triggered release: universal Pixel.app, PixelWin.exe, SHA256SUMS, provenance
├── packaging/                    # release.py (version check, SHA256SUMS, manifests), Homebrew cask & winget templates
├── pyproject.toml                # Packages mcp/pixel_mcp.py as the `pixel-mcp` command (pipx / uvx)
├── mcp/
│   ├── pixel_mcp.py              # Universal zero-dependency Python 3.9+ stdio & HTTP MCP server
│   └── README.md                 # MCP client configs, 12 tools, REST/SSE API & guardrails
├── skills/
│   └── pixel/SKILL.md            # Portable cross-agent skill definition
├── macos/
│   ├── PixelApp/                 # Native SwiftUI/AppKit macOS menu bar app + Unix IPC + Embedded MCP
│   ├── update.sh                 # Zero-exposure Git-pull auto-updater (rollback-safe)
│   ├── install-autoupdate.sh     # One-command macOS LaunchAgent bootstrap (5-min poll)
│   ├── hammerspoon/              # Unsupported example: Flex Display, Full Mirror, AirPods handoff & ADB kill-switch
│   ├── launchagents/             # us.thisness.pixelapp.plist + us.thisness.pixel-updater.plist
│   └── raycast/                  # pixel-hud.sh Raycast launcher
├── windows/
│   ├── PixelWin/                 # Native .NET 8 WPF tray app + Named Pipe IPC + Embedded MCP
│   ├── update.ps1                # Zero-exposure Git-pull auto-updater (rollback-safe)
│   ├── install-autoupdate.ps1    # One-command Windows Scheduled Task bootstrap (5-min poll)
│   ├── bin/                      # Optional WinGet adb.cmd & scrcpy.cmd shims for your own terminal (PixelWin does not use them)
│   ├── raycast/                  # pixel-hud.ps1 Raycast launcher
│   └── build.ps1                 # Atomic publish, verification, rollback & tray restart
├── android/
│   ├── termux/
│   │   ├── bin/mesh              # Config-driven Termux CLI (help, doctor, status, update, ask, exec, display, bookcast, apollo)
│   │   ├── boot/                 # Termux:Boot sshd launcher (PIXEL_SSHD_LISTEN, wake lock opt-in)
│   │   ├── shortcuts/            # Termux:Widget home-screen actions
│   │   ├── tasker/               # Termux:Tasker automation entrypoints
│   │   ├── update.sh             # Zero-exposure Termux updater (HTTPS, secret-safe)
│   │   ├── install-autoupdate.sh # Termux bootstrap over HTTPS (on-demand; --periodic = JobScheduler)
│   │   ├── github_known_hosts    # GitHub's pinned SSH host keys (only for PIXEL_REPO_SSH=1)
│   │   └── termux.properties.example
│   └── setup/                    # Provisioning helpers (finish_pixel_install.sh, linux-setup.sh,
│                                 # ai-voice-bridge/voice_bridge.py; legacy-sovereign-unlock/ is an
│                                 # unsupported example not used by the apps)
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
| **macOS** | macOS 14+ (Apple silicon or Intel), Xcode Command Line Tools (`swiftc`) to build from source, `adb` (platform-tools 31+), `scrcpy` 5.0+ | Python 3.9+, `Hammerspoon`, `Beam.app`, `WarpKM`, `DeskPresence`, Raycast |
| **Windows 11** | Windows 11 (x64), [.NET 8 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/8.0) (or .NET 8 SDK to build; the release `PixelWin.exe` needs neither), `adb` (platform-tools 31+), `scrcpy` 5.0+ | Python 3.9+, `BeamWin`, `WarpKMWin`, `DeskPresence`, Raycast |
| **Linux / Headless** | Python 3.9+ (stdlib only), `adb` (platform-tools 31+) | `scrcpy` 5.0+, KDE Connect / GSConnect |
| **Android** | Android 11+ with USB or Wireless Debugging enabled | Termux (`F-Droid`), Termux:Widget, Termux:Boot, Tasker, Tailscale |

**Minimum versions.** Every mirror mode passes `--hwdec` (scrcpy 5.0) and Flex Display needs `--flex-display` / `--new-display`, so **scrcpy 5.0 or newer** is required; an older scrcpy is refused with a message naming the version found instead of failing with "Mirror exited immediately". Wireless debugging discovery uses `adb mdns services`, so use **Android platform-tools 31 or newer** (older adb works over USB; the doctor warns).

Install them with:
- macOS: `brew install android-platform-tools scrcpy`
- Windows: `winget install Google.PlatformTools Genymobile.scrcpy`
- Linux: your distribution's `adb` / `android-tools` package; distribution `scrcpy` packages are often older than 5.0, so use a [scrcpy release](https://github.com/Genymobile/scrcpy) if `--doctor` reports an old one.

**Where Pixel looks for `adb` and `scrcpy`** (first match wins): the `ADB` / `SCRCPY` environment variable, `"adb_path"` / `"scrcpy_path"` in `~/.config/pixel/config.json` (absolute paths; user-only, agents cannot change them), the package locations (Homebrew `/opt/homebrew/bin` and `/usr/local/bin`, `~/.local/bin`, MacPorts `/opt/local/bin`; WinGet on Windows), the Android SDK (`$ANDROID_HOME`, `$ANDROID_SDK_ROOT`, `~/Library/Android/sdk`, `%LOCALAPPDATA%\Android\Sdk`, `~/Android/Sdk`), then the absolute entries of `PATH`. Apps started from the Dock or at login get a minimal `PATH` on macOS, so set `"adb_path"` / `"scrcpy_path"` if your tools live somewhere else. Installing a tool while the app runs is picked up on the next *Reconnect*.

### Checking your setup (`doctor`)

```bash
pixel doctor            # macOS (add --json for machine-readable output)
PixelWin.exe doctor     # Windows
python3 mcp/pixel_mcp.py --doctor
```

The doctor runs read-only checks and prints `PASS` / `WARN` / `FAIL` with a fix for each: config file, `adb` and `scrcpy` (path, version, minimum), the phone's `adb devices` state, whether the menu bar / tray app and its agent API port are up, the auto-updater, and the optional Beam / DeskPresence companions. It exits non-zero when something fails. The report contains no serials, IP addresses or tokens (home paths are shown as `~`), so it can be pasted into a bug report; *Copy Diagnostics Report* in the menu bar / tray menu copies the same text. Agents get it from `pixel_status(diagnostics=true)`.

When no phone is usable, the apps, `reconnect` and `pixel_adb_connection(action="reconnect")` now say why instead of "Pixel not found": `adb_not_found` (install command), `device_unauthorized` (unlock the phone and accept the *Allow USB debugging?* prompt), `device_no_permissions` (Linux udev rules / `plugdev`), `device_offline`, `device_wrong_mode` (recovery/bootloader), `adb_failed`, or `no_device_found` (enable *Developer options > USB debugging*, or set `lan_ip` / `tailscale_ip`). `status --json` reports `adb_version`, `scrcpy_version` and `device_problem`.

### 2. Build & Run

**Prebuilt downloads:** tagged releases on the [Releases page](https://github.com/mischa-thisness/pixel/releases) carry `Pixel.app` (universal zip), a self-contained `PixelWin.exe` (no .NET runtime needed), the `pixel-mcp` wheel, `SHA256SUMS` and provenance attestations; see [Release builds and verifying downloads](#release-builds-and-verifying-downloads). Releases also attach a Homebrew cask (`pixel.rb`) and winget manifests to submit to a tap or `winget-pkgs`. Builds from a download do not auto-update; use the source install below for that.

**Python MCP server without a checkout** (stdlib only, Python 3.9+):
```bash
pipx install git+https://github.com/mischa-thisness/pixel     # then: pixel-mcp --doctor, pixel-mcp --print-config stdio
uvx --from git+https://github.com/mischa-thisness/pixel pixel-mcp --self-test
```
`pixel-mcp --print-config stdio` then points the client at the installed package instead of a checkout path.

#### macOS
```bash
git clone https://github.com/mischa-thisness/pixel.git
cd pixel
./macos/PixelApp/build.sh
open /Applications/Pixel.app
```
`build.sh` links the `pixel` command into `~/.local/bin`, which is not on the default macOS `PATH`; it prints the line to add to `~/.zprofile` when needed. Then run `pixel doctor`. It also records the checkout's folder in the app bundle (`PixelRepoDir` in `Info.plist`), so *Auto-Update from GitHub*, *Check for Updates* and `pixel update` find `macos/update.sh` wherever you cloned the repo (release downloads carry no such entry).
For optional 5-minute background auto-updates via LaunchAgent:
```bash
./macos/install-autoupdate.sh
```
`./macos/install-autoupdate.sh --uninstall` removes that LaunchAgent again. Both LaunchAgents are defined once, in `macos/launchagents/`: `build.sh` copies them into the app bundle, and the app's *Start at Login* and *Auto-Update from GitHub* toggles install those same files.
An update that arrives while a `scrcpy` mirror window is open is compiled once into `macos/PixelApp/dist` (`build.sh --stage-only`, recorded as `staged_sha` in `~/.local/state/pixel-updater/state.json`); later runs only check whether the window has closed, then deploy that staged bundle (`build.sh --deploy-staged`) instead of compiling again. The Windows updater does the same with `build.ps1 -StageOnly` / `build.ps1 -DeployStaged`.

#### Windows 11
```powershell
git clone https://github.com/mischa-thisness/pixel.git
cd pixel\windows
.\build.ps1
.\PixelWin\publish\PixelWin.exe --tray
```
PixelWin keeps its preferences and startup status in `%LOCALAPPDATA%\PixelWin\` and its log in `%LOCALAPPDATA%\PixelWin\Logs\pixelwin.log` (`PixelWin.exe status` and `PixelWin.exe help` print the path). Builds before this kept them in `PixelWin\publish\data\`; the first start of a newer build copies the preferences and log across once and leaves the old folder in place.

**CLI and the running app:** `pixel <command>` / `PixelWin.exe <command>` hands the command to the running menu-bar / tray app and runs it in its own process only when no app answers. Once the app has the command it is never run a second time locally: if no reply arrives within `PIXEL_CLI_TIMEOUT` seconds (default `60`, above the slowest discovery path) the CLI prints an `ERROR:` line and exits `1`, because the command may still be running in the app.

**Windows console:** `PixelWin.exe` is a GUI-subsystem program, so an interactive `cmd.exe` or PowerShell neither waits for it nor sets `%ERRORLEVEL%` / `$LASTEXITCODE` unless its output is redirected or piped (as scripts and agents usually do). For interactive use, run `pixel.cmd`, which `build.ps1` places next to `PixelWin.exe` in `windows\PixelWin\publish\`: it takes the same arguments, waits for each command and passes its exit code on (`pixel status`, `pixel mirror flex`; add that folder to `PATH` to type `pixel` anywhere). With the release download, redirect or pipe the output instead, for example `PixelWin.exe status | Out-Host` (this also sets `$LASTEXITCODE`).

For optional 5-minute background auto-updates via Scheduled Task:
```powershell
.\install-autoupdate.ps1    # from the pixel\windows folder above
```
`install-autoupdate.ps1` is the only definition of `\PixelWin-Updater`: the app's auto-update toggle runs it with `-RegisterOnly` (register the task without the initial update), and `-Uninstall` removes the task.
Run PixelWin and these scripts as your normal user; PixelWin refuses to run elevated and registers its scheduled tasks with `RunLevel Limited`. **Upgrading:** older versions registered `\PixelWin-Tray` / `\PixelWin-Updater` with `RunLevel Highest` when started as administrator. The first elevated start of a newer build (for example the old `Highest` tray task at the next logon, or `build.ps1 -RestartTray`) switches both tasks to `Limited` and restarts the tray unelevated. To do it by hand, run `install-autoupdate.ps1` once from an elevated PowerShell, or delete the tasks in Task Scheduler and turn *Start at Login* / auto-update on again.

#### Cross-Platform Headless / Linux MCP Server
```bash
python3 mcp/pixel_mcp.py --self-test
python3 mcp/pixel_mcp.py --http --port 18434
```

#### Android / Termux Mesh Companion
```bash
pkg install -y git
git clone https://github.com/mischa-thisness/pixel.git ~/pixel
mkdir -p ~/.config/pixel-mesh
cp ~/pixel/config/pixel-mesh.env.example ~/.config/pixel-mesh/config.env
chmod 600 ~/.config/pixel-mesh/config.env
# Edit ~/.config/pixel-mesh/config.env with your own peer URLs, then bootstrap:
bash ~/pixel/android/termux/install-autoupdate.sh
```

The phone side is built to let Android deep-sleep:
- **Updates are on demand** (`mesh update`, the *10 Update All Devices* widget, or Termux:Tasker `update-mesh.sh`). For a background check, run `install-autoupdate.sh --periodic` (every 6 h, or `--periodic=HOURS`): it uses `termux-job-scheduler` (Termux:API app required) and only runs on an unmetered network while charging. `mesh update primary` / `secondary` run the peer's `macos/update.sh` / `windows\update.ps1` from `~/Projects/pixel` (or `~/Developer/Pixel`) / `%USERPROFILE%\Projects\pixel`; set `PIXEL_PRIMARY_REPO_DIR` / `PIXEL_SECONDARY_REPO_DIR` (or `PIXEL_REMOTE_REPO_DIR` for both) in `config.env` when the repo lives elsewhere.
- **The Termux wake lock is opt-in.** Without it sshd may not answer while the phone dozes (this affects the Termux SSH clipboard tier). Set `PIXEL_WAKE_LOCK=1` in `~/.config/pixel-mesh/config.env` to hold it from boot, or hold it only while charging with a Tasker *Power: Any* profile that runs `~/.termux/tasker/wake-lock.sh` (exit task `wake-unlock.sh`).
- **`android/setup/finish_pixel_install.sh` exempts only Termux, Tasker and Tailscale from Doze.** List more apps with `PIXEL_DOZE_EXEMPT_PACKAGES="pkg1 pkg2"`.
- **Sideloaded APKs are hash-checked.** `finish_pixel_install.sh` installs an APK only when its SHA-256 matches a line in `SHA256SUMS` in the APK folder (`PIXEL_APK_DIR`, default `~/pixel-10-pro-setup/apks`). Copy the hashes from the publisher (F-Droid package page, GitHub release). **Upgrading:** without that file the APKs are skipped; the Restricted Settings and Doze steps still run.
- **`android/setup/linux-setup.sh` opens KDE Connect (1714-1764) only to the phone.** It takes the phone's Tailscale address as its argument, rejects anything that is not an IP address, allows the ports in ufw from that address only and removes the older allow-from-any-tailnet-peer rules. Without an address it leaves the firewall alone. The passwordless `loginctl unlock-session` run-command it prints is an opt-in: whoever controls the paired phone can then unlock the desktop.
- **Check the setup with `mesh doctor`** (hosts, token file, helpers; offline, never prints the token) and `mesh help`. Neither needs the mesh token, nor do `mesh apollo` and `mesh update phone`. `status`, `ask`, `exec` and remote updates talk to a separate peer server on each host (`GET /v1/status`, `POST /v1/exec`, `POST /v1/agy` over HTTPS with `Authorization: Bearer <mesh token>`), and `display` / `bookcast` to a BookCast server; neither server is part of this repository.
- **Tokens:** the mesh token (`PIXEL_MESH_TOKEN_FILE`) also authorises `/v1/exec` on the peers, so it goes only to the peer hosts, only over `https://` (`PIXEL_MESH_ALLOW_HTTP=1` allows `http://`), and a token file readable by other users is reset to `0600`. BookCast gets its own token in `PIXEL_BOOKCAST_TOKEN_FILE` (default `~/.config/pixel-mesh/bookcast-token`), and `mesh bookcast` opens the bare BookCast URL: sign in to the PWA once in the browser. **Upgrading:** `mesh display` stops working until that file exists (issue a BookCast-only token on the BookCast server), `mesh bookcast` no longer appends `?token=`, and an `http://` peer URL is refused until you switch it to `https://` or set `PIXEL_MESH_ALLOW_HTTP=1`. Rotate the mesh token if `mesh bookcast` was used before, since it was in the browser history.
- **`allow-external-apps` is opt-in.** Earlier updaters copied `termux.properties.example` (`allow-external-apps=true`) into `~/.termux/termux.properties`, which lets any app holding Termux's `RUN_COMMAND` permission run commands as Termux. The updater no longer does; widgets and Termux:Tasker scripts do not need it. If an earlier version seeded it, the update log says so once: remove the line and run `termux-reload-settings` unless an app needs it.
- **Widgets:** `shortcuts/` holds 07-10 and `shortcuts/tasks/` 01-06, numbered as one list across both folders. The display widgets are now named *02 Host Phone Res*, *03 Host Desk Res*, *04 Host Virtual 20x9* and *05 Host Wake* (formerly *Mac ...*); the next update removes the old copies.
- **Limit sshd.** The Termux:Boot script starts `sshd` on port 8022 on every interface. Set `PIXEL_SSHD_LISTEN=<phone's Tailscale IP>` (comma-separated for several) in `config.env` to listen only there (retried for about five minutes at boot while Tailscale comes up), and `PIXEL_SSHD_PASSWORD_AUTH=no` for key-only logins once your public key is in `~/.ssh/authorized_keys`.
- **No GitHub key is needed.** The repository is public, so the installer clones it and the updater fetches it over HTTPS. For a fork set `PIXEL_REPO_SLUG=owner/repo` (environment or `config.env`). Only for a private fork set `PIXEL_REPO_SSH=1`: the installer then creates a read-only deploy key for you to add to that repository, and SSH checks GitHub's host key strictly against [`android/termux/github_known_hosts`](android/termux/github_known_hosts) instead of trusting whatever answers the first connection.

**Upgrading (transport):** earlier installers cloned over SSH with a deploy key that only the repository owner could add, and accepted GitHub's host key on first use. The next update (or a re-run of `install-autoupdate.sh`) switches such a checkout's `origin` to `https://github.com/<owner>/<repo>.git` when that URL is reachable, unless `PIXEL_REPO_SSH=1` is set; afterwards remove the deploy key from the repository's *Settings → Deploy keys* and delete `~/.ssh/id_ed25519_pixel_ro*` on the phone.

**Upgrading:** earlier versions polled GitHub from cron every 10 minutes, held a wake lock permanently and exempted 11 apps from Doze. The first update after this change removes the cron entry and releases the wake lock once (unless `PIXEL_WAKE_LOCK=1` is set); re-run `finish_pixel_install.sh` to drop the extra Doze exemptions.

#### What the auto-updaters deploy
The macOS, Windows and Termux updaters follow the **`stable`** branch, not `main`. CI fast-forwards `stable` to a `main` commit only after every job passed for it: the Linux checks, the macOS Swift build and the Windows single-file publish with a `PixelWin.exe status --json` smoke test. After installing, the macOS and Windows updaters restart the menu-bar / tray app and wait up to 30 s (`PIXEL_UPDATE_HEALTH_TIMEOUT`) for `pixel status --json` / `PixelWin.exe status --json` to report `tray_running: true`. If it does not, they restore the previous `Pixel.app` / `PixelWin.exe`, restart it and record the update as `failed` (the same commit is not retried until a newer one lands or you pass `--force` / `-Force`). Only the menu-bar / tray app is restarted: `pixel mcp` / `PixelWin.exe --mcp` stdio servers and CLI calls that run the same binary keep running (on the previous build) until their client restarts them. On Windows the old `PixelWin.exe` is renamed to `PixelWin.exe.bak` rather than overwritten, so a running stdio server cannot block the swap. The Termux updater syntax-checks every script before installing any of them.

The updaters deploy exactly the release commit, never whatever happens to be checked out. Before installing they require a clean working tree, a checkout that is on the release branch or `main` (not a feature branch or a detached HEAD), and a `HEAD` that is the release commit or an ancestor of it; they then fast-forward to that commit. Otherwise nothing is built and the state is recorded as `branch_skipped` (or `dirty_skipped`) with the reason, shown in the menu-bar / tray banner, `status` and `doctor`; `--check` prints `BRANCH_SKIPPED`. **Upgrading:** a development checkout on `main` with commits that are not yet on `stable` (unpushed, or pushed but not yet promoted by CI) used to be built as is; it is now skipped until `stable` has caught up with it. Keep a separate clean clone for deployment if you develop in the same folder.

Set `PIXEL_UPDATE_BRANCH` in the updater's environment to follow another branch (for example `main` to get every push, unverified). **Upgrading:** until `stable` exists on the remote, the updaters keep following `main` and log that they did so; it is created by the first green CI run on `main` after this change.

#### Signed release tags (recommended)
Following `stable` trusts whoever can push to GitHub. To deploy only releases you signed yourself, sign release tags with an SSH key and give every device an allowed-signers file **outside the checkout**:

```bash
# Once, on the machine you release from (git >= 2.34):
git config gpg.format ssh
git config user.signingkey ~/.ssh/id_ed25519.pub
git tag -s v1.5.0 -m "Pixel v1.5.0" && git push origin v1.5.0

# On every device (macOS, Termux; Windows: %USERPROFILE%\.config\pixel\allowed_signers):
mkdir -p ~/.config/pixel
echo 'release@example.invalid namespaces="git" ssh-ed25519 AAAA...your-public-key...' > ~/.config/pixel/allowed_signers
chmod 600 ~/.config/pixel/allowed_signers
```

Once that file exists (or the path in `PIXEL_UPDATE_ALLOWED_SIGNERS`), the macOS, Windows and Termux updaters ignore `stable` and deploy the newest `vMAJOR.MINOR.PATCH` tag on `origin`, after fetching it and checking with `git verify-tag` that it is an SSH-signed annotated tag from a key in that file. Lightweight, GPG-signed or unverifiable tags, a newest tag that fails the check (the updaters do not fall back to an older one), a signers file inside the repository, or (macOS/Termux) one writable by other users stop the update with state `failed` and the reason; nothing from the new commit is built or installed. The check also runs when `HEAD` already is the tag's commit. Set `PIXEL_UPDATE_REQUIRE_SIGNED=1` to refuse updates while the file is missing instead of following `stable`. Verification needs `ssh-keygen` on `PATH` (OpenSSH; Git for Windows and Termux's `openssh` package provide it). Also turn on branch protection for `main` with required status checks and required signed commits in the GitHub settings. **Upgrading:** nothing changes until you create the allowed-signers file; create it only after you have pushed a signed tag, or updates stop until one exists.

The Termux updater installs only the files listed in [`android/termux/install-manifest.txt`](android/termux/install-manifest.txt) (CI checks that it matches the tracked scripts), and a `bin/` entry never replaces an existing command in `$PREFIX/bin` that the updater did not install itself (recorded in `~/.local/state/pixel-updater/installed-bin.txt`; `mesh` from earlier versions is accepted). New scripts under `android/termux/` must be added to the manifest.

#### Release builds and verifying downloads
Pushing a `vMAJOR.MINOR.PATCH` tag runs [`.github/workflows/release.yml`](.github/workflows/release.yml) (or start it from the Actions tab with an existing tag). It refuses a tag that differs from the versions in `PixelWin.csproj`, `Info.plist` and `pixel_mcp.py`, then builds:

- `Pixel-<version>-macos-universal.zip`: `Pixel.app` for Apple silicon and Intel (`build.sh --stage-only --universal`), hardened runtime, signed with your Developer ID and notarized + stapled when the secrets below exist, otherwise ad-hoc signed.
- `PixelWin-<version>-win-x64.exe`: self-contained single file (`build.ps1 -StageOnly -SelfContained`, no .NET runtime needed), Authenticode-signed when the secrets below exist.
- `pixel_mcp-<version>-py3-none-any.whl`: the Python MCP server as the `pixel-mcp` command (`pipx install <wheel URL>`).
- `pixel.rb` (Homebrew cask) and `<id>.yaml`, `<id>.locale.en-US.yaml`, `<id>.installer.yaml` (winget, id `<owner>.PixelWin` or the variable `PIXEL_WINGET_ID`), rendered with the assets' hashes. Publishing them is manual: copy `pixel.rb` to `Casks/` in your tap, and open a pull request with the three winget files on `microsoft/winget-pkgs` (official Homebrew casks and smooth SmartScreen/Gatekeeper behaviour need the signed, notarized builds).
- `SHA256SUMS` and a [build provenance attestation](https://docs.github.com/actions/security-for-github-actions/using-artifact-attestations) for every asset.

The assets go to a **draft** GitHub release that you review and publish; set the repository variable `PIXEL_RELEASE_PUBLISH=1` to publish directly. The release notes state which assets are signed and notarized. To verify a download: compare `shasum -a 256 <file>` (Windows: `Get-FileHash <file> -Algorithm SHA256`) with `SHA256SUMS`, and run `gh attestation verify <file> --repo mischa-thisness/pixel`, which proves the file was built by this repository's release workflow from the tagged commit.

Signing is optional and switched on by repository secrets (Settings > Secrets and variables > Actions); without them the workflow still releases, with a warning. Set the variable `PIXEL_RELEASE_REQUIRE_SIGNING=1` to make missing signing fail the release instead.

| Secret | Used for |
|---|---|
| `MACOS_CERT_P12_BASE64`, `MACOS_CERT_PASSWORD` | Base64 of your *Developer ID Application* certificate + private key exported as `.p12`, and its export password |
| `MACOS_SIGN_IDENTITY` | The identity name, e.g. `Developer ID Application: Example Name (TEAMID1234)` |
| `APPLE_NOTARY_KEY_P8_BASE64`, `APPLE_NOTARY_KEY_ID`, `APPLE_NOTARY_ISSUER_ID` | An App Store Connect API key (`.p8`, base64) with its key ID and issuer ID, for `notarytool` |
| `WINDOWS_CERT_PFX_BASE64`, `WINDOWS_CERT_PASSWORD` | Base64 of an Authenticode code-signing `.pfx` and its password (variable `PIXEL_WINDOWS_TIMESTAMP_URL` overrides the RFC 3161 timestamp server) |

Local builds use the same options: `PIXEL_CODESIGN_IDENTITY="Developer ID Application: ..." ./macos/PixelApp/build.sh` signs with your identity instead of ad hoc, `--universal` builds both architectures, and `.\build.ps1 -SelfContained` bundles the .NET runtime. **Upgrading:** `build.sh` now signs with the hardened runtime and `macos/PixelApp/Pixel.entitlements` (Apple events only, for the Termux SSH button that drives Terminal) and builds for the Mac's own architecture, so Intel Macs can build it too. The first time the rebuilt app opens the SSH session in Terminal, macOS may ask again whether Pixel may control Terminal. The auto-updaters still build from source; they do not download release assets yet.

**Keeping macOS permissions across updates:** an ad-hoc signature changes with every rebuild, so after an auto-update macOS may ask again for, or silently withhold, Pixel's *Local Network* permission (Wireless debugging over `lan_ip`, Bonjour discovery of the phone, the Tasker bridge) and its Terminal automation permission. To keep them, create a code-signing certificate once (Keychain Access > Certificate Assistant > Create a Certificate…, type *Code Signing*; a self-signed one is enough) and put its name on the first line of `~/.config/pixel/codesign-identity`. `build.sh` then signs with it whenever `PIXEL_CODESIGN_IDENTITY` is not set, including unattended updates (allow `codesign` to use the key when macOS asks), and falls back to ad hoc with a warning if the certificate is missing. When a connect to `lan_ip` fails with *No route to host*, Pixel reports `local_network_blocked` with the System Settings > Privacy & Security > Local Network switch to check.

---

## Configuration (`~/.config/pixel/config.json`)

Both `Pixel.app`, `PixelWin.exe`, and `mcp/pixel_mcp.py` share the exact same config schema at `~/.config/pixel/config.json` (with automatic read fallback to legacy `~/.config/pixel-bridge/config.json`; see [config/config.example.json](config/config.example.json)):

- **One file, read and written the same way everywhere:** settings come from `~/.config/pixel/config.json` when it exists, otherwise from the legacy `~/.config/pixel-bridge/config.json` (never both; with `PIXEL_CONFIG_PATH` only that file). Writes made through the API (`pixel_config` `set`, `pin_serial`, mesh `set_host` / `remove_host`) change only the keys they name in that raw file: defaults are not filled in, and the `PIXEL_ADB_SERIAL` / `PIXEL_MCP_PORT` environment overrides are never saved. The first write on a legacy-only setup copies the legacy settings into `~/.config/pixel/config.json` (the legacy file is left in place). Before each write the previous file is kept as `config.json.bak` (owner-only). If the file does not parse or has a wrongly typed key at write time, nothing is written and the call answers `config_parse_error`. **Upgrading:** the Python server used to merge the legacy file under the primary one; it now reads only one of them like the desktop apps, so move any keys that exist only in the legacy file into `~/.config/pixel/config.json`. A config.json written by an older Python server may contain the defaults and env overrides it saved; remove the keys you did not set yourself.

1. **Zero-Config USB Auto-Detect:** Leave `"device_serial": ""` (default) to automatically select the first online USB device (or set `PIXEL_ADB_SERIAL` / `"device_serial"` to pin a specific device).
2. **Wireless LAN & Tailscale ADB:** Set `"lan_ip"` (e.g. `"192.168.1.20"`) and/or `"tailscale_ip"` (e.g. `"100.64.0.20"`) for automatic rotating-port `adb mdns services` and WAN Tailscale reconnection.
   - **Which wireless endpoints are trusted:** reconnect only connects to an advertised Wireless debugging endpoint when its address is your `lan_ip` / `tailscale_ip` / `tailscale_dns` (the pinned phone's own advertisement, `adb-<device_serial>-…`, is tried first); other advertisements only lend their port to those configured addresses. With `device_serial` set, a different network device is never picked in its place (a USB device still is). mDNS auto-connect serials such as `adb-<serial>-<id>._adb-tls-connect._tcp` are reported as `Wi-Fi LAN`, not `USB`, and offline ones are pruned on reconnect. Pinning such a serial through `pin_serial` needs `agent_allow_device_config`, like any network serial. **Upgrading:** if you relied on reconnect picking up an unconfigured phone over mDNS, set `device_serial` to the phone's USB serial (or set `lan_ip`); phones you have paired with this computer are still auto-connected by adb itself.
   - `"adb_path"` / `"scrcpy_path"` (default `""`): absolute path of `adb` / `scrcpy` (`adb.exe` / `scrcpy.exe` on Windows) when they are not found automatically (see *Where Pixel looks for adb and scrcpy* above; the `ADB` / `SCRCPY` environment variables win). User-only: not changeable through `pixel_config`. A path that does not exist is ignored and reported by `doctor`.
   - **Tasker clipboard bridge** (`tasker_port`, default `1821`; token `tasker_token` in `~/.config/pixel/secrets.json`): plain HTTP, so it is only sent to `tailscale_ip`, and only when that is an IP address in the Tailscale ranges (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`); hostnames are not used. `"tasker_auth"` (default `"bearer"`) sends the token as `Authorization: Bearer` / `X-Token` as before. Set `"hmac"` to send a signature instead, so the token never crosses the network: `X-Pixel-Auth: hmac-sha256-v1`, `X-Pixel-Timestamp` (Unix seconds), `X-Pixel-Nonce` (32 hex characters) and `X-Pixel-Signature` = lowercase hex HMAC-SHA256 with the token as key over `METHOD\nPATH\nTIMESTAMP\nNONCE\nhex(SHA256(body))` (five lines joined by `\n`, no trailing newline; GET bodies are empty). Your Tasker profile must recompute it, reject timestamps more than 60 s off and nonces it has already seen. Test vector: token `example-tasker-token`, `POST`, `/clipboard/set`, `1700000000`, nonce `00112233445566778899aabbccddeeff`, body `{"text": "hi"}` gives `ce13c7ef586009e1df022600df2f05416266b2e5fcf4eb94c38d354da1490e6f`. `"tasker_allow_lan"` (default `false`) also tries `lan_ip` (a private IPv4/ULA address only) and is honoured only together with `"tasker_auth": "hmac"`; the clipboard text itself still travels unencrypted on the LAN. Both keys are user-only. **Upgrading:** the bridge no longer falls back to `lan_ip`, and a `tailscale_ip` that is a hostname or outside the Tailscale ranges is no longer used for it; the Termux SSH and Portal tiers are unchanged.
   - **WarpKM peer on the phone** (macOS app, user-only keys): `"warpkm_listen"` (default `"auto"`) decides where the `warpkm-android` helper pushed to the phone listens on port `48890`. `"auto"` binds it to `tailscale_ip` when that is an IP in the Tailscale ranges, otherwise to `lan_ip` when that is a private IP; `"tailnet"` or `"lan"` force one of the two; `"all"` listens on every interface of the phone as before. With no usable address the peer is not started. `"warpkm_android_sha256"` (default `""`): when set, the local `warpkm-android` binary is pushed only if its SHA-256 (hex) matches. **Upgrading:** the helper used to listen on all interfaces; if your Macs reach the phone on the LAN while `tailscale_ip` is set, set `"warpkm_listen": "lan"` (or `"all"`) and point the `pixel` peer in WarpKM at that address.
3. **AI Agent & MCP Guardrails** (user-only: none of the `agent_*` keys, `unredacted_notifications`, `transfer_dir`, `mesh_hosts`, `mesh_token_origins`, `adb_path`, `scrcpy_path`, `tasker_auth`, `tasker_allow_lan`, `warpkm_listen` or `warpkm_android_sha256` can be changed through `pixel_config` or any other API call; edit the file yourself):
   - `"agent_tool_profile"` (default `"read_only"`): `"read_only"` lets agents read state only (status, session status, device lists, notification `list`, clipboard `get`, app lists, captures without `output_path`, file `list`, mesh `list_hosts`/`probe_status`, config `get`); every other tool call answers `agent_read_only_profile`. Set `"full"` to allow the acting tools (the `agent_allow_*` switches below still apply). Any other value counts as `"read_only"`. **Upgrading:** this used to be effectively `"full"`; add `"agent_tool_profile": "full"` if your agents start mirrors, open URLs, send input or transfer files.
   - `"agent_mcp_enabled"` (default `true`): Master kill switch. When `false`, `/mcp` and `/api/v1/*` answer `503 agent_mcp_disabled` and the stdio servers refuse every tool call, also when the desktop app is not running.
   - `"agent_mcp_port"` (default `18434`, env `PIXEL_MCP_PORT`): Loopback HTTP MCP/REST/SSE port. If the port is already in use the server does not start (it never moves to another port); the reason is written to the app log.
   - `"agent_remote_token"` (default `""`, env `PIXEL_MCP_TOKEN`): Bearer token required on every request, loopback included. Leave blank to use the generated token in `~/.config/pixel/agent-token` (created on first start, readable only by you), or set your own strong secret. Binding to a non-loopback address (`PIXEL_MCP_HOST=0.0.0.0`, or better the machine's tailnet IP) additionally requires that you set this key or `PIXEL_MCP_TOKEN` yourself to at least 32 random characters; remote mode is plain HTTP, so use it only over a tailnet/VPN or behind a TLS proxy, and remote clients are throttled after 10 failed token attempts per minute.
   - `"agent_allow_input"` (default `true`): Enable or block `pixel_input` tap/swipe/text/keyevent injection and `pixel_apps` `force_stop`.
   - `"agent_allow_camera"` (default `false`): Must be `true` before an agent can start the `webcam` session (phone camera) through `pixel_sessions`. The tray/menu-bar and CLI controls are not affected.
   - `"agent_allow_connection_changes"` (default `true`): Set to `false` to stop agents from toggling Wi-Fi/Bluetooth (`pixel_system`) and from changing the ADB transport (`pixel_adb_connection` `connect_wireless`, `switch_usb`, `pin_serial`). `reconnect` and `list_devices` stay available.
   - `"agent_allow_file_transfer"` (default `true`): Controls `pixel_files` (strictly confined to `/sdcard/` and `/storage/emulated/0/` on the phone, and to the transfer directory on the computer).
   - `"unredacted_notifications"` (default `false`): Show full notification text (including one-time codes Android marks sensitive) in the tray/menu-bar list and the `notifications` CLI. Off by default; this setting never applies to agents.
   - `"agent_unredacted_notifications"` (default `false`): Hand agents (`pixel_notifications` `list`, `pixel_status` `include_notifications`) the unredacted text. When `false` agents get Android's redacted view. **Upgrading:** both notification settings used to default to `true`; set them back yourself if you want the old behaviour.
   - `"agent_mask_notification_codes"` (default `true`): Replace digit runs that look like one-time codes (4-10 digits, optionally split by spaces or dashes) in agent-facing notification titles and text with `[code hidden]`.
   - `"transfer_dir"` (default `""` = `~/Pixel/Transfers`, env `PIXEL_TRANSFER_DIR`): The only local directory `pixel_files` may push from or pull into (plus `<temp>/pixel-captures` for captures). Put files there before asking an agent to push them. Not changeable through `pixel_config`.
   - `"agent_allow_device_config"` (default `false`): When `false`, agents cannot change `device_serial`, `usb_serial`, `lan_ip`, `tailscale_ip` or `tailscale_dns` through `pixel_config`, and `connect_wireless` / `pin_serial` only accept the addresses already in this file. Not changeable through `pixel_config`.
   - `"mesh_hosts"` (alias → `http(s)://host[:port][/path]`): Peers that `pixel_mesh_command` `probe_status` checks. URLs with credentials, a query or a fragment are rejected. Agents can only add or remove hosts with `set_host` / `remove_host` when `"agent_allow_mesh_config"` (default `false`) is `true`.
   - `"mesh_token_origins"` (default `[]`): The only origins (`https://host[:port]`, no path) that may receive the mesh bearer token (`~/.config/antigravity-mesh/token`, which also authorises `/v1/exec` on the peers). `probe_status` sends every other host, and every plain `http://` host, its status request without the token, and it never follows redirects. **Upgrading:** list your peers here if their status endpoints need the token; until then their probes report `401`.
   - **Invalid config file = API off:** if the config file exists but is not valid JSON, or a known key has the wrong type (for example `"agent_mcp_enabled": "false"` or `"adb_port": "5555"`), the agent API is disabled (`503 agent_config_invalid`) and every guardrail is treated as off until you fix the file. The reason is written to the app log and shown as a banner; nothing falls back to the permissive defaults. The former `"agent_allow_shell"` key has been removed (it never gated anything; there is no raw shell tool) and is ignored if still present.
4. **Termux Peer Mesh (`~/.config/pixel-mesh/config.env`):** Copy [config/pixel-mesh.env.example](config/pixel-mesh.env.example) and set `PIXEL_PRIMARY_URL`, `PIXEL_SECONDARY_URL`, `PIXEL_BOOKCAST_URL`, and `PIXEL_APOLLO_URL` for your own hosts.

---

## Security Model

- **Zero Cloud:** All ADB, `scrcpy`, Tasker/Termux, and MCP/REST/SSE traffic stays strictly on USB, your local LAN, or your private Tailscale mesh.
- **Loopback-Only Default, Mandatory Token & CSRF Defense:** All HTTP endpoints bind to `127.0.0.1` by default, require `Authorization: Bearer <token>` on every route from every caller (`401 unauthorized` otherwise), reject browser `Origin:` headers (`403 browser_origin_forbidden`) and `Host:` names other than `localhost`, IP addresses and the names in `PIXEL_MCP_ALLOWED_HOSTS` (`403 host_not_allowed`, DNS-rebinding defence), accept only `Content-Type: application/json` POST bodies (`415`), and send `Cache-Control: no-store`.
- **Prompt-Injection Hygiene:** Text from the phone or a remote host (notifications, clipboard, UI XML, file names, command output, mesh responses) is returned to agents inside a labelled `untrusted_content` envelope, the server instructions and skill tell agents never to follow instructions found there, agent tools are read-only unless the user sets `agent_tool_profile` to `full`, and notification one-time codes are masked for agents by default.
- **Least-Privilege Guardrails & Secret Redaction:** `pixel_files` enforces strict `/sdcard/` sandboxing with traversal checks and confines local files to the transfer directory (`~/Pixel/Transfers`), `pixel_input` is gated by `agent_allow_input`, guardrails are enforced inside the tool executor for every transport and cannot be changed through the API, and `pixel://config` / `GET /api/v1/config` automatically redact secret tokens.
- **User-Isolated IPC:** macOS uses a `0600` Unix domain socket in a private `0700` folder (`~/Library/Application Support/PixelApp/pixelapp.sock`, peer uid checked on both ends); Windows uses a user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`).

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
- [SECURITY.md](SECURITY.md) — Security architecture and reporting policy.
- [CONTRIBUTING.md](CONTRIBUTING.md) — Development workflow and PR verification checklist.
- [LICENSE](LICENSE) — MIT License.
