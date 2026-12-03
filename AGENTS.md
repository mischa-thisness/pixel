# Pixel Companion Suite — Workspace Context

Read `README.md` and `mcp/README.md` for architecture, MCP/REST endpoints, and setup details.

## Quick Orientation
- **Public Repo (MIT):** `https://github.com/mischa-thisness/pixel`
- **Components:**
  - **Windows (`windows/PixelWin/`):** `.NET 8` WPF system tray app, Named Pipe IPC/CLI (`\\.\pipe\PixelWin_IPC_v1`), and embedded Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE server (`Services/PixelAgentServer.cs`, port `18434`, plus native `--mcp` stdio & `--mcp-config`).
  - **macOS (`macos/PixelApp/`):** SwiftUI + AppKit menu bar app, `0600` Unix domain socket IPC/CLI in a private `0700` folder (`~/Library/Application Support/PixelApp/pixelapp.sock`, peer uid checked), and embedded Streamable HTTP MCP / REST / OpenAPI 3.1 / SSE server (`Sources/PixelAgentServer.swift`, port `18434`, plus native `pixel mcp` & `pixel mcp-config`).
  - **Universal Python MCP (`mcp/pixel_mcp.py`):** Zero-dependency Python 3.9+ stdlib MCP server supporting stdio (proxies `:18434/mcp` with full standalone ADB/scrcpy/Beam/config fallback), `--http`, `--print-config`, and isolated `--self-test`.
  - **Android (`android/termux/`, `android/setup/`):** Config-driven Termux `mesh` CLI (`~/.config/pixel-mesh/config.env`), Termux:Widget shortcuts, Termux:Tasker scripts, boot daemon launcher, and Linux/Android provisioning templates.
- **Configuration:** All user-specific device serials, LAN/Tailscale IPs, Termux settings, mesh hosts, and agent guardrails live strictly outside the repo in `~/.config/pixel/config.json` (with backward-compatible read fallback to `~/.config/pixel-bridge/config.json`; schema in `config/config.example.json`) and `~/.config/pixel-mesh/config.env` (`config/pixel-mesh.env.example`). Never commit personal hostnames, IPs, serials, or tokens.
- **Cross-OS Parity Rule:** CI asserts 1:1 parity between `windows/PixelWin/Services/PixelIpcServer.cs` and `macos/PixelApp/Sources/PixelIpcServer.swift` for CLI command tokens, `status --json` keys, and `notifications --json` keys. Keep both platforms synchronized. The MCP side of all three servers is checked by `tests/contract/mcp_contract.py` against `tests/contract/golden.json` (run in CI against each stdio server).
- **Build & Verify Commands:**
  - Windows: `dotnet build windows/PixelWin/PixelWin.csproj -c Release -p:EnableWindowsTargeting=true`
  - macOS: `./macos/PixelApp/build.sh --stage-only`
  - MCP Self-Test: `python3 mcp/pixel_mcp.py --self-test`
