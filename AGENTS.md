# Pixel Companion Suite — Workspace Context (v2.0.0)

Read `README.md` and `mcp/README.md` for architecture, 18-tool MCP/REST endpoints, Android modules, and setup details.

## Quick Orientation
- **Public Repo (MIT):** `https://github.com/mischa-thisness/pixel` (100% Android-to-Mesh home; DeskLux extracted out to the dedicated WARP / DeskLux suite)
- **Components:**
  - **Android Apps (`android/`):**
    - `android/Homelab/` (`v3.7.0`, package `us.thisness.sovereigndeck`, launcher `Homelab`): Jetpack Compose Material 3 + Glance Material You companion with signed-BLE DeskBeacon, authenticated `:1822` Tailscale HTTP/MCP bridge, Shizuku UID 2000 shell bridge, SMS/MMS/RCS sync engine, 9 widgets, 7 QS tiles, and runtime-provisionable peer/HA/Sonos/Homelab endpoints (`MeshStateStore`, `ProvisionReceiver`, `POST :1822/provision`).
    - `android/Warp/` (`v1.0.0`, package `us.thisness.warp`, launcher `Warp`): True `#000000` OLED Material 3 4-tab remote (`Inputs | Displays | Sound | Room`) with multi-touch `WKM1` 26-byte UDP `:48890` trackpad, `/dev/uhid` status, WARP `:18433` display controls, Sonos Beam UPnP `:1400`, Home Assistant lights/plugs/scenes, and `WarpTileService`.
    - `android/BeamPixel/` (`us.thisness.beampixel`): Low-latency `BLNK` UDP `:18422` PCM audio streamer + Sonos Beam UPnP controls.
    - `android/termux/` & `android/setup/`: Config-driven Termux `mesh` CLI, shortcuts, Tasker scripts, and Android 17 AVF Debian Linux Terminal supercharger (`supercharge-pixel-linux.sh`).
  - **Windows (`windows/PixelWin/`):** Pure Android `.NET 8` WPF 2-tab (`Pixel | Alerts`) system tray app, Named Pipe IPC/CLI (`\\.\pipe\PixelWin_IPC_v1`), `Ctrl+Alt+P` global hotkey, and embedded `:18434` Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE server (`Services/PixelAgentServer.cs`, plus `--mcp` / `--mcp-config`).
  - **macOS (`macos/PixelApp/`):** Pure Android SwiftUI + AppKit 2-tab (`Pixel | Alerts`) menu bar app, `0600` Unix domain socket IPC/CLI (`/tmp/pixelapp-<uid>.sock`), `⌃⌥⌘P` Carbon hotkey, and embedded `:18434` Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE server (`Sources/PixelAgentServer.swift`, plus `pixel mcp` / `pixel mcp-config`). Keep `DeskPresence` (`:18431`) isolated in its own process.
  - **Unified Python MCP (`mcp/pixel_mcp.py`, `v2.0.0`):** Zero-dependency Python 3.9+ stdlib MCP server exposing **18 unified tools** (fast-proxying 12 core tools to `:18434/mcp` with standalone fallback + 6 `:1822` Homelab/Shizuku/UI-tree/AirPods/guardrailed-ADB/Termux tools; default bridge port `1822`; zero retired `pixel_sms_*` tools).
  - **Automation Scripts (`scripts/`):** `scripts/pixel_vibe_deploy.py` (Gradle APK builder & Shizuku UID 2000 deployer, with compatibility shim at `windows/pixel_vibe_deploy.py`) and `scripts/pixel_drift_audit.py` (config-driven posture & 24h telemetry drift diff engine).
  - **Workspace Metadata:** `.agents/cortex.json`, `llms.txt`, `mcp/README.md`, `skills/pixel/SKILL.md`.
- **Configuration & Zero-PII Rule:** All user-specific device serials, LAN/Tailscale IPs, peer names, Termux settings, mesh hosts, and secrets live strictly outside git in `~/.config/pixel/config.json` (fallback `~/.config/pixel-bridge/config.json`), `~/.config/pixel-mesh/config.env`, or runtime Android `SharedPreferences`. Never commit personal hostnames, IPs, serials, local home paths, or tokens.
- **Cross-OS Parity Rule:** CI asserts 1:1 parity between `windows/PixelWin/Services/PixelIpcServer.cs` and `macos/PixelApp/Sources/PixelIpcServer.swift` for CLI command tokens, `status --json` keys, and `notifications --json` keys.
- **Build & Verify Commands:**
  - Windows WPF: `dotnet build windows/PixelWin/PixelWin.csproj -c Release -p:EnableWindowsTargeting=true`
  - macOS App: `./macos/PixelApp/build.sh --stage-only`
  - Android Homelab APK: `(cd android/Homelab && ./gradlew assembleDebug --no-daemon)`
  - Android Warp APK: `(cd android/Warp && ./gradlew assembleDebug --no-daemon)`
  - MCP Self-Test: `python3 mcp/pixel_mcp.py --self-test`
  - Python & Shell Syntax: `python3 -m py_compile mcp/pixel_mcp.py scripts/pixel_vibe_deploy.py scripts/pixel_drift_audit.py windows/pixel_vibe_deploy.py && bash -n android/setup/supercharge-pixel-linux.sh`
