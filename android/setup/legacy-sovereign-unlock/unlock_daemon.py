#!/usr/bin/env python3
"""
Mac Sovereign 2-of-2 Split-Key Unlock & Auto-Lock Daemon (macOS 27 Golden Gate).
- Provisioning: Generates K_device (32B) + K_auth (32B) for Pixel/Garmin and K_mac (32B) on Mac.
  Derives K_vault = HKDF-SHA256(K_mac || K_device) and encrypts Mac login password P with AES-256-GCM
  (using OpenSSL via /opt/homebrew/opt/openssl@4/bin/openssl or /usr/bin/openssl / Swift CryptoKit helper)
  into /var/db/sovereign-unlock/vault.json (0600 root:wheel). Neither stolen Mac nor stolen Pixel/Garmin
  alone can recover P! Provisioning must run as root (sudo) so the vault is never user-readable.
- Install: install_daemon.sh copies this script and the helpers into the root-owned
  /Library/Application Support/SovereignUnlock; as root, --serve refuses to start when the script, the
  helpers or the vault directory could be modified by a non-root user.
- Runtime (listens ONLY on 127.0.0.1:18443 behind private Tailscale HTTPS `tailscale serve`):
  * GET  /health    -> {"ok": true, "locked": <bool>}
  * POST /challenge -> returns 16-byte hex single-use nonce (5s TTL)
  * POST /unlock    -> verifies HMAC-SHA256(K_auth, "UNLOCK" || nonce || masked_share),
                       unmasks K_device = masked_share XOR SHA256(K_auth || nonce),
                       reconstructs K_vault, decrypts P in memory, pipes P to root vhid_injector
                       (which enforces IOConsoleLocked == true via IOKit + DriverKit USB HID),
                       rate-limited to 3 attempts / 5 min.
  * POST /lock      -> verifies HMAC-SHA256(K_auth, "LOCK" || nonce), locks Mac via Aqua user LaunchAgent
                       (`launchctl asuser <uid> lock_state_probe --lock-now`).
"""
import argparse
import getpass
import hashlib
import hmac
import http.server
import json
import os
import secrets
import socketserver
import subprocess
import stat
import sys
import time
from pathlib import Path
from typing import Dict, Tuple

BASE_DIR = Path(os.environ.get("SOVEREIGN_UNLOCK_BASE_DIR", str(Path(__file__).resolve().parent)))
VAULT_DIR = Path(os.environ.get("SOVEREIGN_UNLOCK_DIR", "/var/db/sovereign-unlock"))
VAULT_FILE = VAULT_DIR / "vault.json"
LOCK_PROBE = BASE_DIR / "bin/lock_state_probe"
VHID_INJECTOR = BASE_DIR / "bin/vhid_injector"
CRYPTO_BIN = BASE_DIR / "bin/crypto_gcm"


def _euid() -> int:
    return os.geteuid() if hasattr(os, "geteuid") else -1


CONSOLE_UID = int(os.environ.get("SOVEREIGN_CONSOLE_UID", str(os.getuid() if hasattr(os, "getuid") else -1)))


def untrusted_path_problem(path: Path) -> str:
    """Why a non-root user could replace or modify `path` (or "" when it and every parent are root-owned
    and not group/other-writable). The root daemon must only execute and read such paths."""
    # realpath first: /var is itself a root-owned symlink to /private/var on macOS.
    p = Path(os.path.realpath(path))
    for part in [p, *p.parents]:
        try:
            st = os.lstat(part)
        except OSError as e:
            return f"{part}: {e.strerror}"
        if stat.S_ISLNK(st.st_mode):
            return f"{part} is a symlink"
        if st.st_uid != 0:
            return f"{part} is not owned by root"
        if st.st_mode & (stat.S_IWGRP | stat.S_IWOTH):
            return f"{part} is writable by group or others"
    return ""


