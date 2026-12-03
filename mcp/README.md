# MCP & AI Agent Integration (`pixel` v1.4.0)

`pixel` ships as a **first-class, AI-agent-native Android & Pixel companion platform** with zero cloud dependencies. Whenever `Pixel.app` (macOS), `PixelWin.exe` (Windows), or `python3 mcp/pixel_mcp.py --http` is running, it exposes:

- **Embedded Streamable HTTP MCP:** `POST http://127.0.0.1:18434/mcp` (zero runtime dependencies)
- **Universal Stdio MCP:** `python3 mcp/pixel_mcp.py`, or `pixel-mcp` after `pipx install git+https://github.com/mischa-thisness/pixel` (macOS / Windows / Linux, pure Python 3.9+ stdlib, proxies live `:18434/mcp` and falls back to standalone ADB/scrcpy/Beam/config execution when the desktop app is closed)
- **Native Zero-Python Stdio MCP:** `PixelWin.exe --mcp` (Windows) and `/Applications/Pixel.app/Contents/MacOS/Pixel mcp` (macOS)
- **Local REST API v1 + OpenAPI 3.1:** `GET http://127.0.0.1:18434/openapi.json` & `/api/v1/*`
- **Live Server-Sent Events (SSE):** `GET http://127.0.0.1:18434/api/v1/events`
- **Agent Discovery Manifest:** `GET http://127.0.0.1:18434/.well-known/agent.json`

Override default port/token via `PIXEL_MCP_PORT` (default `18434`), `PIXEL_MCP_URL`, and `PIXEL_MCP_TOKEN`.

**Every HTTP request must send `Authorization: Bearer <token>`**, including requests from `127.0.0.1`. The token is `PIXEL_MCP_TOKEN`, else `"agent_remote_token"` in `~/.config/pixel/config.json`, else the random token the server generates on first start in `~/.config/pixel/agent-token` (owner-only). The stdio servers read it themselves. For HTTP clients, print a config with the token filled in (keep the output private):

```bash
python3 mcp/pixel_mcp.py --print-config http      # or: vscode | cursor | antigravity | codex
pixel mcp-config http                             # macOS
PixelWin.exe --mcp-config http                    # Windows
```

---

## 1-Step Client Setup

### Option A — Streamable HTTP MCP (Recommended: Zero Dependencies)
Works with **Antigravity, Cursor, Claude Code, Codex, Windsurf, OpenAI Agents SDK**:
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
**VS Code (`.vscode/mcp.json`):**
```json
{
  "servers": {
    "pixel": {
      "type": "http",
      "url": "http://127.0.0.1:18434/mcp",
      "headers": { "Authorization": "Bearer <contents of ~/.config/pixel/agent-token>" }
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
All three stdio servers forward each request to the running desktop app and run it themselves only when the desktop app cannot be reached (connection refused or connect timeout). Once a request has been delivered it is never repeated locally: if the desktop app takes longer than `PIXEL_MCP_PROXY_TIMEOUT` seconds (default `45`, above the slowest tool budget) or the connection drops mid-request, the client gets a JSON-RPC error (`-32000`) for that id, because the call may still be running on the desktop. When the desktop app refuses the request (HTTP 401/403 for a token mismatch, 503 for the kill switch or an invalid config file), the client gets a JSON-RPC error `-32001` for that id, with the HTTP status and the desktop's reply in `error.data`.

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
| `pixel_status` | Yes | Unified ADB state, battery %, charging, thermal °C, screen/lock, foreground app, IP/Tailscale IP, active sessions & guardrails, and a `preflight` block (`adb_version`, `scrcpy_version`, `scrcpy_problem`, `device_problem` + `hint`). `diagnostics=true` adds the doctor report (`checks[]` with `id`, `status` pass/warn/fail/info/skip, `summary`, `hint`) |
| `pixel_sessions` | No | `status` / `start` / `stop` / `toggle` for `mirror`, `screen_off_mirror`, `flex_display`, `webcam`, and Beam `audio_bridge` (codec, bitrate, resolution, fps) |
| `pixel_adb_connection` | No | `list_devices`, `connect_wireless`, `switch_usb`, `reconnect` (USB → mDNS → LAN → Tailscale), and `pin_serial` |
| `pixel_notifications` | No | `list` active notifications, `post` a local Android notification, or `dismiss` by key |
| `pixel_clipboard` | No | `get` or `set` Android clipboard via 3-tier bridge (Tasker HTTP → Termux SSH → Droidrun Portal) |
| `pixel_apps` | No | `list_installed`, `foreground` activity, `launch` package, `force_stop` package, or `open_url` (`http://`/`https://`) |
| `pixel_input` | No | `tap`, `swipe`, `text`, and `keyevent` over ADB (gated by `agent_allow_input` guardrail) |
| `pixel_capture` | Yes | Capture PNG `screenshot` (`screencap`) or live accessibility `ui_xml` (`uiautomator dump`); one `adb exec-out` call each, saved under `<temp>/pixel-captures` (pruned to 24 h / newest 100) unless `output_path` is given |
| `pixel_files` | No | Safe `list`, `push`, `pull` strictly scoped to `/sdcard/` or `/storage/emulated/0/` (blocks path traversal); local files only inside the transfer directory (`~/Pixel/Transfers`, `transfer_dir`, `PIXEL_TRANSFER_DIR`) |
| `pixel_system` | No | `wifi`, `bluetooth`, `dnd`, `brightness`, `stay_awake`, `wake`, `sleep`, and `volume` controls |
| `pixel_mesh_command` | No | `list_hosts`, `set_host`, `remove_host` (both need user-only `agent_allow_mesh_config=true`), and non-destructive `probe_status` for peer mesh hosts. The mesh token is sent only to the https origins in user-only `mesh_token_origins`; redirects are never followed |
| `pixel_config` | No | `get` (secrets redacted) or `set` device endpoint settings in `~/.config/pixel/config.json`. Guardrails (`agent_*`, including `agent_tool_profile`), tokens, `unredacted_notifications`, `transfer_dir`, `mesh_hosts`, `mesh_token_origins`, `adb_path` and `scrcpy_path` are user-only and rejected |

