# Changelog

All notable changes to **Pixel** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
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
