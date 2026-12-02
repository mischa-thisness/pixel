# Contributing to Pixel

Contributions, bug fixes, and platform improvements are welcome!

## Development Prerequisites

- **Windows 11:** [.NET 8 SDK](https://dotnet.microsoft.com/download/dotnet/8.0), Android Platform-Tools 31+ (`adb`), `scrcpy` 5.0+, Python 3.9+.
- **macOS 14+:** Xcode Command Line Tools (`swiftc`), Android Platform-Tools 31+ (`adb`), `scrcpy` 5.0+, Python 3.9+.
- **Linux / Headless MCP:** Python 3.9+ (stdlib only — zero pip packages required), Android Platform-Tools 31+ (`adb`), optional `scrcpy` 5.0+.

The minimums live in `PixelPreflight.cs`, `PixelPreflight.swift` and `MIN_SCRCPY_VERSION` / `MIN_ADB_VERSION` in `mcp/pixel_mcp.py`; keep them identical, and raise them in the same change that starts passing a newer scrcpy or adb flag. `pixel doctor`, `PixelWin.exe doctor` and `python3 mcp/pixel_mcp.py --doctor` check your local setup.

## Verification Checklist Before Opening a PR

1. **Windows WPF Build:**
   ```bash
   dotnet build windows/PixelWin/PixelWin.csproj -c Release -p:EnableWindowsTargeting=true
   ```
2. **macOS Swift Build (on macOS):**
   ```bash
   ./macos/PixelApp/build.sh --stage-only
   ```
3. **Python MCP Isolated Self-Test (never mutates user config or touches live devices):**
   ```bash
   python3 mcp/pixel_mcp.py --self-test
   ```
4. **1:1 Cross-OS Parity:** Any CLI command token added to `PixelIpcServer.cs` must also be added to `PixelIpcServer.swift`, and `status --json` / `notifications --json` schemas must remain 1:1 identical (enforced by CI).
5. **MCP Contract Test:** the three stdio MCP servers answer the same JSON-RPC script identically (tool schemas, resources, prompts, guardrail refusals, sessions/status shapes). CI runs it against each one; locally (offline, temporary config, no proxying):
   ```bash
   python3 tests/contract/mcp_contract.py -- python3 mcp/pixel_mcp.py
   python3 tests/contract/mcp_contract.py -- macos/PixelApp/dist/Pixel.app/Contents/MacOS/Pixel mcp   # after build.sh --stage-only
   python  tests/contract/mcp_contract.py -- windows/PixelWin/publish_stage/PixelWin.exe --mcp          # after build.ps1 -StageOnly
   ```
   A deliberate change to the shared contract updates `tests/contract/golden.json` (`--update` with the Python server) and all three servers in the same pull request.
6. **Zero-PII Hygiene:** Never commit personal hostnames, real LAN/Tailscale IPs, USB device serials, emails, tokens, or hardcoded user home directories. Use RFC 5737 / RFC 6598 example addresses (`192.168.1.20`, `100.64.0.20`) and generic host labels (`studio-mac`, `desk-pc`, `my-phone`).

## Pull Request Process

1. Fork the repository and create a focused feature branch.
2. Run the verification checklist above.
3. Submit a pull request describing the motivation, behavior changes, and tests run.