All three servers (`pixel mcp`, `PixelWin.exe --mcp`, `mcp/pixel_mcp.py`) return the same shapes, checked in CI by `tests/contract/mcp_contract.py`. `pixel_sessions(action="status")`, `pixel://sessions` and `GET /api/v1/sessions` return `{ok, active_mirror, video_codec, mirror_includes_audio, beam_audio: {reachable, streaming, connecting, route, status}}`, and `pixel_status` carries the same object (without `ok`) under `sessions` plus `desk_presence: {running, enabled, pixel_seen, pixel_rssi, pixel_docked}`. `active_mirror` is a `pixel_sessions` session name (`mirror`, `screen_off_mirror`, `flex_display`, `webcam`) or `null`. `keycode` accepts a number or a `KEYCODE_*` name. **Upgrading:** the desktop apps used to report `active_mirror` as `screenOn` / `screenOff` / `flexDisplay`, `GET /api/v1/sessions` nested it under `mirror` with `codec` / `include_audio`, and PixelWin wrote `beam_audio` / `desk_presence` keys in PascalCase; the CLI `status --json` output is unchanged.

### 4 Live Resources (`resources/read`)
- `pixel://status` — Live unified device & session status JSON
  (`telemetry_ts_utc` / `telemetry_age_s` give the time and age of the device sample: `refresh=true` always probes; `refresh=false`, this resource and each SSE frame reuse a sample at most 10 s old (4 s for SSE) and re-probe otherwise, also in standalone `pixel mcp` / `PixelWin.exe --mcp`)
- `pixel://sessions` — Active scrcpy mirror / Flex Display / Webcam / Beam audio sessions
- `pixel://devices` — Connected ADB USB & wireless endpoints
- `pixel://config` — Current `~/.config/pixel/config.json` (tokens automatically redacted)

### 3 Built-In Prompts (`prompts/get`)
- `start-flex-workspace` (`codec?`, `resolution?`, `enable_audio?`)
- `diagnose-adb-and-scrcpy` (calls `pixel_status(refresh=true, diagnostics=true)` and summarizes each failing check with its fix)
- `capture-and-triage-phone` (`include_screenshot?`)

When no device is usable, `pixel_adb_connection(action="reconnect")` still answers `"error": "no_device_found"` and adds `problem` (`adb_not_found`, `adb_failed`, `device_unauthorized`, `device_no_permissions`, `device_offline`, `device_wrong_mode` or `no_device_found`), `detail` and `hint`. Mirror starts refuse a missing or older-than-5.0 scrcpy with a message naming the version (`scrcpy_unavailable` in the Python server).

---

## REST API v1, OpenAPI 3.1 & SSE Examples

```bash
# Every request needs the bearer token (generated on first start)
AUTH="Authorization: Bearer $(cat ~/.config/pixel/agent-token)"

# Inspect discovery manifest & OpenAPI 3.1 schema
curl -s -H "$AUTH" http://127.0.0.1:18434/.well-known/agent.json
curl -s -H "$AUTH" http://127.0.0.1:18434/openapi.json

# Read live status
curl -s -H "$AUTH" http://127.0.0.1:18434/api/v1/status

# Start Flex Display at 1280x960/240
curl -s -X POST http://127.0.0.1:18434/api/v1/sessions \
  -H "$AUTH" -H "Content-Type: application/json" \
  -d '{"action":"start","session":"flex_display","codec":"h264","resolution":"1280x960/240"}'

# Subscribe to real-time status events (SSE)
curl -N -H "$AUTH" http://127.0.0.1:18434/api/v1/events
```

---

## Security Guardrails & Self-Test

