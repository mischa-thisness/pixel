# MCP & AI Agent Integration (`pixel` v1.4.0)

`pixel` ships as a **first-class, AI-agent-native Android & Pixel companion platform** with zero cloud dependencies. Whenever `Pixel.app` (macOS), `PixelWin.exe` (Windows), or `python3 mcp/pixel_mcp.py --http` is running, it exposes:

- **Embedded Streamable HTTP MCP:** `POST http://127.0.0.1:18434/mcp` (zero runtime dependencies)
- **Universal Stdio MCP:** `python3 mcp/pixel_mcp.py` (macOS / Windows / Linux, pure Python 3.9+ stdlib, proxies live `:18434/mcp` and falls back to standalone ADB/scrcpy/Beam/config execution when the desktop app is closed)
- **Native Zero-Python Stdio MCP:** `PixelWin.exe --mcp` (Windows) and `/Applications/Pixel.app/Contents/MacOS/Pixel mcp` (macOS)
- **Local REST API v1 + OpenAPI 3.1:** `GET http://127.0.0.1:18434/openapi.json` & `/api/v1/*`
- **Live Server-Sent Events (SSE):** `GET http://127.0.0.1:18434/api/v1/events`
- **Agent Discovery Manifest:** `GET http://127.0.0.1:18434/.well-known/agent.json`

Override default port/token via `PIXEL_MCP_PORT` (default `18434`), `PIXEL_MCP_URL`, and `PIXEL_MCP_TOKEN`.

---

## 1-Step Client Setup

### Option A — Streamable HTTP MCP (Recommended: Zero Dependencies)
Works with **Antigravity, Cursor, Claude Code, Codex, Windsurf, OpenAI Agents SDK**:
```json
{
  "mcpServers": {
    "pixel": {
      "url": "http://127.0.0.1:18434/mcp"
    }
  }
}
```
**VS Code (`.vscode/mcp.json`):**
```json
{
  "servers": {
    "pixel": {
      "type": "http",
      "url": "http://127.0.0.1:18434/mcp"
    }
  }
}
```

### Option B — Stdio MCP (Claude Desktop / Offline Fallback / Zero-Python)
Cross-platform Python 3.9+ stdlib (zero pip packages):
```json
{
  "mcpServers": {
    "pixel": {
      "command": "python3",
      "args": ["/absolute/path/to/pixel/mcp/pixel_mcp.py"]
    }
  }
}
```
Windows native (zero Python required):
```json
{
  "mcpServers": {
    "pixel": {
      "command": "C:\\path\\to\\PixelWin.exe",
      "args": ["--mcp"]
    }
  }
}
```
macOS native (zero Python required):
```json
{
  "mcpServers": {
    "pixel": {
      "command": "/Applications/Pixel.app/Contents/MacOS/Pixel",
      "args": ["mcp"]
    }
  }
}
```

**Config Snippet Generators:**
```bash
python3 mcp/pixel_mcp.py --print-config [http|stdio|claude|cursor|antigravity|codex|vscode]
PixelWin.exe --mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
pixel mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
```

---

## MCP Capabilities

### 12 Intent-Shaped Read & Write Tools
| Tool | Read-Only | What It Controls |
|---|---|---|
| `pixel_status` | Yes | Unified ADB state, battery %, charging, thermal °C, screen/lock, foreground app, IP/Tailscale IP, active sessions & guardrails |
| `pixel_sessions` | No | `status` / `start` / `stop` / `toggle` for `mirror`, `screen_off_mirror`, `flex_display`, `webcam`, and Beam `audio_bridge` (codec, bitrate, resolution, fps) |
| `pixel_adb_connection` | No | `list_devices`, `connect_wireless`, `switch_usb`, `reconnect` (USB → mDNS → LAN → Tailscale), and `pin_serial` |
| `pixel_notifications` | No | `list` active notifications, `post` a local Android notification, or `dismiss` by key |
| `pixel_clipboard` | No | `get` or `set` Android clipboard via 3-tier bridge (Tasker HTTP → Termux SSH → Droidrun Portal) |
| `pixel_apps` | No | `list_installed`, `foreground` activity, `launch` package, `force_stop` package, or `open_url` (`http://`/`https://`) |
| `pixel_input` | No | `tap`, `swipe`, `text`, and `keyevent` over ADB (gated by `agent_allow_input` guardrail) |
| `pixel_capture` | Yes | Capture PNG `screenshot` (`screencap`) or live accessibility `ui_xml` (`uiautomator dump`) |
| `pixel_files` | No | Safe `list`, `push`, `pull` strictly scoped to `/sdcard/` or `/storage/emulated/0/` (blocks path traversal); local files only inside the transfer directory (`~/Pixel/Transfers`, `transfer_dir`, `PIXEL_TRANSFER_DIR`) |
| `pixel_system` | No | `wifi`, `bluetooth`, `dnd`, `brightness`, `stay_awake`, `wake`, `sleep`, and `volume` controls |
| `pixel_mesh_command` | No | `list_hosts`, `set_host`, `remove_host`, and non-destructive `probe_status` for peer mesh hosts |
| `pixel_config` | No | `get` (secrets redacted) or `set` `~/.config/pixel/config.json` endpoints and guardrails |

### 4 Live Resources (`resources/read`)
- `pixel://status` — Live unified device & session status JSON
- `pixel://sessions` — Active scrcpy mirror / Flex Display / Webcam / Beam audio sessions
- `pixel://devices` — Connected ADB USB & wireless endpoints
- `pixel://config` — Current `~/.config/pixel/config.json` (tokens automatically redacted)

### 3 Built-In Prompts (`prompts/get`)
- `start-flex-workspace` (`codec?`, `resolution?`, `enable_audio?`)
- `diagnose-adb-and-scrcpy`
- `capture-and-triage-phone` (`include_screenshot?`)

---

## REST API v1, OpenAPI 3.1 & SSE Examples

```bash
# Inspect discovery manifest & OpenAPI 3.1 schema
curl -s http://127.0.0.1:18434/.well-known/agent.json
curl -s http://127.0.0.1:18434/openapi.json

# Read live status
curl -s http://127.0.0.1:18434/api/v1/status

# Start Flex Display at 1280x960/240
curl -s -X POST http://127.0.0.1:18434/api/v1/sessions \
  -H "Content-Type: application/json" \
  -d '{"action":"start","session":"flex_display","codec":"h264","resolution":"1280x960/240"}'

# Subscribe to real-time status events (SSE)
curl -N http://127.0.0.1:18434/api/v1/events
```

---

## Security Guardrails & Self-Test

- **Loopback-Only Default (`127.0.0.1:18434`):** Non-loopback binding is refused unless `agent_remote_token` / `PIXEL_MCP_TOKEN` is set.
- **Browser CSRF Protection:** Requests carrying an `Origin:` header are rejected with `403 browser_origin_forbidden`; all responses send `Cache-Control: no-store`.
- **Master Kill Switch:** `"agent_mcp_enabled": false` returns `503` on `/mcp` and `/api/v1/*`.
- **Capability Guardrails:** `"agent_allow_input"`, `"agent_allow_shell"` (default `false`), `"agent_allow_file_transfer"`, strict `/sdcard/` path checks, a local transfer-directory sandbox for `pixel_files` / `pixel_capture` (no symlinks, no overwrite unless `overwrite: true`), user-only device address keys (`agent_allow_device_config`, default `false`), and automatic token redaction.
- **Isolated Self-Test (zero device or config mutation):**
  ```bash
  python3 mcp/pixel_mcp.py --self-test
  ```
