#!/usr/bin/env python3
"""Download and SHA-512 verify the official Android ARM64 Antigravity CLI binary into SovereignDeck jniLibs."""
from __future__ import annotations

import hashlib
import json
import pathlib
import tarfile
import tempfile
import urllib.request

MANIFEST_URL = "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"
PROJECT_ROOT = pathlib.Path(__file__).resolve().parent.parent
TARGET = PROJECT_ROOT / "app" / "src" / "main" / "jniLibs" / "arm64-v8a" / "libagy.so"


def main() -> int:
    req = urllib.request.Request(MANIFEST_URL, headers={"User-Agent": "sovereigndeck-build/1.0"})
    manifest = json.loads(urllib.request.urlopen(req, timeout=20).read().decode("utf-8"))
    version = manifest["version"]
    url = manifest["url"]
    expected_sha512 = manifest["sha512"].strip().lower()
    print(f"Fetching Antigravity CLI android_arm64 v{version} -> {TARGET}")

    TARGET.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as td:
        arc = pathlib.Path(td) / "cli_android_arm64.tar.gz"
        urllib.request.urlretrieve(url, arc)
        got = hashlib.sha512(arc.read_bytes()).hexdigest().lower()
        if got != expected_sha512:
            raise RuntimeError(f"SHA-512 mismatch: expected {expected_sha512[:16]}..., got {got[:16]}...")
        with tarfile.open(arc, "r:gz") as tf:
            member = tf.extractfile("antigravity")
            if member is None:
                raise RuntimeError("Missing 'antigravity' binary inside archive")
            tmp = TARGET.with_suffix(".so.tmp")
            with open(tmp, "wb") as out:
                while True:
                    chunk = member.read(1024 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
            tmp.replace(TARGET)
    print(f"Verified SHA-512 OK: {TARGET} ({TARGET.stat().st_size:,} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