- **Loopback-Only Default (`127.0.0.1:18434`):** Non-loopback binding is refused unless `agent_remote_token` / `PIXEL_MCP_TOKEN` is set explicitly to at least 32 random characters. Remote mode is plain HTTP: bind the tailnet address (`PIXEL_MCP_HOST=<tailnet IP>`) or put a TLS reverse proxy in front. Non-loopback clients get `429 too_many_auth_failures` after 10 failed token attempts within 60 seconds.
- **Mandatory Bearer Token:** Every route answers `401 unauthorized` without `Authorization: Bearer <token>`, also for loopback callers. If the port is already taken the server exits with an error instead of choosing another port.
- **Browser CSRF & DNS-Rebinding Protection:** Requests carrying an `Origin:` header are rejected with `403 browser_origin_forbidden`; requests whose `Host:` is not `localhost`, an IP address or a name listed in `PIXEL_MCP_ALLOWED_HOSTS` (comma separated) get `403 host_not_allowed`; `POST` bodies must use `Content-Type: application/json` (`415 unsupported_media_type` otherwise); all responses send `Cache-Control: no-store`.
- **Master Kill Switch:** `"agent_mcp_enabled": false` returns `503` on `/mcp` and `/api/v1/*`, and makes the stdio servers refuse tool calls even when they run standalone.
- **Connection Limits:** at most 32 connections and 4 event streams at once (`503` with `Retry-After` beyond that), 10 seconds to send a complete request, 15 seconds per response write, `413` above 2 MB and `400` for a malformed `Content-Length` or wrongly typed REST tool arguments. `HEAD /api/v1/events` returns headers only.
- **Invalid Config = Disabled:** a config file that does not parse, or has a known key of the wrong type, disables the API (`503 agent_config_invalid`) instead of falling back to defaults.
- **Capability Guardrails (user-only, not changeable through `pixel_config`):** `"agent_allow_input"` (also gates `force_stop`), `"agent_allow_camera"` (default `false`, gates the `webcam` session), `"agent_allow_connection_changes"` (Wi-Fi/Bluetooth toggles, `connect_wireless`, `switch_usb`, `pin_serial`), `"agent_allow_file_transfer"`, strict `/sdcard/` path checks, a local transfer-directory sandbox for `pixel_files` / `pixel_capture` (no symlinks, no overwrite unless `overwrite: true`), user-only device address keys (`agent_allow_device_config`, default `false`), and automatic token redaction.
- **Read-Only Tool Profile (default):** `"agent_tool_profile": "read_only"` (also used for a missing or unrecognised value) lets agents call `pixel_status`, `pixel_capture` (without `output_path`) and the read actions of the other tools (`status`, `list_devices`, `reconnect`, `list`, `get`, `list_installed`, `foreground`, `list_hosts`, `probe_status`); everything else, including all of `pixel_input` and `pixel_system`, answers `agent_read_only_profile` before it runs. Set `"agent_tool_profile": "full"` to allow the acting tools; the capability guardrails below still apply on top. **Upgrading:** existing setups that relied on agents starting mirrors, opening URLs, transferring files or sending input must add `"agent_tool_profile": "full"`.
- **Untrusted Content Envelope:** text that comes from the phone or a remote host is never returned inline next to the server's own fields. Tool results move `notifications`, `xml` (UI hierarchy), `entries` (file listing), `stdout`/`stderr` (device command output), `text` (`pixel_clipboard`) and `results` (`pixel_mesh_command`) into `"untrusted_content": {"notice": ..., "sources": {field: source}, "data": {field: value}}`. The server instructions, the `capture-and-triage-phone` prompt and the skill tell agents to treat it as data only. REST clients reading these fields must read them from `untrusted_content.data`.
- **Notification Privacy (user-only):** agents get Android's redacted notification view unless `"agent_unredacted_notifications": true` (default `false`, separate from the desktop `"unredacted_notifications"`, also `false` by default), and one-time-code-shaped digit runs are replaced with `[code hidden]` unless `"agent_mask_notification_codes": false`. `pixel_notifications` `list` reports both as `unredacted` and `codes_masked`.
- **Isolated Self-Test (zero device or config mutation):**
  ```bash
  python3 mcp/pixel_mcp.py --self-test
  ```
- **Doctor (read-only check of your setup, with fixes):** `python3 mcp/pixel_mcp.py --doctor [--json]` checks the config file, `adb` (platform-tools 31+) and `scrcpy` (5.0+) paths and versions, the phone's `adb devices` state, whether the desktop app's port answers, and Beam. It exits non-zero when a check fails and never prints serials, IPs or tokens. `pixel doctor` / `PixelWin.exe doctor` add the menu bar / tray app, its agent API and the updater. Binaries are found via `ADB` / `SCRCPY`, user-only `"adb_path"` / `"scrcpy_path"`, the package and Android SDK locations, then absolute `PATH` entries.
