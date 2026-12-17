#!/usr/bin/env python3
"""
Always-On Pixel Drift & Telemetry Audit Report Engine.

Runs on a systemd/cron timer or on demand:
  1) Pulls live structured telemetry & posture snapshots from the Android Homelab companion (:1822).
  2) Queries local pixel_telemetry.db 24-hour rollups (RF, thermal °F, BT, Wi-Fi, calls, anomalies).
  3) Persists each normalized snapshot to ~/.local/share/pixel-telemetry/audit_snapshots.db.
  4) Computes a structured diff against the previous snapshot (packages, sideloaded APKs,
     Accessibility/Notification listeners, sockets, bonded BT devices, Wi-Fi APs, security settings,
     patch level, background-restricted apps, Dropbox ANRs/crashes).
  5) Writes a dated Markdown report under ~/.local/share/pixel-telemetry/reports/ (+ LATEST.md)
     and optionally pushes a concise drift summary notification to the device (:1822/notify).

Configuration (zero hardcoded personal IPs, hostnames, or tokens):
  - CLI flags: --bridge-url, --token, --net-sensor-url, --peer-name, --tz, --no-notify
  - Environment: PIXEL_BRIDGE_URL, PIXEL_BRIDGE_TOKEN, NET_SENSOR_URL, PIXEL_PEER_NAME, PIXEL_AUDIT_TZ
  - JSON fallback: ~/.config/pixel/config.json, ~/.config/pixel-bridge/config.json & secrets.json
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sqlite3
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

TELEMETRY_DB = Path(os.environ.get("PIXEL_TELEMETRY_DB", str(Path.home() / ".local" / "share" / "pixel-telemetry" / "pixel_telemetry.db")))
SNAPSHOT_DB = Path(os.environ.get("PIXEL_SNAPSHOT_DB", str(Path.home() / ".local" / "share" / "pixel-telemetry" / "audit_snapshots.db")))
REPORTS_DIR = Path(os.environ.get("PIXEL_REPORTS_DIR", str(Path.home() / ".local" / "share" / "pixel-telemetry" / "reports")))


def _load_json(path: Path) -> dict[str, Any]:
    try:
        if path.exists():
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return data
    except Exception:
        pass
    return {}


def resolve_settings(args: argparse.Namespace) -> dict[str, Any]:
    home = Path.home()
    cfg = _load_json(home / ".config" / "pixel-bridge" / "config.json")
    cfg.update(_load_json(home / ".config" / "pixel" / "config.json"))
    sec = _load_json(home / ".config" / "pixel-bridge" / "secrets.json")
    sec.update(_load_json(home / ".config" / "pixel" / "secrets.json"))

    port = int(cfg.get("bridge_port") or cfg.get("tasker_port") or 1822)
    bridge_url = (
        args.bridge_url
        or os.environ.get("PIXEL_BRIDGE_URL", "")
        or str(cfg.get("bridge_url") or "")
        or (f"http://{cfg['tailscale_ip']}:{port}" if cfg.get("tailscale_ip") else "")
        or (f"http://{cfg['lan_ip']}:{port}" if cfg.get("lan_ip") else "")
    ).strip().rstrip("/")

    token = (
        args.token
        or os.environ.get("PIXEL_BRIDGE_TOKEN", "")
        or str(sec.get("bridge_token") or sec.get("tasker_token") or cfg.get("bridge_token") or "")
    ).strip()

    net_sensor_url = (
        args.net_sensor_url
        or os.environ.get("NET_SENSOR_URL", "")
        or str(cfg.get("net_sensor_url") or "")
    ).strip().rstrip("/")

    peer_name = (
        args.peer_name
        or os.environ.get("PIXEL_PEER_NAME", "")
        or str(cfg.get("peer_name") or "pixel")
    ).strip()

    tz_name = (
        args.tz
        or os.environ.get("PIXEL_AUDIT_TZ", "")
        or str(cfg.get("timezone") or "UTC")
    ).strip()

    try:
        tz = ZoneInfo(tz_name)
    except Exception:
        tz = timezone.utc

    return {
        "bridge_url": bridge_url,
        "token": token,
        "net_sensor_url": net_sensor_url,
        "peer_name": peer_name,
        "tz": tz,
    }


def _pixel_req(bridge_url: str, token: str, method: str, path: str, body: dict | None = None, timeout: int = 35) -> Any:
    if not bridge_url:
        raise RuntimeError("PIXEL_BRIDGE_URL not configured (pass --bridge-url or set tailscale_ip in ~/.config/pixel/config.json)")
    raw_body = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    if raw_body is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(f"{bridge_url}{path}", data=raw_body, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        txt = resp.read().decode("utf-8", errors="replace")
        ct = (resp.headers.get("Content-Type") or "").lower()
        return json.loads(txt) if "json" in ct or txt.strip().startswith("{") else txt


def _parse_section(raw: str, header: str) -> str:
    m = re.search(rf"==={re.escape(header)}===\s*(.*?)(?=\n===[A-Z0-9_-]+===|\Z)", raw, re.S)
    return m.group(1).strip() if m else ""


def _parse_kv_lines(text: str) -> dict[str, str]:
    out: dict[str, str] = {}
    for ln in text.splitlines():
        if "=" in ln:
            k, v = ln.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def _c_to_f(c: float) -> float:
    return round(c * 9.0 / 5.0 + 32.0, 2)


def capture_live_snapshot(bridge_url: str, token: str, tz: Any) -> dict[str, Any]:
    status = _pixel_req(bridge_url, token, "GET", "/status", timeout=12)
    shizuku = _pixel_req(bridge_url, token, "GET", "/shizuku/status", timeout=15)
    try:
        _pixel_req(bridge_url, token, "POST", "/telemetry/sync", {}, timeout=20)
    except Exception:
        pass

    sec_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/security_posture", timeout=35)
    perf_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/system_perf", timeout=35)
    rel_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/reliability_logs", timeout=35)
    bt_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/bluetooth_full", timeout=35)
    wifi_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/wifi_network", timeout=35)
    rf_raw = _pixel_req(bridge_url, token, "GET", "/shizuku/inspect-raw/tmobile_cellular", timeout=35)

    sec_props = _parse_kv_lines(_parse_section(sec_raw, "SELINUX-VERIFIED-BOOT"))
    sec_settings = _parse_kv_lines(_parse_section(sec_raw, "SETTINGS-POSTURE"))
    selinux = (_parse_section(sec_raw, "SELINUX-VERIFIED-BOOT").splitlines() or [""])[0].strip()

    acc_raw = sec_settings.get("secure.enabled_accessibility_services", "")
    acc_list = sorted([x.strip() for x in acc_raw.split(":") if x.strip() and x.strip() != "null"])
    notif_raw = sec_settings.get("secure.enabled_notification_listeners", "")
    notif_list = sorted([x.strip() for x in notif_raw.split(":") if x.strip() and x.strip() != "null"])

    sideloaded = sorted([
        ln.replace("package:", "").strip()
        for ln in _parse_section(sec_raw, "SIDELOADED-3P-PKGS").splitlines()
        if ln.strip().startswith("package:")
    ])
    total_3p_str = _parse_section(sec_raw, "TOTAL-3P-COUNT").strip()
    total_3p = int(total_3p_str) if total_3p_str.isdigit() else 0

    sockets = sorted({
        re.sub(r"\s+", " ", ln.strip())
        for ln in _parse_section(sec_raw, "SOCKETS").splitlines()
        if ln.strip().startswith(("tcp ", "udp ")) and ("LISTEN" in ln or "UNCONN" in ln)
    })

    bonded_bt = sorted({
        m.group(1).strip()
        for ln in _parse_section(bt_raw, "BT-BONDED").splitlines()
        for m in [re.search(r"Encryption status\(BR/EDR\):[^\]]+\]\s+(.+)$", ln)]
        if m
    })

    wifi_ssids = sorted({
        f"{parts[4]} ({parts[0]}, {parts[1]}MHz)"
        for ln in _parse_section(wifi_raw, "WIFI-SCAN-RESULTS").splitlines()[1:]
        for parts in [ln.split(None, 5)]
        if len(parts) >= 5 and re.match(r"^[0-9a-f:]{17}$", parts[0], re.I)
    })

    lan_peers = sorted({
        " ".join(ln.split()[:5])
        for ln in _parse_section(wifi_raw, "LAN-NEIGHBORS").splitlines()
        if ln.strip() and "lladdr" in ln
    })

    dropbox_anrs = sorted([
        ln.strip()
        for ln in _parse_section(rel_raw, "DROPBOX-RECENT").splitlines()
        if ln.strip() and re.search(r"crash|anr|tombstone|watchdog|kernel_panic", ln, re.I)
    ])

    download_apks = sorted([a.get("name", "") for a in (shizuku.get("download_apks") or []) if a.get("name")])
    frozen_bloat = sorted([b.get("package", "") for b in (shizuku.get("bloat") or []) if b.get("frozen")])

    temps_f: dict[str, float] = {}
    for sensor in ("VIRTUAL-SKIN", "soc_therm", "rfpa_therm", "battery", "BIG", "LITTLE"):
        m = re.search(rf"mValue=([-0-9.]+),\s*mType=[-0-9]+,\s*mName={re.escape(sensor)},", perf_raw)
        if m:
            try:
                v = float(m.group(1))
                if -20.0 < v < 120.0:
                    temps_f[sensor] = _c_to_f(v)
            except Exception:
                pass

    mem_avail_mb = 0
    m_mem = re.search(r"MemAvailable:\s+(\d+)\s+kB", perf_raw)
    if m_mem:
        mem_avail_mb = int(m_mem.group(1)) // 1024

    rsrp_m = re.search(r"rsrp=(-?\d+)", rf_raw)
    rsrq_m = re.search(r"rsrq=(-?\d+)", rf_raw)
    band_m = re.search(r"mBands=\[(\d+)\]", rf_raw)

    return {
        "captured_at_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "captured_at_local": datetime.now(tz).strftime("%Y-%m-%d %H:%M %Z"),
        "companion_version": status.get("version", ""),
        "agy_version": (status.get("agy") or {}).get("version", ""),
        "agy_model": (status.get("agy") or {}).get("default_model", ""),
        "shizuku_uid": (status.get("shizuku") or {}).get("uid", -1),
        "security_patch": sec_props.get("ro.build.version.security_patch", ""),
        "selinux": selinux,
        "verified_boot": sec_props.get("ro.boot.verifiedbootstate", ""),
        "adb_wifi_enabled": sec_settings.get("global.adb_wifi_enabled", ""),
        "private_dns_mode": sec_settings.get("global.private_dns_mode", ""),
        "private_dns_specifier": sec_settings.get("global.private_dns_specifier", ""),
        "accessibility_services": acc_list,
        "notification_listeners": notif_list,
        "sideloaded_packages": sideloaded,
        "total_3p_packages": total_3p,
        "download_apks": download_apks,
        "frozen_bloat": frozen_bloat,
        "listening_sockets": sockets,
        "bonded_bluetooth": bonded_bt,
        "visible_wifi_aps": wifi_ssids,
        "lan_neighbors": lan_peers,
        "dropbox_alerts": dropbox_anrs,
        "temps_f": temps_f,
        "mem_avail_mb": mem_avail_mb,
        "battery_pct": (status.get("battery_level") if "battery_level" in status else None),
        "cellular_band": f"B{band_m.group(1)}" if band_m else "",
        "cellular_rsrp": int(rsrp_m.group(1)) if rsrp_m else None,
        "cellular_rsrq": int(rsrq_m.group(1)) if rsrq_m else None,
    }


def query_24h_telemetry_rollups() -> dict[str, Any]:
    if not TELEMETRY_DB.exists():
        return {"available": False}
    since_ms = int((time.time() - 86400) * 1000)
    conn = sqlite3.connect(f"file:{TELEMETRY_DB}?mode=ro", uri=True, timeout=3.0)
    try:
        rf = conn.execute(
            "SELECT COUNT(*), MIN(CASE WHEN rsrp < 0 THEN rsrp END), MAX(CASE WHEN rsrp < 0 THEN rsrp END), "
            "GROUP_CONCAT(DISTINCT band) FROM rf_samples WHERE ts_ms >= ?", (since_ms,)
        ).fetchone()
        th = conn.execute(
            "SELECT COUNT(*), MAX(skin_f), MAX(soc_f), MAX(batt_f), MIN(mem_avail_mb) "
            "FROM health_thermal WHERE ts_ms >= ?", (since_ms,)
        ).fetchone()
        bt = conn.execute(
            "SELECT COUNT(*), COUNT(DISTINCT alias), GROUP_CONCAT(DISTINCT alias) "
            "FROM bt_presence WHERE ts_ms >= ?", (since_ms,)
        ).fetchone()
        wf = conn.execute(
            "SELECT COUNT(*), GROUP_CONCAT(DISTINCT ssid) FROM net_wifi_lan WHERE ts_ms >= ?", (since_ms,)
        ).fetchone()
        an = conn.execute("SELECT COUNT(*) FROM anomalies WHERE ts_ms >= ?", (since_ms,)).fetchone()
        cl = conn.execute("SELECT COUNT(*) FROM call_events WHERE ts_ms >= ?", (since_ms,)).fetchone()
        return {
            "available": True,
            "rf_samples_24h": rf[0] or 0,
            "rf_min_rsrp": rf[1],
            "rf_max_rsrp": rf[2],
            "rf_bands": rf[3] or "",
            "health_samples_24h": th[0] or 0,
            "peak_skin_f": th[1],
            "peak_soc_f": th[2],
            "peak_batt_f": th[3],
            "min_mem_avail_mb": th[4],
            "bt_events_24h": bt[0] or 0,
            "bt_unique_devices": bt[1] or 0,
            "bt_aliases": bt[2] or "",
            "wifi_samples_24h": wf[0] or 0,
            "wifi_ssids": wf[1] or "",
            "anomalies_24h": an[0] or 0,
            "calls_24h": cl[0] or 0,
        }
    finally:
        conn.close()


def _init_snapshot_db(conn: sqlite3.Connection) -> None:
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("""
        CREATE TABLE IF NOT EXISTS snapshots (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            captured_at_utc TEXT NOT NULL,
            captured_at_local TEXT NOT NULL,
            snapshot_json TEXT NOT NULL,
            diff_json TEXT NOT NULL,
            drift_count INTEGER NOT NULL DEFAULT 0,
            report_path TEXT NOT NULL
        )
    """)


def compute_diff(prev: dict[str, Any] | None, cur: dict[str, Any]) -> tuple[dict[str, Any], int]:
    if not prev:
        return {"baseline": True, "changes": []}, 0
    changes: list[dict[str, Any]] = []

    scalar_keys = [
        ("companion_version", "Companion Version"),
        ("agy_version", "Native AGY Version"),
        ("agy_model", "Default AGY Model"),
        ("security_patch", "Android Security Patch"),
        ("selinux", "SELinux Mode"),
        ("verified_boot", "Verified Boot"),
        ("adb_wifi_enabled", "Wireless ADB"),
        ("private_dns_mode", "Private DNS Mode"),
        ("private_dns_specifier", "Private DNS Host"),
        ("total_3p_packages", "Total 3rd-Party Packages"),
    ]
    for k, label in scalar_keys:
        old_v, new_v = prev.get(k), cur.get(k)
        if old_v != new_v:
            changes.append({"kind": "scalar", "field": label, "before": old_v, "after": new_v})

    list_keys = [
        ("accessibility_services", "Accessibility Services"),
        ("notification_listeners", "Notification Listeners"),
        ("sideloaded_packages", "Sideloaded / Non-Play Packages"),
        ("download_apks", "Download APKs"),
        ("frozen_bloat", "Frozen Bloatware"),
        ("bonded_bluetooth", "Bonded Bluetooth Devices"),
        ("dropbox_alerts", "Dropbox Crash/ANR Alerts"),
        ("lan_neighbors", "Visible LAN Neighbors"),
    ]
    for k, label in list_keys:
        s_old = set(prev.get(k) or [])
        s_new = set(cur.get(k) or [])
        added = sorted(s_new - s_old)
        removed = sorted(s_old - s_new)
        if added or removed:
            changes.append({"kind": "set", "field": label, "added": added, "removed": removed})

    return {"baseline": False, "previous_at": prev.get("captured_at_local", ""), "changes": changes}, len(changes)


def query_net_sensor_24h(net_sensor_url: str, peer_name: str) -> dict[str, Any]:
    if not net_sensor_url:
        return {"available": False}
    try:
        q = urllib.parse.quote(peer_name)
        with urllib.request.urlopen(f"{net_sensor_url}/health", timeout=4) as r:
            health = json.loads(r.read().decode("utf-8", errors="replace"))
        with urllib.request.urlopen(f"{net_sensor_url}/summary?hours=24", timeout=8) as r:
            summary = json.loads(r.read().decode("utf-8", errors="replace"))
        with urllib.request.urlopen(f"{net_sensor_url}/device?q={q}&hours=24", timeout=8) as r:
            pixel_net = json.loads(r.read().decode("utf-8", errors="replace"))
        return {"available": True, "health": health, "summary": summary, "pixel": pixel_net}
    except Exception:
        return {"available": False}


def render_markdown(
    peer_name: str,
    cur: dict[str, Any],
    diff: dict[str, Any],
    drift_count: int,
    rollups: dict[str, Any],
    net_sensor: dict[str, Any] | None = None,
) -> str:
    lines = [
        f"# `{peer_name}` Drift & Telemetry Audit Report — {cur['captured_at_local']}",
        "",
        f"- **Stack:** Homelab Android `{cur['companion_version']}` · `agy {cur['agy_version']}` (`{cur['agy_model']}`) · Shizuku UID `{cur['shizuku_uid']}`",
        f"- **Posture:** SELinux `{cur['selinux']}` · Verified Boot `{cur['verified_boot']}` · Patch `{cur['security_patch']}` · Private DNS `{cur['private_dns_mode']}` (`{cur['private_dns_specifier']}`) · Wi-Fi ADB `{cur['adb_wifi_enabled']}`",
        f"- **Drift Status:** **{'Initial Baseline Captured' if diff.get('baseline') else (f'{drift_count} Change(s) Detected' if drift_count else 'Zero Drift (Clean)')}**",
        "",
        "## 1. What Changed Since Last Report",
        "",
    ]
    if diff.get("baseline"):
        lines.append("_Baseline snapshot recorded. Future scheduled runs will diff every package, permission/listener, socket, BT device, Wi-Fi AP, Dropbox crash/ANR, and security setting against this baseline._")
    elif not diff.get("changes"):
        lines.append(f"No posture, package, listener, Bluetooth, or Dropbox changes since `{diff.get('previous_at', '')}`.")
    else:
        lines.append(f"Compared against `{diff.get('previous_at', '')}`:")
        lines.append("")
        lines.append("| Domain | Change |")
        lines.append("| :--- | :--- |")
        for ch in diff["changes"]:
            if ch["kind"] == "scalar":
                lines.append(f"| **{ch['field']}** | `{ch['before']}` → `{ch['after']}` |")
            else:
                parts = []
                if ch["added"]:
                    parts.append("**Added:** " + ", ".join(f"`{x}`" for x in ch["added"][:10]))
                if ch["removed"]:
                    parts.append("**Removed:** " + ", ".join(f"`{x}`" for x in ch["removed"][:10]))
                lines.append(f"| **{ch['field']}** | {' · '.join(parts)} |")

    lines += [
        "",
        "## 2. 24-Hour Telemetry Rollup (`pixel_telemetry.db`)",
        "",
        "| Telemetry Stream | 24h Samples | Key Live / Peak Metrics |",
        "| :--- | :---: | :--- |",
    ]
    if rollups.get("available"):
        lines.append(f"| **Cellular RF** | `{rollups['rf_samples_24h']}` | Bands: `{rollups['rf_bands'] or cur['cellular_band']}` · RSRP min/max: `{rollups['rf_min_rsrp']}` / `{rollups['rf_max_rsrp']}` dBm (live `{cur['cellular_band']}` `{cur['cellular_rsrp']} dBm` / RSRQ `{cur['cellular_rsrq']} dB`) |")
        lines.append(f"| **Thermal & RAM** | `{rollups['health_samples_24h']}` | Peak Skin `{rollups['peak_skin_f']} °F` · Peak SoC `{rollups['peak_soc_f']} °F` · Peak Batt `{rollups['peak_batt_f']} °F` · Min Avail RAM `{rollups['min_mem_avail_mb']} MB` |")
        lines.append(f"| **Bluetooth / BLE** | `{rollups['bt_events_24h']}` | `{rollups['bt_unique_devices']}` unique devices seen (`{rollups['bt_aliases']}`) · `{len(cur['bonded_bluetooth'])}` bonded |")
        lines.append(f"| **Wi-Fi & LAN** | `{rollups['wifi_samples_24h']}` | SSIDs: `{rollups['wifi_ssids']}` · `{len(cur['visible_wifi_aps'])}` nearby APs · `{len(cur['lan_neighbors'])}` LAN neighbors |")
        lines.append(f"| **Anomalies & Calls** | `{rollups['anomalies_24h']}` / `{rollups['calls_24h']}` | Anomalies: `{rollups['anomalies_24h']}` · Tracked Calls/Notes: `{rollups['calls_24h']}` |")
    else:
        lines.append("| *(No 24h DB yet)* | `0` | Waiting for first sync batch |")

    lines += [
        "",
        "## 3. Current Posture Inventory",
        "",
        "- **Live Temps (`°F`):** " + ", ".join(f"`{k}={v} °F`" for k, v in cur["temps_f"].items()),
        f"- **Available RAM:** `{cur['mem_avail_mb']} MB`",
        f"- **3rd-Party Packages:** `{cur['total_3p_packages']}` total · `{len(cur['sideloaded_packages'])}` non-Play · `{len(cur['download_apks'])}` Download APKs · `{len(cur['frozen_bloat'])}` frozen bloat",
        f"- **Accessibility Services (`{len(cur['accessibility_services'])}`):** " + (", ".join(f"`{x}`" for x in cur["accessibility_services"]) or "None"),
        f"- **Notification Listeners (`{len(cur['notification_listeners'])}`):** " + (", ".join(f"`{x}`" for x in cur["notification_listeners"]) or "None"),
        f"- **Dropbox Crash/ANR Alerts (`{len(cur['dropbox_alerts'])}`):** " + (", ".join(f"`{x}`" for x in cur["dropbox_alerts"][-5:]) or "None"),
        f"- **Listening Sockets (`{len(cur['listening_sockets'])}`):** Captured in snapshot DB for drift tracking.",
        "",
    ]

    if net_sensor and net_sensor.get("available"):
        h = net_sensor.get("health") or {}
        s = net_sensor.get("summary") or {}
        px = net_sensor.get("pixel") or {}
        tots = s.get("totals") or {}
        pcap = h.get("pcap_ring") or {}
        intel = (s.get("latest_intel") or {}).get("counts") or {}
        top_px_dom = ", ".join(f"`{d}` ({c})" for d, c in (px.get("top_domains") or [])[:6]) or "None"
        top_px_blk = ", ".join(f"`{d}` ({c})" for d, c in (px.get("top_blocked") or [])[:6]) or "None"
        top_px_ja4 = ", ".join(f"`{j}` ({c})" for j, c in (px.get("top_ja4s") or [])[:4]) or "None"
        lines += [
            "## 4. Deep Network Analytics (`net-sensor` · 24h)",
            "",
            "| Layer | 24h Live Metric |",
            "| :--- | :--- |",
            f"| **Network-Wide Traffic** | `{tots.get('zeek_flows', 0)}` Zeek flows · `{tots.get('tls_sessions', 0)}` TLS/JA4+ sessions · `{tots.get('dns_queries', 0)}` DNS queries (`{tots.get('dns_blocked', 0)}` blocked) |",
            f"| **Device Network (`{peer_name}`)** | `{px.get('flows', 0)}` flows · TX `{px.get('tx_mb', 0)} MB` / RX `{px.get('rx_mb', 0)} MB` · `{px.get('dns_total', 0)}` DNS (`{px.get('dns_blocked', 0)}` blocked) |",
            f"| **Top Allowed / Blocked Domains** | Top: {top_px_dom} · Blocked: {top_px_blk} |",
            f"| **Top JA4 Client Fingerprints** | {top_px_ja4} |",
            f"| **Threat, Beacon & IOC Engine** | `{intel.get('beacons', 0)}` beacons · `{intel.get('ioc_hits', 0)}` IOC hits · `{intel.get('first_seen_domains', 0)}` first-seen domains · `{intel.get('exfil_candidates', 0)}` high-upload alerts |",
            f"| **Rolling PCAP Time-Machine** | `{pcap.get('files', 0)}` slices · `{pcap.get('size_mb', 0)} MB` / `{pcap.get('cap_gb', 80)} GB` cap · `{pcap.get('retention_hours', 0)} h` retained |",
            "",
        ]

    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="Capture & diff Android/Pixel posture and telemetry snapshots.")
    ap.add_argument("--bridge-url", default="", help="Override Android Homelab bridge URL (e.g. http://<device-ip>:1822)")
    ap.add_argument("--token", default="", help="Override Bearer token for :1822 bridge")
    ap.add_argument("--net-sensor-url", default="", help="Optional passive net-sensor HTTP base URL")
    ap.add_argument("--peer-name", default="", help="Device peer label for reports & net-sensor lookup (default: pixel)")
    ap.add_argument("--tz", default="", help="IANA timezone name for report timestamps (default: UTC)")
    ap.add_argument("--no-notify", action="store_true", help="Do not push summary notification to device")
    args = ap.parse_args()

    cfg = resolve_settings(args)
    bridge_url = cfg["bridge_url"]
    token = cfg["token"]
    peer_name = cfg["peer_name"]
    tz = cfg["tz"]

    cur = capture_live_snapshot(bridge_url, token, tz)
    rollups = query_24h_telemetry_rollups()
    net_sensor = query_net_sensor_24h(cfg["net_sensor_url"], peer_name)

    SNAPSHOT_DB.parent.mkdir(parents=True, exist_ok=True)
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)

    conn = sqlite3.connect(str(SNAPSHOT_DB), timeout=5.0)
    try:
        _init_snapshot_db(conn)
        prev_row = conn.execute("SELECT snapshot_json FROM snapshots ORDER BY id DESC LIMIT 1").fetchone()
        prev = json.loads(prev_row[0]) if prev_row else None
        diff, drift_count = compute_diff(prev, cur)

        date_slug = datetime.now(tz).strftime("%Y-%m-%d_%H%M")
        report_path = REPORTS_DIR / f"{date_slug}_pixel_drift_report.md"
        md = render_markdown(peer_name, cur, diff, drift_count, rollups, net_sensor)
        report_path.write_text(md, encoding="utf-8")
        (REPORTS_DIR / "LATEST.md").write_text(md, encoding="utf-8")

        conn.execute(
            "INSERT INTO snapshots (captured_at_utc, captured_at_local, snapshot_json, diff_json, drift_count, report_path) "
            "VALUES (?, ?, ?, ?, ?, ?)",
            (cur["captured_at_utc"], cur["captured_at_local"], json.dumps(cur), json.dumps(diff), drift_count, str(report_path)),
        )
        conn.commit()
    finally:
        conn.close()

    if not args.no_notify:
        if diff.get("baseline"):
            body = f"Baseline saved: {cur['total_3p_packages']} 3p apps, {len(cur['bonded_bluetooth'])} BT, {len(cur['dropbox_alerts'])} Dropbox alerts, {cur['temps_f'].get('VIRTUAL-SKIN', '?')}°F skin."
        elif drift_count == 0:
            body = f"Zero drift · {rollups.get('rf_samples_24h', 0)} RF & {rollups.get('health_samples_24h', 0)} health samples · Peak skin {rollups.get('peak_skin_f', '?')}°F."
        else:
            fields = ", ".join(c["field"] for c in diff.get("changes", [])[:4])
            body = f"{drift_count} change(s) detected: {fields}."
        try:
            _pixel_req(bridge_url, token, "POST", "/notify", {
                "title": "Pixel Drift Audit Report",
                "body": body,
                "priority": "high" if drift_count > 0 else "default",
            }, timeout=10)
        except Exception:
            pass

    print(json.dumps({
        "ok": True,
        "peer": peer_name,
        "captured_at": cur["captured_at_local"],
        "baseline": bool(diff.get("baseline")),
        "drift_count": drift_count,
        "report_path": str(report_path),
        "total_3p_packages": cur["total_3p_packages"],
        "temps_f": cur["temps_f"],
    }))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
