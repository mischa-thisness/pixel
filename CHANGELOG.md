# Changelog

All notable changes to **Pixel** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [2.0.0] - 2026-12-16

### Added
- **Native Android Companion Consolidation (`android/Homelab`, `v3.7.0`):** Consolidated the native Compose/Glance Android Homelab companion (DeskBeacon signed BLE, `:1822` Tailscale HTTP/MCP bridge, Shizuku UID 2000 shell bridge, SMS/MMS/RCS sync engine, 9 Material You widgets, 7 Quick Settings tiles) into `android/Homelab/`, parameterizing all personal hostnames, IPs, and endpoints into runtime `SharedPreferences` / `ProvisionReceiver` / `POST :1822/provision` with zero PII in source.
- **Warp for Android (`android/Warp`, `v1.0.0`, `us.thisness.warp`):** Added a focused `#000000` OLED Material 3 4-tab Android remote cockpit (`Inputs | Displays | Sound | Room`) featuring an interactive multi-touch `WKM1` 26-byte UDP `:48890` trackpad + keyboard bar + `/dev/uhid` status, 1-tap `Display Off & Mute` and calibrated nits presets via WARP `:18433`, local Sonos Beam UPnP `:1400` + `BeamPixel` launch, Home Assistant lights/plugs with safety locks, whole-room scenes (`Focus`, `Cinema`, `Sleep`), and `WarpTileService`.
- **BeamPixel Audio Streamer (`android/BeamPixel`):** Added the `us.thisness.beampixel` low-latency `BLNK` UDP `:18422` audio streamer and Sonos Beam UPnP module under `android/BeamPixel/`.
- **Unified 18-Tool `pixel_mcp.py` (`v2.0.0`):** Unified all 12 `:18434` desktop proxy tools with 6 `:1822` Homelab/Shizuku/UI-tree/AirPods/guardrailed-shell tools (`pixel_ui_tree`, `pixel_bridge_call`, `pixel_shizuku_inspect`, `pixel_airpods_handoff`, `pixel_adb_shell`, `pixel_termux_exec`), updated default bridge port `1821 -> 1822`, added `Content-Length` + newline stdio framing, and dropped retired `pixel_sms_*` tools (owned by `messages-mesh`).
- **Automation Scripts (`scripts/`):** Moved `pixel_vibe_deploy.py` to `scripts/pixel_vibe_deploy.py` (keeping a compatibility shim at `windows/pixel_vibe_deploy.py`) and added the sanitized, config-driven `scripts/pixel_drift_audit.py` posture & telemetry diff engine.

### Removed
- **Extracted Embedded DeskLux (`12.3k` LOC) Out of `pixel`:** Removed `macos/PixelApp/Sources/DeskLux/`, `windows/PixelWin/Services/DeskLux/`, `DeskLuxViewModel.cs`, `CalibrationPatchWindow`, `OsdWindow`, the `Displays` tab, and `:18432` DeskLux wiring from both `Pixel.app` and `PixelWin`, returning desktop apps to a clean 2-tab (`Pixel | Alerts`) Android-focused suite.
- **Removed Dead Legacy Unlock Daemon:** Deleted deprecated `android/setup/legacy-sovereign-unlock/` (superseded by DeskBeacon BLE + `android/Homelab`).

## [1.6.0] - 2026-12-16

### Added
- **Couch-to-Pixel Autonomous App Builder (`windows/pixel_vibe_deploy.py`):** Added config-driven Gradle APK builder and zero-popup Shizuku UID 2000 deployer/auto-launcher (`:1822/shizuku/action` `install_apk` + `launch_pkg` with automatic ADB fallback) for voice-driven mobile app build loops.
- **Android 17 AVF Debian Linux Terminal Supercharger & Offline Field AI (`android/setup/supercharge-pixel-linux.sh`):** Added zero-secret idempotent provisioning script for Android 17's native pKVM Debian Linux Terminal (`com.android.virtualization.terminal`) with Android 16/17 shared-path auto-detection (`/mnt/shared/Download`), modern dev/agent toolchains (`git`, `rg`, `fd`, `fzf`, `tmux`, `python3`, `uv`, `node`, `mosh`, `openssh-server`), key-only SSH on port `2222`, Tailscale (`ts-up`), `pixel-bridge` CLI helper, and 100% Offline Field AI (`Ollama` ARM64 listening on `0.0.0.0:11434`, RAM-aware `qwen2.5` model pull, `offline-ai`, `offline-transcribe`, and RAM-safe `-j2` `whisper.cpp` NEON build).
- **Cortex Workspace Retrieval Overrides (`.agents/cortex.json`):** Added per-repo `.agents/cortex.json` normalizing workspace identity (`pixel`) with SovereignDeck, DeskPresence, scrcpy, ADB, and BLE signal keywords.

