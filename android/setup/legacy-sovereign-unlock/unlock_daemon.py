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
- Threaded server, 10s socket timeouts, at most 16 concurrent connections, one unlock at a time.
- Runtime (listens ONLY on 127.0.0.1:18443 behind private Tailscale HTTPS `tailscale serve`):
  * GET  /health    -> {"ok": true} (liveness only; runs no helper)
  * POST /challenge -> returns 16-byte hex single-use nonce (10s TTL). Nonces are stateless (expiry + random
                       + truncated HMAC under a per-process key), so flooding /challenge cannot evict the
                       owner's outstanding nonce; only consumed nonces are remembered until they expire.
  * POST /status    -> verifies HMAC-SHA256(K_auth, "STATUS" || nonce), returns lock/clamshell/display state
  * POST /unlock    -> verifies HMAC-SHA256(K_auth, "UNLOCK" || nonce || masked_share),
                       unmasks K_device = masked_share XOR SHA256(K_auth || nonce),
                       reconstructs K_vault, decrypts P in memory, pipes P to root vhid_injector
                       (which enforces IOConsoleLocked == true via IOKit + DriverKit USB HID),
                       rate-limited to 3 MAC-verified attempts / 5 min (bad MACs never use up the budget).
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
import subprocess
import stat
import sys
import threading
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
    # Both the path as configured and its resolved target: a symlink is only as safe as the directory
    # it sits in (realpath alone would skip that directory), and /var is itself a root-owned symlink
    # to /private/var on macOS.
    for p in (Path(os.path.abspath(path)), Path(os.path.realpath(path))):
        for part in [p, *p.parents]:
            try:
                st = os.lstat(part)
            except OSError as e:
                return f"{part}: {e.strerror}"
            if st.st_uid != 0:
                return f"{part} is not owned by root"
            # A symlink's own mode bits are never used; its target is checked in the resolved pass.
            if not stat.S_ISLNK(st.st_mode) and st.st_mode & (stat.S_IWGRP | stat.S_IWOTH):
                return f"{part} is writable by group or others"
    return ""


def root_install_problems() -> list:
    """Paths the root daemon would trust although a non-root user could change them."""
    problems = []
    for path in (Path(os.path.abspath(__file__)), LOCK_PROBE, VHID_INJECTOR, CRYPTO_BIN, VAULT_DIR):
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


def run_injector(pw: str) -> Tuple[int, str, str]:
    proc = subprocess.run([str(VHID_INJECTOR)], input=pw + "\n", text=True, capture_output=True, timeout=15)
    return proc.returncode, proc.stdout.strip(), proc.stderr.strip()


# vhid_injector exit codes (see vhid_injector.cpp). 19 means the password was typed but Return was not
# sent because the screen unlocked first; it is reported as a failure, never as "unlocked".
INJECTOR_ERRORS = {
    10: "screen_not_locked", 11: "no_password", 12: "virtual_hid_unavailable", 13: "virtual_hid_unavailable",
    14: "virtual_hid_unavailable", 15: "lock_state_changed", 16: "lock_state_changed",
    17: "unsupported_character", 18: "unsupported_keyboard_layout", 19: "return_not_sent",
}

RATE_WINDOW_SEC = 300.0
MAX_UNLOCKS_PER_WINDOW = 3      # authenticated unlock attempts (each one types the password)
MAX_USED_NONCES = 65536         # consumed nonces remembered until they expire (replay protection)
NONCE_TTL_SEC = 10.0            # covers Tailscale + Garmin Connect HTTPS RTT
SOCKET_TIMEOUT_SEC = 10.0
MAX_CONNECTIONS = 16


