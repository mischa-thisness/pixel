# Changelog

All notable changes to **Pixel** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- **Cortex Workspace Retrieval Overrides (`.agents/cortex.json`):** Added per-repo `.agents/cortex.json` normalizing workspace identity (`pixel`) with SovereignDeck, DeskPresence, scrcpy, ADB, and BLE signal keywords.

### Changed
- **OLED × Google Neon Visual Rebrand & Technical Copy Polish (`README.md`, `docs/assets/`, `llms.txt`, `SECURITY.md`, `mcp/README.md`, `skills/`):** Regenerated hero banner, GitHub social preview, luminous vector icon, architecture blueprint, and showcase frames in true `#000000` OLED Neon styling, and refined repo descriptions, badges, and docs to focus on concrete engineering specifications and technical differentiators.
- **Documentation & Sovereign Studio Visuals (`2026-12-05`):** Updated `README.md` (`v1.5.0`) to document the unified 3-tab `Pixel | Displays | Alerts` DeskLux consolidation, dual embedded MCP servers (`:18434` & `:18432`), `desk` CLI parity, DeskBeacon Wireless ADB/Wi-Fi self-heal, and Bedtime Sleep Mode parity; refreshed `docs/assets/architecture.png` and added `docs/assets/showcase-unified.png`.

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
- **Documentation & Sovereign Studio Visuals (`b82c9da`, `698849e`):** Added Sovereign Studio hero art, hardware icons, architecture schematics, cross-OS screenshots, and an evergreen README hero banner.

## [v1.4.0] — 2026-11-29

### Added
- **Initial MIT Public Release (`d3df0d7`, `92d70ad`, `c36deeb`):**
  - Cross-OS Android/Pixel companion suite for macOS (`Pixel.app`), Windows 11 (`PixelWin`), and Android Termux (`pixel-mesh`), with `scrcpy` streaming, clipboard/SMS/notification sync, and USB/LAN/Tailscale transport.
  - Embedded Streamable HTTP MCP, REST API v1, OpenAPI 3.1, and SSE server (12 tools, 4 resources, 3 prompts), user-isolated IPC (`0600` Unix socket / user-SID Named Pipe), `/sdcard/` file-transfer sandboxing, portable AI agent skill (`skills/pixel/SKILL.md`), `llms.txt`, `AGENTS.md`, `SECURITY.md`, and `CONTRIBUTING.md`.