### Changed
- **Documentation, AI Discovery & MCP Metadata Alignment (`v1.6.0`):** Updated `README.md`, `llms.txt`, `AGENTS.md`, `mcp/README.md`, `mcp/pixel_mcp.py`, `PixelAgentServer.cs`, and `PixelAgentServer.swift` to `v1.6.0` — documenting both the `v1.5.0` unified 3-tab DeskLux `Displays` tab / `:18432` dual MCP consolidation and the `v1.6.0` Android 17 AVF Debian VM + Offline Field AI and Couch-to-Pixel APK deployer, and scrubbing marketing copy from OpenAPI/agent metadata and issue templates.
- **OLED × Google Neon Visual Rebrand & Technical Copy Polish (`README.md`, `docs/assets/`, `llms.txt`, `SECURITY.md`, `mcp/README.md`, `skills/`):** Regenerated hero banner, GitHub social preview, luminous vector icon, architecture blueprint, and showcase frames in true `#000000` OLED Neon styling, and refined repo descriptions, badges, and docs to focus on concrete engineering specifications and technical differentiators.
- **Documentation & Visual Suite Refresh (`2026-12-05`):** Updated `README.md` (`v1.5.0`) to document the unified 3-tab `Pixel | Displays | Alerts` DeskLux consolidation, dual embedded MCP servers (`:18434` & `:18432`), `desk` CLI parity, DeskBeacon Wireless ADB/Wi-Fi self-heal, and Bedtime Sleep Mode parity; refreshed `docs/assets/architecture.png` and added `docs/assets/showcase-unified.png`.

## [v1.5.0] — 2026-12-04

### Highlights
- **CI & Repo Hygiene (`cf5d6c2`):** Upgraded CI to Node 24-compatible Actions (`@v7`/`@v6`) with concurrency/timeouts, normalized `.gitattributes`, and added Dependabot & Issue/PR templates.

### Added
- **Unified Pixel + DeskLux Companion (Windows `PixelWin` & macOS `Pixel.app`):** Consolidated 3-display nits-calibrated brightness sync (`ASUS PG32UCDP`, `MacBook Pro XDR`, `Legion Pro 7 OLED`), native OSD pill, Calibration Studio, keep-awake `Displays Off` / `Wake`, global hotkeys (`Ctrl+Alt+D/-/=/L` on Windows, zero-TCC Carbon `⌃⌥⌘D` on macOS), embedded `DeskLuxAgentServer` (`127.0.0.1:18432`, 10 MCP tools + REST v1 + SSE), and unified `desk` CLI subcommand directly into `PixelWin` and `Pixel.app`, eliminating a redundant resident tray/menu-bar process on both platforms while keeping `DeskPresence` (`:18431`) strictly isolated.
- **3-Tab Unified Flyout & Popover (`Pixel | Displays | Alerts`):** Added a dedicated `Displays` tab (with `Control` and `Calibrate` sub-views) and unified tray/menu-bar context menus with 1:1 visual parity across Windows 11 WPF and macOS SwiftUI.
- **DeskBeacon Wireless ADB/Wi-Fi Self-Heal & Bedtime Sleep Mode Parity (`7456c75`):** Added DeskBeacon Wireless ADB and Wi-Fi auto-healing integration plus full UI and CLI parity for Bedtime Sleep Mode across desktop clients.

### Fixed
- **Tailscale Android HTTP Bridge Priority & ATS (`2e05690`):** Allowed Tailscale HTTP App Transport Security in `Pixel.app` and prioritized the device Tailscale IP first when connecting to the Android HTTP bridge.

### Changed
- **Documentation & Visual Assets (`b82c9da`, `698849e`):** Added visual-suite hero art, hardware icons, architecture schematics, cross-OS screenshots, and an evergreen README hero banner.

## [v1.4.0] — 2026-11-29

### Added
- **Initial MIT Public Release (`d3df0d7`, `92d70ad`, `c36deeb`):**
  - Cross-OS Android/Pixel companion suite for macOS (`Pixel.app`), Windows 11 (`PixelWin`), and Android Termux (`pixel-mesh`), with `scrcpy` streaming, clipboard/SMS/notification sync, and USB/LAN/Tailscale transport.
  - Embedded Streamable HTTP MCP, REST API v1, OpenAPI 3.1, and SSE server (12 tools, 4 resources, 3 prompts), user-isolated IPC (`0600` Unix socket / user-SID Named Pipe), `/sdcard/` file-transfer sandboxing, portable AI agent skill (`skills/pixel/SKILL.md`), `llms.txt`, `AGENTS.md`, `SECURITY.md`, and `CONTRIBUTING.md`.