class State:
    """Thread-safe nonce store and rate limits. Only requests whose MAC verified count towards the
    unlock limit, so unauthenticated callers cannot lock the owner out."""

    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.unlock_busy = threading.Lock()
        self.nonce_key = secrets.token_bytes(32)
        self.used: Dict[bytes, int] = {}
        self.attempts: list = []
        self.bad_macs: list = []

    def _nonce_tag(self, body: bytes) -> bytes:
        return hmac.new(self.nonce_key, b"NONCE" + body, hashlib.sha256).digest()[:8]

    def issue_nonce(self) -> str:
        """16 bytes: 4-byte expiry (unix seconds) + 4 random bytes + 8-byte HMAC tag. Nothing is stored,
        so unauthenticated callers requesting challenges cannot push out the owner's nonce."""
        body = int(time.time() + NONCE_TTL_SEC).to_bytes(4, "big") + secrets.token_bytes(4)
        return (body + self._nonce_tag(body)).hex()

    def consume_nonce(self, n: str) -> bool:
        """True once per nonce we issued that has not expired. Keyed on the decoded bytes, so a
        re-cased or re-spaced copy of a used nonce is still a replay."""
        try:
            raw = bytes.fromhex(n)
        except ValueError:
            return False
        if len(raw) != 16 or not hmac.compare_digest(raw[8:], self._nonce_tag(raw[:8])):
            return False
        exp = int.from_bytes(raw[:4], "big")
        now = time.time()
        if exp < now:
            return False
        with self.lock:
            if len(self.used) >= MAX_USED_NONCES:
                self.used = {k: v for k, v in self.used.items() if v >= now}
                if len(self.used) >= MAX_USED_NONCES:
                    return False  # fail closed rather than forget a nonce that could be replayed
            if raw in self.used:
                return False
            self.used[raw] = exp
        return True

    def check_rate_limit(self) -> bool:
        """Counts one authenticated unlock attempt; False once the window's budget is spent."""
        now = time.time()
        with self.lock:
            self.attempts = [t for t in self.attempts if now - t < RATE_WINDOW_SEC]
            if len(self.attempts) >= MAX_UNLOCKS_PER_WINDOW:
                return False
            self.attempts.append(now)
            return True

    def record_bad_mac(self) -> int:
        """Logs a failed MAC (it never blocks a correct one: HMAC-SHA256 cannot be brute-forced)."""
        now = time.time()
        with self.lock:
            self.bad_macs = [t for t in self.bad_macs if now - t < RATE_WINDOW_SEC]
            self.bad_macs.append(now)
            return len(self.bad_macs)


STATE = State()


def mac_ok(k_auth: bytes, label: bytes, parts: bytes, mac_hex: str) -> bool:
    expected = hmac.new(k_auth, label + parts, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected.encode("ascii"), mac_hex.encode("ascii", "replace"))


