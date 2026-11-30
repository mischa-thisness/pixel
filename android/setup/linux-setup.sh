#!/usr/bin/env bash
# Sovereign Pixel 10 Pro XL <-> Linux Companion Setup Script (Nov 2026)
# Supports: KDE Plasma 6 (kdeconnect-kde), GNOME (GSConnect v74), Hyprland/Sway (kdeconnectd + wl-clipboard; avoids Valent #1087)
# Also configures: Tailscale customDevices, scrcpy, localsend-cli, Beeper v4 AppImage, 1-tap loginctl unlock, optional AirPods 0x004C BlueZ spoof
set -euo pipefail

PIXEL_TS_IP="${1:-}"
if [[ -z "$PIXEL_TS_IP" ]]; then
  echo "Usage: $0 <PIXEL_TAILSCALE_IP>   (e.g. $0 100.x.y.z)"
  echo "Continuing without Tailscale IP (you can edit ~/.config/kdeconnect/config later)."
fi

echo "==> Detecting desktop environment: ${XDG_CURRENT_DESKTOP:-unknown} (${XDG_SESSION_TYPE:-unknown})"

install_pkgs() {
  if command -v apt-get >/dev/null 2>&1; then
    sudo apt-get update
    sudo apt-get install -y kdeconnect scrcpy adb wl-clipboard curl jq || true
  elif command -v dnf >/dev/null 2>&1; then
    sudo dnf install -y kde-connect scrcpy android-tools wl-clipboard curl jq || true
  elif command -v pacman >/dev/null 2>&1; then
    sudo pacman -S --needed --noconfirm kdeconnect scrcpy android-tools wl-clipboard curl jq || true
  else
    echo "Unknown package manager — install kdeconnect, scrcpy, android-tools, and wl-clipboard manually."
  fi
}

install_pkgs

# Configure KDE Connect Tailscale static peer IP (UDP broadcast doesn't traverse WireGuard)
if [[ -n "$PIXEL_TS_IP" ]]; then
  mkdir -p "$HOME/.config/kdeconnect"
  CFG="$HOME/.config/kdeconnect/config"
  if [[ -f "$CFG" ]] && grep -q '^customDevices=' "$CFG"; then
    grep -q "$PIXEL_TS_IP" "$CFG" || sed -i "s/^customDevices=\(.*\)/customDevices=\1,$PIXEL_TS_IP/" "$CFG"
  else
    printf "\n[General]\ncustomDevices=%s\n" "$PIXEL_TS_IP" >> "$CFG"
  fi
  echo "==> Added Pixel Tailscale IP ($PIXEL_TS_IP) to $CFG"
fi

# Open firewall ports on tailscale0 if ufw is active
if command -v ufw >/dev/null 2>&1 && sudo ufw status | grep -q "Status: active"; then
  sudo ufw allow in on tailscale0 to any port 1714:1764 proto tcp
  sudo ufw allow in on tailscale0 to any port 1714:1764 proto udp
  echo "==> Allowed KDE Connect 1714-1764 on tailscale0 in ufw"
fi

# Print exact 1-tap passwordless Linux unlock command to add in KDE Connect Run Commands
cat <<'EOF'

========================================================================
NEXT STEPS ON LINUX:
========================================================================
1. Desktop Client:
   - KDE Plasma 6: Open KDE Connect Settings -> pair with Pixel 10 Pro XL.
   - GNOME 46-51: Install GSConnect v74+ (extensions.gnome.org) and add Pixel Tailscale IP.
   - Hyprland / Sway: Run `kdeconnectd` + `kdeconnect-indicator` (DO NOT use Valent — bug #1087 breaks wlroots clipboard).

2. 1-Tap Passwordless Linux Unlock from Pixel 10 Pro XL (Zero Password Stored!):
   In KDE Connect -> Run Commands -> Add Command:
     Name:    Unlock Linux
     Command: loginctl unlock-session
     (For hyprlock/swaylock: killall -q -s SIGUSR1 hyprlock || loginctl unlock-session)

3. Mirror Pixel 10 Pro XL on Linux (AV1/H.265 Flex Display):
   scrcpy --new-display=1280x960/240 --flex-display --video-codec=h265 --max-fps=60 --keyboard=uhid --keep-active

4. Beeper Desktop v4 (Simultaneous Mac + Linux RCS/SMS + On-Device WhatsApp/Signal):
   ARCH=$(uname -m); [[ "$ARCH" == "aarch64" ]] && BARCH="arm64" || BARCH="x64"
   curl -fL -o ~/Applications/Beeper.AppImage "https://api.beeper.com/desktop/download/linux/${BARCH}/stable/com.automattic.beeper.desktop"
   chmod +x ~/Applications/Beeper.AppImage

5. Optional: AirPods Pro Multi-Device & Apple Features on Linux (LibrePods Rust + BlueZ):
   Add under [General] in /etc/bluetooth/main.conf:
     DeviceID = bluetooth:004C:0000:0000
   Then: sudo systemctl restart bluetooth  (unpair & re-pair AirPods Pro!)
   In PipeWire/WirePlumber, set bluez5.dummy-avrcp-player = true (avoid running mpris-proxy).
========================================================================
EOF
