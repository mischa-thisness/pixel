# Security Policy

## Security Architecture & Guardrails

`pixel` is designed as a **zero-cloud, local-first** Android/Pixel companion and AI agent control suite:

- **Loopback-Only by Default (`127.0.0.1:18434`):** Both embedded desktop MCP servers (`Pixel.app` on macOS, `PixelWin.exe` on Windows) and `mcp/pixel_mcp.py --http` bind strictly to `127.0.0.1` by default.
- **Browser CSRF / DNS-Rebinding Protection:** Every HTTP endpoint rejects requests carrying a browser `Origin:` header (`403 browser_origin_forbidden`) and emits `Cache-Control: no-store`.
- **Optional Remote Bearer Authentication:** Non-loopback binding is refused unless `agent_remote_token` (or `PIXEL_MCP_TOKEN`) is configured, verified using constant-time byte comparison (`Authorization: Bearer <token>`).
- **Master Kill Switch:** Set `"agent_mcp_enabled": false` in `~/.config/pixel/config.json` to immediately return `503 agent_mcp_disabled` on `/mcp` and `/api/v1/*`.
- **Fine-Grained Capability Guardrails:**
  - `agent_allow_input` (default `true`): Gates `pixel_input` synthetic touch, swipe, text, and keyevent injection.
  - `agent_allow_shell` (default `false`): Arbitrary raw ADB shell execution is disabled by default; all tools use validated, parameterized commands.
  - `agent_allow_file_transfer` (default `true`) + `/sdcard/` sandbox: `pixel_files` strictly restricts remote paths to `/sdcard/` or `/storage/emulated/0/` and blocks `..` traversal. Path characters are allow-listed (letters, digits, space and `._-+,@=()[]~#%!`, plus non-ASCII letters), and the path reaches the device shell as one single-quoted word after `--`, so it cannot carry shell operators, redirections or quotes.
- **Local File Sandbox:** `pixel_files` (`push`/`pull`) and `pixel_capture` (`output_path`) only read and write local files inside the transfer directory (default `~/Pixel/Transfers`; override with `"transfer_dir"` in the config file or `PIXEL_TRANSFER_DIR`) and the captures directory (`<temp>/pixel-captures`). Paths are normalised, anything outside those directories is rejected with `local_path_not_allowed`, symlinks and junctions below them are refused, `push` only sends regular files, and existing files are not replaced unless the caller passes `overwrite: true`. `transfer_dir` cannot be changed through `pixel_config`.
- **User-Only Device Targeting:** `device_serial`, `usb_serial`, `lan_ip`, `tailscale_ip` and `tailscale_dns` cannot be changed through `pixel_config` unless the user sets `"agent_allow_device_config": true` in the config file (default `false`; that key is itself not agent-writable). Without it, `pixel_adb_connection` `connect_wireless` only connects to the configured addresses and `pin_serial` only pins USB serials or serials on a configured address, so an agent cannot point file transfers at another host.
- **Validated Host & User Config Values:** `lan_ip`, `tailscale_ip`, `tailscale_dns` must be an IP address or strict hostname and `termux_user` a plain login name. Anything else (for example a value starting with `-`) is rejected by `pixel_config` and ignored when the config file is loaded. The Termux SSH clipboard tier passes the user with `-l` and the host after `--`.
- **Automatic Secret Redaction:** `pixel://config`, `GET /api/v1/config`, and `pixel_config` automatically redact keys containing `token`, `secret`, `password`, `api_key`, or `private_key`.
- **User-Isolated Local IPC:** macOS uses a `0600` Unix domain socket (`/tmp/pixelapp-<uid>.sock`); Windows uses a user-SID ACL Named Pipe (`\\.\pipe\PixelWin_IPC_v1`).
- **Wireless ADB Hygiene:** Do not leave `adb tcpip 5555` exposed on untrusted public Wi-Fi networks; prefer USB or an encrypted Tailscale mesh (`tailscale_ip`).

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities. Report vulnerabilities privately via GitHub Security Advisories on [`mischa-thisness/pixel`](https://github.com/mischa-thisness/pixel/security/advisories/new) with reproduction steps and impact assessment.
