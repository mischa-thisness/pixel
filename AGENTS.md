# Pixel Companion Suite — Workspace Context (v1.6.0)

Read `README.md` and `mcp/README.md` for architecture, dual MCP/REST endpoints, and setup details.

## Quick Orientation
- **Public Repo (MIT):** `https://github.com/mischa-thisness/pixel`
- **Components:**
  - **Windows (`windows/PixelWin/`):** `.NET 8` WPF 3-tab (`Pixel | Displays | Alerts`) system tray app combining Pixel control with consolidated **DeskLux** 3-display nits brightness sync (`Services/DeskLux/`), Named Pipe IPC/CLI (`\\.\pipe\PixelWin_IPC_v1`, including `desk` CLI & `desk-presence` Bedtime Sleep Mode parity), and dual embedded Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE servers (`Services/PixelAgentServer.cs` on `:18434` + `Services/DeskLux/DeskLuxAgentServer.cs` on `:18432`, plus native `--mcp`, `desk --mcp`, and `--mcp-config`).
  - **macOS (`macos/PixelApp/`):** SwiftUI + AppKit 3-tab (`Pixel | Displays | Alerts`) menu bar app combining Pixel control with consolidated **DeskLux** (`Sources/DeskLux/`), `0600` Unix domain socket IPC/CLI (`/tmp/pixelapp-<uid>.sock`), Tailscale HTTP ATS + Tailscale-IP-first priority for DeskBeacon (`:1822`) Wireless ADB/Wi-Fi self-heal, and dual embedded Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE servers (`Sources/PixelAgentServer.swift` on `:18434` + `Sources/DeskLux/DeskLuxAgentServer.swift` on `:18432`, plus native `pixel mcp` & `pixel mcp-config`). Keep `DeskPresence` (`:18431`) isolated in its own process.
  - **Universal Python MCP (`mcp/pixel_mcp.py`, `v1.6.0`):** Zero-dependency Python 3.9+ stdlib MCP server supporting stdio (proxies `:18434/mcp` with full standalone ADB/scrcpy/Beam/config fallback), `--http`, `--print-config`, and isolated `--self-test`.
  - **Couch-to-Pixel Autonomous APK Deployer (`windows/pixel_vibe_deploy.py`):** Config-driven Python Gradle APK builder (`gradlew assembleDebug`/`assembleRelease` or `--apk`) and silent Shizuku UID 2000 deployer/auto-launcher via DeskBeacon `:1822/shizuku/action` (`install_apk` + `launch_pkg`) with automatic `adb install -r -t` + `monkey` fallback and `--json` output.
  - **Android (`android/termux/`, `android/setup/`):** Config-driven Termux `mesh` CLI (`~/.config/pixel-mesh/config.env`), Termux:Widget shortcuts, Termux:Tasker scripts, boot daemon launcher, and the Android 17 AVF Debian Linux Terminal supercharger (`android/setup/supercharge-pixel-linux.sh`: Ollama ARM64 `:11434`, RAM-aware `qwen2.5`/`llama3.2`, `whisper.cpp` NEON, key-only SSH `:2222`, Tailscale `ts-up`, `pixel-bridge` CLI).
  - **Workspace Metadata:** `.agents/cortex.json` (workspace retrieval overrides), `llms.txt`, `mcp/README.md`, `skills/pixel/SKILL.md`.
- **Configuration & Zero-PII Rule:** All user-specific device serials, LAN/Tailscale IPs, Termux settings, mesh hosts, and agent guardrails live strictly outside the repo in `~/.config/pixel/config.json` (with backward-compatible read fallback to `~/.config/pixel-bridge/config.json`; schema in `config/config.example.json`) and `~/.config/pixel-mesh/config.env` (`config/pixel-mesh.env.example`). Never commit personal hostnames, IPs, serials, local home paths, or tokens.
- **Cross-OS Parity Rule:** CI asserts 1:1 parity between `windows/PixelWin/Services/PixelIpcServer.cs` and `macos/PixelApp/Sources/PixelIpcServer.swift` for CLI command tokens, `status --json` keys, and `notifications --json` keys. Keep both platforms synchronized.
- **Build & Verify Commands:**
  - Windows WPF: `dotnet build windows/PixelWin/PixelWin.csproj -c Release -p:EnableWindowsTargeting=true`
  - macOS App: `./macos/PixelApp/build.sh --stage-only`
  - MCP Self-Test: `python3 mcp/pixel_mcp.py --self-test`
  - Python & Shell Syntax: `python3 -m py_compile mcp/pixel_mcp.py windows/pixel_vibe_deploy.py && bash -n android/setup/supercharge-pixel-linux.sh`
