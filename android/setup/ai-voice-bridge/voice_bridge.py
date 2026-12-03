#!/usr/bin/env python3
"""
Sovereign AI Voice Call Bridge Starter Kit (Google Voice / Telnyx Verified Caller ID <-> Gemini Live API)
Includes:
  1. Mode A (Recommended Production): Telnyx Call Control + L16 16kHz Media Streaming (Verified Caller ID for your Google Voice OR carrier number; $0.03 verify, zero GV ban risk).
  2. Mode B (Zero-Cost Local Manual-Dial Lab on M3 Pro): Full-duplex zero-echo bridge between a manually dialed `voice.google.com` Chrome tab and Gemini Live API using:
       - Uplink (AI -> Call Mic):   BlackHole 2ch (selected as Chrome voice.google.com Microphone)
       - Downlink (Call -> AI):     audiotee --include-processes <Chrome_AudioService_PID> --sample-rate 16000
     NOTE: NEVER drive consumer voice.google.com via Playwright/automated dialing (violates Google Voice AUP).
     COMPLIANCE (FCC-24-17 TCPA + CA Penal Code 632/632.7 & AB 2905 / SB 1001 / SB 243):
     Always open every call with clear AI assistant & transcription disclosure!
"""
import argparse
import os
import shutil
import subprocess
import sys


def find_chrome_audio_pid() -> str:
    out = subprocess.check_output(
        ["/usr/bin/pgrep", "-f", "utility-sub-type=audio.mojom.AudioService"],
        text=True,
    ).strip()
    pids = [ln.strip() for ln in out.splitlines() if ln.strip()]
    if not pids:
        raise RuntimeError("No Chrome audio.mojom.AudioService utility process found. Open https://voice.google.com in Chrome first.")
    return pids[0]


def check_local_readiness() -> bool:
    """Print the readiness report. Returns False when a required component is missing."""
    print("=== macOS M3 Pro AI Voice Bridge Readiness Check ===")
    ready = True
    found = {}
    for name, path in [
        ("SwitchAudioSource", shutil.which("SwitchAudioSource") or "/opt/homebrew/bin/SwitchAudioSource"),
        ("audiotee", shutil.which("audiotee") or "/opt/homebrew/bin/audiotee"),
        ("sox", shutil.which("sox") or "/opt/homebrew/bin/sox"),
        ("ffmpeg", shutil.which("ffmpeg") or "/opt/homebrew/bin/ffmpeg"),
    ]:
        exists = bool(path and os.path.exists(path))
        found[name] = path if exists else None
        ready = ready and exists
        print(f"  [{'OK' if exists else 'MISSING'}] {name}: {path}")
    # The BlackHole devices are listed through SwitchAudioSource, so they cannot be checked without it.
    devs = None
    if found["SwitchAudioSource"]:
        try:
            devs = subprocess.check_output([found["SwitchAudioSource"], "-a"], text=True, timeout=10)
        except (OSError, subprocess.SubprocessError) as e:
            print(f"  [MISSING] Cannot list CoreAudio devices with SwitchAudioSource: {e}")
            ready = False
    else:
        print("  [MISSING] CoreAudio BlackHole 2ch not checked (needs SwitchAudioSource: brew install switchaudio-osx)")
        ready = False
    if devs is not None:
        has_bh2 = "BlackHole 2ch" in devs
        has_bh16 = "BlackHole 16ch" in devs
        ready = ready and has_bh2
        print(f"  [{'OK' if has_bh2 else 'MISSING'}] CoreAudio BlackHole 2ch (Uplink AI -> voice.google.com Mic)")
        print(f"  [{'OK' if has_bh16 else 'OPTIONAL'}] CoreAudio BlackHole 16ch (Alternative zero-TCC speaker tap)")
    try:
        pid = find_chrome_audio_pid()
        print(f"  [OK] Chrome audio.mojom.AudioService PID: {pid}")
    except Exception as e:
        print(f"  [INFO] {e}")
    print("\nRecommended Production Path (Zero Google Voice Ban Risk):")
    print("  1. Verify your Google Voice & T-Mobile numbers at Telnyx Mission Control -> Verified Numbers ($0.03 one-time).")
    print("  2. Stream raw L16 16kHz PCM directly to Gemini Live API (`gemini-2.5-flash-native-audio-preview-12-2025`) or LiveKit SIP.")
    caller_name = os.environ.get("VOICE_CALLER_NAME", "the user")
    print(f"  3. Mandatory CA/FCC disclosure prompt: 'Hi, I am an AI assistant calling on behalf of {caller_name}, and this call may be transcribed—is it okay if we continue?'")
    return ready


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true",
                    help="Verify local macOS virtual audio + Chrome AudioService readiness and exit 1 when a required "
                         "component is missing (without --check the same report is printed and the exit code is 0)")
    args = ap.parse_args()
    ok = check_local_readiness()
    sys.exit(0 if ok or not args.check else 1)
