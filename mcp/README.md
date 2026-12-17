# MCP & AI Agent Integration (`pixel` v2.0.0)

`pixel` ships with an embedded **Streamable HTTP MCP, REST v1, OpenAPI 3.1, and SSE server (`:18434`)** in `Pixel.app` and `PixelWin.exe`, paired with the unified **18-tool Python 3.9+ stdlib MCP server (`mcp/pixel_mcp.py`, `v2.0.0`)** combining `:18434` desktop fast-proxying with direct `:1822` Android Homelab bridge, Shizuku UID 2000, UI-tree, AirPods handoff, and guardrailed ADB/Termux controls:

- **Unified Stdio MCP (18 Tools, Recommended):** `python3 mcp/pixel_mcp.py` (macOS / Windows / Linux, zero pip dependencies, supports both newline JSON and `Content-Length` framing; proxies the 12 core desktop tools to live `:18434/mcp` with full standalone fallback and runs the 6 `:1822`/Shizuku/UI-tree/AirPods/ADB tools directly)
- **Embedded Streamable HTTP MCP (12 Core Tools, Zero Deps):** `POST http://127.0.0.1:18434/mcp`
- **Standalone HTTP MCP (All 18 Tools):** `python3 mcp/pixel_mcp.py --http --port 18434`
- **Native Zero-Python Stdio MCP:** `PixelWin.exe --mcp` (Windows) and `/Applications/Pixel.app/Contents/MacOS/Pixel mcp` (macOS)
- **Local REST API v1 + OpenAPI 3.1:** `GET http://127.0.0.1:18434/openapi.json` & `/api/v1/*`
- **Live Server-Sent Events (SSE):** `GET http://127.0.0.1:18434/api/v1/events`
- **Agent Discovery Manifest:** `GET http://127.0.0.1:18434/.well-known/agent.json`

Override defaults via `PIXEL_MCP_PORT` (default `18434`), `PIXEL_MCP_URL`, `PIXEL_MCP_TOKEN`, and `PIXEL_BRIDGE_TOKEN`.

---

## 1-Step Client Setup

### Option A — Unified Stdio MCP (All 18 Tools + `:18434` Fast Proxy)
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

### Option B — Embedded Streamable HTTP MCP (Zero Dependencies)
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

**Config Snippet Generators:**
```bash
python3 mcp/pixel_mcp.py --print-config [http|stdio|claude|cursor|antigravity|codex|vscode]
PixelWin.exe --mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
pixel mcp-config [http|stdio|claude|cursor|antigravity|codex|vscode]
```

---

## MCP Capabilities

### 18 Unified Read & Write Tools
| Tool | Read-Only | Layer | What It Controls |
|---|---|---|---|
| `pixel_status` | Yes | `:18434` / ADB | Unified ADB state, battery %, charging, thermal °C, screen/lock, foreground app, IP/Tailscale IP, active sessions & guardrails |
| `pixel_sessions` | No | `:18434` / scrcpy | `status` / `start` / `stop` / `toggle` for `mirror`, `screen_off_mirror`, `flex_display`, `webcam`, and Beam `audio_bridge` |
| `pixel_adb_connection` | No | `:18434` / ADB | `list_devices`, `connect_wireless`, `switch_usb`, `reconnect` (USB → mDNS → LAN → Tailscale → `:1822` heal), `pin_serial` |
| `pixel_notifications` | No | `:18434` / ADB | `list` active notifications, `post` a local Android notification, or `dismiss` by key |
| `pixel_clipboard` | No | `:18434` / `:1822` | `get` or `set` Android clipboard via Homelab `:1822` → Portal → ADB |
| `pixel_apps` | No | `:18434` / ADB | `list_installed`, `foreground` activity, `launch`, `force_stop`, or `open_url` |
| `pixel_input` | No | `:18434` / ADB | `tap`, `swipe`, `text`, and `keyevent` over ADB (gated by `agent_allow_input`) |
| `pixel_capture` | Yes | `:18434` / ADB | Capture PNG `screenshot` (`screencap`) or live accessibility `ui_xml` |
| `pixel_files` | No | `:18434` / ADB | Safe `list`, `push`, `pull` strictly scoped to `/sdcard/` or `/storage/emulated/0/` |
| `pixel_system` | No | `:18434` / ADB | `wifi`, `bluetooth`, `dnd`, `brightness`, `stay_awake`, `wake`, `sleep`, and `volume` |
| `pixel_mesh_command` | No | `:18434` / HTTP | `list_hosts`, `set_host`, `remove_host`, and non-destructive `probe_status` for peer mesh hosts |
| `pixel_config` | No | `:18434` / Local | `get` (secrets redacted) or `set` `~/.config/pixel/config.json` endpoints and guardrails |
| `pixel_ui_tree` | Yes | `:1822` / Portal | Fast structured UI/Accessibility tree (`:1822/ui/tree` → Portal HTTP/ADB → `android-cli` → `uiautomator`) |
| `pixel_bridge_call` | No | `:1822` | Authenticated REST call to Android Homelab bridge (`:1822`, e.g. `/status`, `/shizuku/action`, `/telemetry/sync`, `/notify`, `/bt/devices`) |
| `pixel_shizuku_inspect` | Yes | `:1822` Shizuku | Read-only UID 2000 telemetry, thermal, RF, BT, Wi-Fi, crash-log, and security posture audit |
| `pixel_airpods_handoff` | No | macOS / `:1822` | Bidirectional AirPods handoff (`to_mac` via `blueutil` + `SwitchAudioSource`, `to_pixel` via `:1822`) |
| `pixel_adb_shell` | No | ADB | Guardrailed `adb shell` command (requires `agent_allow_shell=true`; audited to `audit.jsonl`) |
| `pixel_termux_exec` | No | SSH `:8022` | Guardrailed Termux SSH command (requires `agent_allow_shell=true`; audited to `audit.jsonl`) |

*(Retired `pixel_sms_list` / `pixel_sms_send` tools have been removed in `v2.0.0`; SMS/MMS/RCS is owned by `messages-mesh`.)*

### 4 Live Resources (`resources/read`) & 3 Prompts (`prompts/get`)
- **Resources:** `pixel://status`, `pixel://sessions`, `pixel://devices`, `pixel://config` *(tokens redacted)*
- **Prompts:** `start-flex-workspace`, `diagnose-adb-and-scrcpy`, `capture-and-triage-phone`

---

## Security Guardrails & Self-Test

- **Loopback-Only Default (`127.0.0.1:18434`):** Non-loopback binding is refused unless `agent_remote_token` / `PIXEL_MCP_TOKEN` is set.
- **Browser CSRF Protection:** Requests carrying an `Origin:` header are rejected with `403 browser_origin_forbidden`; all responses send `Cache-Control: no-store`.
- **Master Kill Switch:** `"agent_mcp_enabled": false` returns `503` on `/mcp` and `/api/v1/*`.
- **Capability Guardrails:** `"agent_allow_input"`, `"agent_allow_shell"` (default `false`, gating `pixel_adb_shell` and `pixel_termux_exec`), `"agent_allow_file_transfer"`, strict `/sdcard/` path checks, and automatic token redaction.
- **Isolated Self-Test (zero device or config mutation):**
  ```bash
  python3 mcp/pixel_mcp.py --self-test
  ```