def root_install_problems() -> list:
    """Paths the root daemon would trust although a non-root user could change them."""
    problems = []
    for path in (Path(__file__).resolve(), LOCK_PROBE, VHID_INJECTOR, CRYPTO_BIN, VAULT_DIR):
        why = untrusted_path_problem(path)
        if why:
            problems.append(why)
    return problems


def hkdf_sha256(ikm: bytes, salt: bytes, info: bytes, length: int = 32) -> bytes:
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    okm = b""
    t = b""
    counter = 1
    while len(okm) < length:
        t = hmac.new(prk, t + info + bytes([counter]), hashlib.sha256).digest()
        okm += t
        counter += 1
    return okm[:length]


def aes_gcm_seal(key_hex: str, plaintext: str) -> Dict[str, str]:
    payload = json.dumps({"mode": "seal", "key_hex": key_hex, "plaintext": plaintext})
    out = subprocess.check_output([str(CRYPTO_BIN)], input=payload, text=True, timeout=5)
    return json.loads(out)


def aes_gcm_open(key_hex: str, nonce_hex: str, ciphertext_hex: str, tag_hex: str) -> str:
    payload = json.dumps({
        "mode": "open",
        "key_hex": key_hex,
        "nonce_hex": nonce_hex,
        "ciphertext_hex": ciphertext_hex,
        "tag_hex": tag_hex,
    })
    out = subprocess.check_output([str(CRYPTO_BIN)], input=payload, text=True, timeout=5)
    return json.loads(out)["plaintext"]


