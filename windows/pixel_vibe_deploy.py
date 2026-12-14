#!/usr/bin/env python3
"""
Couch-to-Pixel Autonomous Android App Builder & Shizuku Deployer.

Builds any Gradle Android project (or takes a pre-built APK), transfers it to
a Pixel device, installs it silently via SovereignDeck's Shizuku UID 2000 bridge
(:1822/shizuku/action install_apk) with automatic ADB fallback, and launches it
on screen so voice-driven mobile app prototyping loops take seconds.

Configuration (zero hardcoded IPs, serials, or tokens):
  - ~/.config/pixel/config.json (or ~/.config/pixel-bridge/config.json)
  - ~/.config/pixel-bridge/secrets.json (tasker_token / bridge_token)
  - Optional env overrides: PIXEL_BRIDGE_URL, PIXEL_BRIDGE_TOKEN, PIXEL_ADB_SERIAL
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path


def _load_json(path: Path) -> dict:
    try:
        if path.exists():
            return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        pass
    return {}


def resolve_bridge_config() -> tuple[str, str, str]:
    """Return (bridge_url, bearer_token, preferred_serial) from local user config."""
    home = Path.home()
    cfg = _load_json(home / ".config" / "pixel" / "config.json")
    if not cfg:
        cfg = _load_json(home / ".config" / "pixel-bridge" / "config.json")
    secrets = _load_json(home / ".config" / "pixel-bridge" / "secrets.json")

    bridge_url = (
        os.environ.get("PIXEL_BRIDGE_URL")
        or cfg.get("bridge_url")
        or (f"http://{cfg['tailscale_ip']}:1822" if cfg.get("tailscale_ip") else "")
        or (f"http://{cfg['lan_ip']}:1822" if cfg.get("lan_ip") else "")
        or ""
    ).rstrip("/")

    token = (
        os.environ.get("PIXEL_BRIDGE_TOKEN")
        or secrets.get("tasker_token")
        or secrets.get("bridge_token")
        or cfg.get("bridge_token")
        or ""
    ).strip()

    serial = (
        os.environ.get("PIXEL_ADB_SERIAL")
        or cfg.get("adb_serial")
        or ""
    ).strip()
    return bridge_url, token, serial


def bridge_request(bridge_url: str, token: str, method: str, path: str, body: dict | None = None, timeout: int = 30) -> tuple[int, dict]:
    if not bridge_url or not token:
        return 0, {"ok": False, "error": "bridge_url or token not configured"}
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Authorization": f"Bearer {token}"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(f"{bridge_url}{path}", data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw) if raw.strip().startswith("{") else {"ok": True, "raw": raw}
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            return exc.code, json.loads(raw)
        except Exception:
            return exc.code, {"ok": False, "error": raw[:240]}
    except Exception as exc:
        return 0, {"ok": False, "error": str(exc)}


def find_adb() -> str:
    for cand in (
        shutil.which("adb"),
        str(Path.home() / ".local" / "bin" / ("adb.cmd" if os.name == "nt" else "adb")),
        "/opt/homebrew/bin/adb",
    ):
        if cand and Path(cand).exists():
            return cand
    return "adb"


def resolve_adb_serial(adb: str, preferred: str, bridge_url: str, token: str) -> str:
    if preferred:
        return preferred
    try:
        out = subprocess.check_output([adb, "devices"], text=True, timeout=8)
        online = [ln.split()[0] for ln in out.splitlines()[1:] if "\tdevice" in ln]
        if online:
            return online[0]
    except Exception:
        pass
    # Self-heal wireless ADB target using live :1822/status adb_tls_port
    code, st = bridge_request(bridge_url, token, "GET", "/status", timeout=6)
    if code == 200 and st.get("adb_tls_port"):
        ip = st.get("lan_ip") or st.get("tailscale_ip") or ""
        if ip:
            target = f"{ip}:{st['adb_tls_port']}"
            subprocess.run([adb, "connect", target], capture_output=True, text=True, timeout=8)
            return target
    return ""


def detect_package_id(project_dir: Path | None, apk_path: Path) -> str:
    # 1. Try aapt2 badging if available in ANDROID_HOME
    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    if android_home:
        bt_dir = Path(android_home) / "build-tools"
        if bt_dir.exists():
            exe = "aapt2.exe" if os.name == "nt" else "aapt2"
            cands = sorted(bt_dir.glob(f"*/{exe}"), reverse=True)
            if cands:
                try:
                    out = subprocess.check_output([str(cands[0]), "dump", "packagename", str(apk_path)], text=True, timeout=10).strip()
                    if out:
                        return out.splitlines()[0].strip()
                except Exception:
                    pass
    # 2. Fallback: inspect app/build.gradle(.kts)
    if project_dir:
        for rel in ("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts", "build.gradle"):
            gp = project_dir / rel
            if gp.exists():
                txt = gp.read_text(encoding="utf-8", errors="ignore")
                m = re.search(r'applicationId\s*=?\s*["\']([a-zA-Z0-9._]+)["\']', txt)
                if m:
                    return m.group(1)
    return ""


def build_gradle_project(project_dir: Path, variant: str) -> Path:
    gradlew = project_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not gradlew.exists():
        raise FileNotFoundError(f"Gradle wrapper not found in {project_dir}")
    task = "assembleRelease" if variant == "release" else "assembleDebug"
    cmd = [str(gradlew), task, "--no-daemon"]
    res = subprocess.run(cmd, cwd=str(project_dir), capture_output=True, text=True, timeout=600)
    if res.returncode != 0:
        tail = "\n".join((res.stderr or res.stdout).splitlines()[-25:])
        raise RuntimeError(f"Gradle {task} failed (rc={res.returncode}):\n{tail}")
    apk_root = project_dir / "app" / "build" / "outputs" / "apk" / variant
    apks = sorted(apk_root.glob("*.apk"), key=lambda p: p.stat().st_mtime, reverse=True) if apk_root.exists() else []
    if not apks:
        apks = sorted(project_dir.rglob("*.apk"), key=lambda p: p.stat().st_mtime, reverse=True)
    if not apks:
        raise FileNotFoundError(f"No APK produced under {project_dir}")
    return apks[0]


def main() -> int:
    ap = argparse.ArgumentParser(description="Build & silently deploy Android APK to Pixel via Shizuku UID 2000.")
    src_grp = ap.add_mutually_exclusive_group(required=True)
    src_grp.add_argument("--project", type=Path, help="Path to Gradle Android project directory")
    src_grp.add_argument("--apk", type=Path, help="Path to pre-built .apk file")
    ap.add_argument("--variant", choices=["debug", "release"], default="debug", help="Gradle build variant (default: debug)")
    ap.add_argument("--package", default="", help="Override Android package name to launch after install")
    ap.add_argument("--no-launch", action="store_true", help="Install only; do not auto-launch app on Pixel")
    ap.add_argument("--keep-apk", action="store_true", help="Keep staged APK in /sdcard/Download/ after install")
    ap.add_argument("--serial", default="", help="Explicit ADB serial override")
    ap.add_argument("--json", action="store_true", help="Emit JSON result only")
    args = ap.parse_args()

    t0 = time.time()
    bridge_url, token, cfg_serial = resolve_bridge_config()
    adb = find_adb()

    try:
        if args.project:
            project_dir = args.project.expanduser().resolve()
            apk_path = build_gradle_project(project_dir, args.variant)
        else:
            project_dir = None
            apk_path = args.apk.expanduser().resolve()
            if not apk_path.exists():
                raise FileNotFoundError(f"APK not found: {apk_path}")

        pkg = args.package.strip() or detect_package_id(project_dir, apk_path)
        serial = resolve_adb_serial(adb, args.serial or cfg_serial, bridge_url, token)
        if not serial:
            raise RuntimeError("No reachable ADB serial found for Pixel")

        remote_name = re.sub(r"[^A-Za-z0-9._\-]+", "_", apk_path.name)
        remote_path = f"/sdcard/Download/{remote_name}"
        push = subprocess.run([adb, "-s", serial, "push", str(apk_path), remote_path], capture_output=True, text=True, timeout=120)
        if push.returncode != 0:
            raise RuntimeError(f"adb push failed: {push.stderr.strip() or push.stdout.strip()}")

        # Preferred path: SovereignDeck Shizuku UID 2000 silent install (+ auto-launch)
        install_method = "shizuku"
        payload = {"action": "install_apk", "filename": remote_name}
        if pkg and not args.no_launch:
            payload["launch_package"] = pkg
        code, res = bridge_request(bridge_url, token, "POST", "/shizuku/action", payload, timeout=90)
        if code != 200 or not res.get("ok"):
            # Fallback to direct ADB install -r + launch
            install_method = "adb_fallback"
            inst = subprocess.run([adb, "-s", serial, "install", "-r", "-t", str(apk_path)], capture_output=True, text=True, timeout=120)
            if inst.returncode != 0:
                raise RuntimeError(f"Shizuku install failed ({res.get('error')}) AND adb install failed: {inst.stderr.strip() or inst.stdout.strip()}")
            res = {"ok": True, "detail": inst.stdout.strip()}

        launched = False
        if pkg and not args.no_launch:
            # Ensure launched even if older SovereignDeck version didn't support launch_package yet
            if not res.get("launched"):
                lcode, lres = bridge_request(bridge_url, token, "POST", "/shizuku/action", {"action": "launch_pkg", "package": pkg}, timeout=15)
                if lcode == 200 and lres.get("ok"):
                    launched = True
                else:
                    mres = subprocess.run(
                        [adb, "-s", serial, "shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"],
                        capture_output=True, text=True, timeout=15,
                    )
                    launched = mres.returncode == 0
            else:
                launched = True

        if not args.keep_apk:
            subprocess.run([adb, "-s", serial, "shell", "rm", "-f", remote_path], capture_output=True, timeout=10)

        out = {
            "ok": True,
            "apk": str(apk_path),
            "size_bytes": apk_path.stat().st_size,
            "package": pkg,
            "install_method": install_method,
            "launched": launched,
            "duration_s": round(time.time() - t0, 2),
        }
        if args.json:
            print(json.dumps(out))
        else:
            print(f"[pixel-vibe-deploy] OK: {apk_path.name} -> {pkg or 'unknown'} via {install_method} (launched={launched}, {out['duration_s']}s)")
        return 0
    except Exception as exc:
        err = {"ok": False, "error": str(exc), "duration_s": round(time.time() - t0, 2)}
        if args.json:
            print(json.dumps(err))
        else:
            print(f"[pixel-vibe-deploy] ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