class Handler(http.server.BaseHTTPRequestHandler):
    timeout = SOCKET_TIMEOUT_SEC  # per-socket read/write timeout: a stalled client cannot hold a thread
    protocol_version = "HTTP/1.0"

    def log_message(self, fmt: str, *args) -> None:
        sys.stderr.write("[MacSovereignUnlock] %s %s\n" % (self.address_string(), fmt % args))

    def _send(self, code: int, obj: dict) -> None:
        raw = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(raw)

    def _read_json(self) -> dict:
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return {}
        if length <= 0 or length > 8192:
            return {}
        try:
            doc = json.loads(self.rfile.read(length).decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return {}
        return doc if isinstance(doc, dict) else {}

    def do_GET(self) -> None:
        if self.path == "/health":
            # Liveness only: lock, clamshell and display state need an authenticated POST /status.
            self._send(200, {"ok": True})
            return
        self._send(404, {"error": "not_found"})

    def do_POST(self) -> None:
        if self.path == "/challenge":
            self._send(200, {"nonce": STATE.issue_nonce(), "ttl_sec": int(NONCE_TTL_SEC)})
            return
        if self.path not in ("/lock", "/unlock", "/status"):
            self._send(404, {"error": "not_found"})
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
        nonce_b = bytes.fromhex(nonce_hex)  # issued by us, so valid hex

        if self.path in ("/lock", "/status"):
            label = b"LOCK" if self.path == "/lock" else b"STATUS"
            if not mac_ok(k_auth, label, nonce_b, mac_hex):
                STATE.record_bad_mac()
                self._send(403, {"error": "bad_mac"})
                return
            if self.path == "/status":
                self._send(200, {"ok": True, "state": check_locked()})
                return
            trigger_lock()
            self._send(200, {"locked": True})
            return

        # /unlock: verify the MAC first; only authenticated attempts count towards the rate limit.
        masked_hex = str(body.get("masked_share", ""))
        try:
            masked_b = bytes.fromhex(masked_hex)
        except ValueError:
            self._send(400, {"error": "bad_hex"})
            return
        if len(masked_b) != 32:
            self._send(400, {"error": "bad_share_len"})
            return
        if not mac_ok(k_auth, b"UNLOCK", nonce_b + masked_b, mac_hex):
            n = STATE.record_bad_mac()
            self.log_message("rejected /unlock with a bad MAC (%d in the last %ds)", n, int(RATE_WINDOW_SEC))
            self._send(403, {"error": "bad_mac"})
            return
        if not STATE.check_rate_limit():
            self._send(429, {"error": "rate_limited_3_per_5min"})
            return
        if not STATE.unlock_busy.acquire(blocking=False):
            self._send(409, {"error": "unlock_in_progress"})
            return
        try:
            self._unlock(vault, k_auth, nonce_b, masked_b)
        finally:
            STATE.unlock_busy.release()

    def _unlock(self, vault: dict, k_auth: bytes, nonce_b: bytes, masked_b: bytes) -> None:
        st = check_locked()
        if not st.get("locked"):
            self._send(409, {"error": "already_unlocked"})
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
        except Exception:
            self._send(403, {"error": "vault_decrypt_failed"})
            return

        rc, out, err = run_injector(pw)
        pw = "0" * len(pw)
        if rc != 0:
            self._send(500, {"error": "vhid_inject_failed", "reason": INJECTOR_ERRORS.get(rc, "unknown"),
                             "rc": rc, "stderr": err})
            return
        self._send(200, {"unlocked": True, "detail": out})


class UnlockServer(http.server.ThreadingHTTPServer):
    """One thread per connection, capped at MAX_CONNECTIONS; extra connections are closed at once."""

    daemon_threads = True

    def __init__(self, *args, **kwargs) -> None:
        self._slots = threading.BoundedSemaphore(MAX_CONNECTIONS)
        super().__init__(*args, **kwargs)

    def process_request(self, request, client_address) -> None:
        if not self._slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self._slots.release()
            raise

    def process_request_thread(self, request, client_address) -> None:
        try:
            super().process_request_thread(request, client_address)
        finally:
            self._slots.release()


def protocol_self_test() -> None:
    """Exercises the HTTP protocol with stubbed helpers; runs on any OS (no root, no macOS needed)."""
    import tempfile
    import urllib.error
    import urllib.request
    import socket

    global VAULT_FILE, STATE, check_locked, aes_gcm_open, run_injector
    saved = (VAULT_FILE, STATE, check_locked, aes_gcm_open, run_injector)
    injected = []
    with tempfile.TemporaryDirectory() as tmp:
        k_auth = secrets.token_bytes(32)
        k_dev = secrets.token_bytes(32)
        VAULT_FILE = Path(tmp) / "vault.json"
        VAULT_FILE.write_text(json.dumps({"k_auth_hex": k_auth.hex(), "k_mac_hex": "00" * 32, "salt_hex": "00" * 16,
                                          "nonce_hex": "", "ciphertext_hex": "", "tag_hex": ""}))
        STATE = State()
        check_locked = lambda: {"locked": True, "clamshell_closed": False, "active_displays": 1}  # noqa: E731
        aes_gcm_open = lambda *a: "pw"  # noqa: E731
        run_injector = lambda pw: (injected.append(pw), (0, "OK", ""))[1]  # noqa: E731
        srv = UnlockServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{srv.server_address[1]}"

        def call(method: str, path: str, body=None) -> Tuple[int, dict]:
            data = json.dumps(body).encode() if body is not None else None
            req = urllib.request.Request(base + path, data=data, method=method,
                                         headers={"Content-Type": "application/json"})
            try:
                with urllib.request.urlopen(req, timeout=5) as r:
                    return r.status, json.loads(r.read())
            except urllib.error.HTTPError as e:
                return e.code, json.loads(e.read())

        def unlock(valid: bool) -> int:
            nonce = call("POST", "/challenge", {})[1]["nonce"]
            nb = bytes.fromhex(nonce)
            masked = bytes(a ^ b for a, b in zip(k_dev, hashlib.sha256(k_auth + nb).digest()))
            key = k_auth if valid else secrets.token_bytes(32)
            mac = hmac.new(key, b"UNLOCK" + nb + masked, hashlib.sha256).hexdigest()
            return call("POST", "/unlock", {"nonce": nonce, "masked_share": masked.hex(), "mac": mac})[0]

        try:
            # A client that connects and sends nothing must not block other requests.
            stall = socket.create_connection(srv.server_address)
            code, health = call("GET", "/health")
            assert code == 200 and health == {"ok": True}, ("health must not reveal state", code, health)
            nonce = call("POST", "/challenge", {})[1]["nonce"]
            mac = hmac.new(k_auth, b"STATUS" + bytes.fromhex(nonce), hashlib.sha256).hexdigest()
            code, st = call("POST", "/status", {"nonce": nonce, "mac": mac})
            assert code == 200 and st["state"]["locked"] is True, (code, st)
            assert call("POST", "/status", {"nonce": nonce, "mac": mac})[0] == 401, "nonce must be single-use"
            assert call("POST", "/status", {"nonce": nonce.upper(), "mac": mac})[0] == 401, "re-cased replay"
            # Flooding /challenge must not invalidate a nonce the owner already holds.
            held = call("POST", "/challenge", {})[1]["nonce"]
            for _ in range(200):
                call("POST", "/challenge", {})
            mac = hmac.new(k_auth, b"STATUS" + bytes.fromhex(held), hashlib.sha256).hexdigest()
            assert call("POST", "/status", {"nonce": held, "mac": mac})[0] == 200, "challenge flood evicted a nonce"
            forged = held[:16] + "00" * 8
            assert call("POST", "/status", {"nonce": forged, "mac": mac})[0] == 401, "nonce tag must be checked"
            for _ in range(5):
                assert unlock(False) == 403, "bad MAC must be rejected"
            assert not injected, "bad MAC must never reach the injector"
            for i in range(MAX_UNLOCKS_PER_WINDOW):
                assert unlock(True) == 200, f"bad MACs must not use up the unlock budget (attempt {i + 1})"
            assert unlock(True) == 429, "authenticated unlocks are still rate-limited"
            assert call("POST", "/unlock", {"nonce": "zz", "mac": ""})[0] == 401
            stall.close()
        finally:
            srv.shutdown()
            srv.server_close()
            VAULT_FILE, STATE, check_locked, aes_gcm_open, run_injector = saved
    print("PROTOCOL_SELF_TEST_PASSED: MAC before rate limit, trimmed /health, authenticated /status, "
          "single-use stateless nonces survive a challenge flood, threaded server survives a stalled client")


def self_test() -> None:
    protocol_self_test()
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
    ap.add_argument("--self-test", action="store_true", help="Protocol test plus helper round-trip (macOS)")
    ap.add_argument("--self-test-protocol", action="store_true", help="HTTP protocol test with stubbed helpers (any OS)")
    args = ap.parse_args()

    if args.self_test_protocol:
        protocol_self_test()
        return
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
        with UnlockServer(("127.0.0.1", args.port), Handler) as httpd:
            print(f"[MacSovereignUnlock] Listening on 127.0.0.1:{args.port} (expose privately via `tailscale serve --https=8445 http://127.0.0.1:{args.port}`)")
            httpd.serve_forever()
        return
    ap.print_help()


if __name__ == "__main__":
    main()