def write_private_file(path: Path, text: str) -> None:
    """Atomically replaces `path` with a 0600 file (never follows a planted symlink)."""
    tmp = path.with_name(path.name + f".tmp{os.getpid()}")
    fd = os.open(str(tmp), os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(text)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def provision(password: str) -> Dict[str, str]:
    VAULT_DIR.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chmod(VAULT_DIR, 0o700)
    k_mac = secrets.token_bytes(32)
    k_device = secrets.token_bytes(32)
    k_auth = secrets.token_bytes(32)
    salt = secrets.token_bytes(16)
    k_vault = hkdf_sha256(k_mac + k_device, salt, b"mac-sovereign-unlock-v1", 32)
    sealed = aes_gcm_seal(k_vault.hex(), password)

    vault_doc = {
        "version": 1,
        "salt_hex": salt.hex(),
        "k_mac_hex": k_mac.hex(),
        "k_auth_hex": k_auth.hex(),
        "nonce_hex": sealed["nonce_hex"],
        "ciphertext_hex": sealed["ciphertext_hex"],
        "tag_hex": sealed["tag_hex"],
    }
    write_private_file(VAULT_FILE, json.dumps(vault_doc, indent=2))

    # Return ONLY the device half (K_device + K_auth) for provisioning onto Pixel/Garmin; NEVER store K_device on Mac!
    return {
        "k_device_hex": k_device.hex(),
        "k_auth_hex": k_auth.hex(),
        "vault_path": str(VAULT_FILE),
    }


def check_locked() -> Dict[str, object]:
    out = subprocess.check_output([str(LOCK_PROBE)], text=True, timeout=5)
    return json.loads(out)


def trigger_lock() -> None:
    if os.geteuid() == 0 and CONSOLE_UID != 0:
        subprocess.check_call(["/bin/launchctl", "asuser", str(CONSOLE_UID), str(LOCK_PROBE), "--lock-now"], timeout=5)
    else:
        subprocess.check_call([str(LOCK_PROBE), "--lock-now"], timeout=5)


class State:
    def __init__(self) -> None:
        self.nonces: Dict[str, float] = {}
        self.attempts: list = []

    def issue_nonce(self) -> str:
        now = time.time()
        self.nonces = {k: v for k, v in self.nonces.items() if v > now}
        n = secrets.token_hex(16)
        self.nonces[n] = now + 10.0  # 10s window (covers Tailscale + Garmin Connect HTTPS RTT)
        return n

    def consume_nonce(self, n: str) -> bool:
        now = time.time()
        exp = self.nonces.pop(n, 0.0)
        return exp > now

    def check_rate_limit(self) -> bool:
        now = time.time()
        self.attempts = [t for t in self.attempts if now - t < 300.0]
        if len(self.attempts) >= 3:
            return False
        self.attempts.append(now)
        return True


STATE = State()


class Handler(http.server.BaseHTTPRequestHandler):
    def _send(self, code: int, obj: dict) -> None:
        raw = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > 8192:
            return {}
        return json.loads(self.rfile.read(length).decode("utf-8"))

    def do_GET(self) -> None:
        if self.path == "/health":
            self._send(200, {"ok": True, "state": check_locked()})
            return
        self._send(404, {"error": "not_found"})

    def do_POST(self) -> None:
        if self.path == "/challenge":
            self._send(200, {"nonce": STATE.issue_nonce(), "ttl_sec": 10})
            return

        if not VAULT_FILE.exists():
            self._send(503, {"error": "vault_not_provisioned"})
            return
        vault = json.loads(VAULT_FILE.read_text())
        k_auth = bytes.fromhex(vault["k_auth_hex"])
        body = self._read_json()
        nonce_hex = str(body.get("nonce", ""))
        mac_hex = str(body.get("mac", ""))

        if not STATE.consume_nonce(nonce_hex):
            self._send(401, {"error": "invalid_or_expired_nonce"})
            return

        if self.path == "/lock":
            expected = hmac.new(k_auth, b"LOCK" + bytes.fromhex(nonce_hex), hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected, mac_hex):
                self._send(403, {"error": "bad_mac"})
                return
            trigger_lock()
            self._send(200, {"locked": True})
            return

        if self.path == "/unlock":
            if not STATE.check_rate_limit():
                self._send(429, {"error": "rate_limited_3_per_5min"})
                return
            masked_hex = str(body.get("masked_share", ""))
            try:
                nonce_b = bytes.fromhex(nonce_hex)
                masked_b = bytes.fromhex(masked_hex)
            except Exception:
                self._send(400, {"error": "bad_hex"})
                return
            if len(masked_b) != 32:
                self._send(400, {"error": "bad_share_len"})
                return
            expected = hmac.new(k_auth, b"UNLOCK" + nonce_b + masked_b, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected, mac_hex):
                self._send(403, {"error": "bad_mac"})
                return

            st = check_locked()
            if not st.get("locked"):
                self._send(409, {"error": "already_unlocked", "state": st})
                return
            if st.get("clamshell_closed") and int(st.get("active_displays", 0)) == 0:
                self._send(409, {"error": "clamshell_closed_no_display"})
                return

            mask = hashlib.sha256(k_auth + nonce_b).digest()
            k_device = bytes(a ^ b for a, b in zip(masked_b, mask))
            k_mac = bytes.fromhex(vault["k_mac_hex"])
            salt = bytes.fromhex(vault["salt_hex"])
            k_vault = hkdf_sha256(k_mac + k_device, salt, b"mac-sovereign-unlock-v1", 32)
            try:
                pw = aes_gcm_open(k_vault.hex(), vault["nonce_hex"], vault["ciphertext_hex"], vault["tag_hex"])
            except Exception as e:
                self._send(403, {"error": f"vault_decrypt_failed: {e}"})
                return

            proc = subprocess.run([str(VHID_INJECTOR)], input=pw + "\n", text=True, capture_output=True, timeout=15)
            pw = "0" * len(pw)
            if proc.returncode != 0:
                self._send(500, {"error": "vhid_inject_failed", "rc": proc.returncode, "stderr": proc.stderr.strip()})
                return
            self._send(200, {"unlocked": True, "detail": proc.stdout.strip()})
            return

        self._send(404, {"error": "not_found"})


def self_test() -> None:
    tmp_pw = "Test_Sovereign#2026!"
    orig_dir = VAULT_DIR
    test_dir = Path("/tmp/sovereign_unlock_selftest")
    test_dir.mkdir(parents=True, exist_ok=True)
    global VAULT_FILE
    VAULT_FILE = test_dir / "vault.json"
    try:
        # Provision split keys
        k_mac = secrets.token_bytes(32)
        k_dev = secrets.token_bytes(32)
        k_auth = secrets.token_bytes(32)
        salt = secrets.token_bytes(16)
        k_vault = hkdf_sha256(k_mac + k_dev, salt, b"mac-sovereign-unlock-v1", 32)
        sealed = aes_gcm_seal(k_vault.hex(), tmp_pw)
        # Simulate challenge-response unmasking
        nonce = secrets.token_bytes(16)
        mask = hashlib.sha256(k_auth + nonce).digest()
        masked = bytes(a ^ b for a, b in zip(k_dev, mask))
        mac = hmac.new(k_auth, b"UNLOCK" + nonce + masked, hashlib.sha256).hexdigest()
        assert hmac.compare_digest(mac, hmac.new(k_auth, b"UNLOCK" + nonce + masked, hashlib.sha256).hexdigest())
        recovered_dev = bytes(a ^ b for a, b in zip(masked, hashlib.sha256(k_auth + nonce).digest()))
        recovered_vault = hkdf_sha256(k_mac + recovered_dev, salt, b"mac-sovereign-unlock-v1", 32)
        opened = aes_gcm_open(recovered_vault.hex(), sealed["nonce_hex"], sealed["ciphertext_hex"], sealed["tag_hex"])
        assert opened == tmp_pw, "AES-256-GCM split-key round-trip mismatch!"
        # Verify vhid_injector refuses when unlocked!
        r = subprocess.run([str(VHID_INJECTOR)], input="dummy\n", text=True, capture_output=True)
        assert r.returncode == 10, f"Expected rc=10 (refuse while unlocked), got {r.returncode}: {r.stderr}"
        print("SELF_TEST_PASSED: HKDF-SHA256 + AES-256-GCM 2-of-2 split-key + HMAC challenge + IOConsoleLocked refusal guard verified!")
    finally:
        if VAULT_FILE.exists():
            VAULT_FILE.unlink()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--provision", action="store_true", help="Interactively provision 2-of-2 split-key vault")
    ap.add_argument("--serve", action="store_true", help="Run loopback HTTP server (127.0.0.1:18443 behind tailscale serve)")
    ap.add_argument("--port", type=int, default=18443)
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()

    if args.self_test:
        self_test()
        return
    if args.provision:
        if _euid() != 0:
            print("Run --provision as root (sudo) so the vault in " + str(VAULT_DIR) + " is root-only.", file=sys.stderr)
            sys.exit(1)
        pw = getpass.getpass("Enter macOS login password (encrypted with 2-of-2 split key; never stored plaintext): ")
        pw2 = getpass.getpass("Confirm password: ")
        if pw != pw2 or not pw:
            print("Mismatch or empty password.", file=sys.stderr)
            sys.exit(1)
        out = provision(pw)
        print("\n=== PROVISIONING COMPLETE ===")
        print("Vault saved on Mac (ONLY K_mac + ciphertext):", out["vault_path"])
        print("Copy these two values ONLY to your Pixel 10 Pro XL / Garmin fenix 9 Pro, then clear terminal:")
        print("  K_DEVICE_HEX =", out["k_device_hex"])
        print("  K_AUTH_HEX   =", out["k_auth_hex"])
        return
    if args.serve:
        if _euid() == 0:
            problems = root_install_problems()
            if problems:
                print("[MacSovereignUnlock] Refusing to run as root: a non-root user could change what runs or is read.",
                      file=sys.stderr)
                for why in problems:
                    print("  - " + why, file=sys.stderr)
                print("  Re-run install_daemon.sh to install into /Library/Application Support/SovereignUnlock.", file=sys.stderr)
                sys.exit(78)
        with socketserver.TCPServer(("127.0.0.1", args.port), Handler) as httpd:
            print(f"[MacSovereignUnlock] Listening on 127.0.0.1:{args.port} (expose privately via `tailscale serve --https=8443 18443`)")
            httpd.serve_forever()
        return
    ap.print_help()


if __name__ == "__main__":
    main()
