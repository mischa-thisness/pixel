#!/usr/bin/env bash
# Activates Karabiner-DriverKit-VirtualHIDDevice v8.8.0 and installs root LaunchDaemons
# for both Karabiner-VirtualHIDDevice-Daemon and MacSovereignUnlock (127.0.0.1:18443).
#
# Everything the root daemon executes is copied into a root-owned directory first:
#   /Library/Application Support/SovereignUnlock/unlock_daemon.py   (root:wheel 0644)
#   /Library/Application Support/SovereignUnlock/bin/*               (root:wheel 0755, built here from source)
#   /var/db/sovereign-unlock/vault.json                              (root:wheel 0600)
# The LaunchDaemon never points into this (user-writable, auto-updated) checkout, so pulling new
# code does not change what runs as root: re-run this script to deploy an update on purpose.
# Undo with ./uninstall_daemon.sh.
set -euo pipefail

echo "==> Step 1: Activate Karabiner-DriverKit-VirtualHIDDevice extension..."
echo "    (If macOS prompts, approve in System Settings -> Login Items & Extensions -> Driver Extensions)"
sudo /Applications/.Karabiner-VirtualHIDDevice-Manager.app/Contents/MacOS/Karabiner-VirtualHIDDevice-Manager activate || true

echo "==> Step 2: Install Karabiner-VirtualHIDDevice-Daemon root LaunchDaemon..."
sudo tee /Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist >/dev/null <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>org.pqrs.Karabiner-VirtualHIDDevice-Daemon</string>
  <key>ProgramArguments</key>
  <array>
    <string>/Library/Application Support/org.pqrs/Karabiner-DriverKit-VirtualHIDDevice/Applications/Karabiner-VirtualHIDDevice-Daemon.app/Contents/MacOS/Karabiner-VirtualHIDDevice-Daemon</string>
  </array>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
</dict>
</plist>
PLIST
sudo chown root:wheel /Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist
sudo chmod 644 /Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist
sudo launchctl bootout system /Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist 2>/dev/null || true
sudo launchctl bootstrap system /Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist

echo "==> Step 3: Build the helpers and install them root-owned under /Library..."
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
INSTALL_DIR="/Library/Application Support/SovereignUnlock"
VAULT_DIR="/var/db/sovereign-unlock"
TARGET_USER="${SUDO_USER:-$USER}"
CONSOLE_UID="$(id -u "$TARGET_USER")"
TARGET_HOME="$(dscl . -read "/Users/${TARGET_USER}" NFSHomeDirectory 2>/dev/null | awk '{print $2}')"
TARGET_HOME="${TARGET_HOME:-$HOME}"

BUILD_DIR="$(mktemp -d)"
trap 'rm -rf "$BUILD_DIR"' EXIT
xcrun swiftc -O "${SCRIPT_DIR}/crypto_gcm.swift" -o "${BUILD_DIR}/crypto_gcm"
xcrun swiftc -O "${SCRIPT_DIR}/lock_state_probe.swift" -o "${BUILD_DIR}/lock_state_probe"
xcrun clang++ -std=c++20 -O2 -framework IOKit -framework CoreFoundation \
  "${SCRIPT_DIR}/vhid_injector.cpp" -o "${BUILD_DIR}/vhid_injector"
# Ad-hoc signature by default; set SOVEREIGN_CODESIGN_IDENTITY to sign with a Developer ID.
for helper in crypto_gcm lock_state_probe vhid_injector; do
  codesign --force --options runtime --sign "${SOVEREIGN_CODESIGN_IDENTITY:--}" "${BUILD_DIR}/${helper}"
done

sudo install -d -o root -g wheel -m 755 "$INSTALL_DIR" "${INSTALL_DIR}/bin"
sudo install -o root -g wheel -m 644 "${SCRIPT_DIR}/unlock_daemon.py" "${INSTALL_DIR}/unlock_daemon.py"
for helper in crypto_gcm lock_state_probe vhid_injector; do
  sudo install -o root -g wheel -m 755 "${BUILD_DIR}/${helper}" "${INSTALL_DIR}/bin/${helper}"
done
sudo install -d -o root -g wheel -m 700 "$VAULT_DIR"

# Earlier versions kept the vault in the user's home, where same-user code could read it.
OLD_VAULT="${TARGET_HOME}/.config/sovereign-unlock/vault.json"
if [[ -f "$OLD_VAULT" ]] && ! sudo test -e "${VAULT_DIR}/vault.json"; then
  sudo install -o root -g wheel -m 600 "$OLD_VAULT" "${VAULT_DIR}/vault.json"
  sudo rm -f "$OLD_VAULT"
  echo "    Moved the existing vault from ${OLD_VAULT} to ${VAULT_DIR}/vault.json (root-only)."
fi

echo "==> Step 4: Install MacSovereignUnlock split-key root LaunchDaemon (127.0.0.1:18443)..."
sudo tee /Library/LaunchDaemons/us.thisness.sovereign-unlock.plist >/dev/null <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>us.thisness.sovereign-unlock</string>
  <key>EnvironmentVariables</key>
  <dict>
    <key>SOVEREIGN_UNLOCK_DIR</key>
    <string>${VAULT_DIR}</string>
    <key>SOVEREIGN_UNLOCK_BASE_DIR</key>
    <string>${INSTALL_DIR}</string>
    <key>SOVEREIGN_CONSOLE_UID</key>
    <string>${CONSOLE_UID}</string>
    <key>SOVEREIGN_UNLOCK_ALLOW_ANY_LAYOUT</key>
    <string>${SOVEREIGN_UNLOCK_ALLOW_ANY_LAYOUT:-0}</string>
  </dict>
  <key>ProgramArguments</key>
  <array>
    <string>/usr/bin/python3</string>
    <string>-I</string>
    <string>${INSTALL_DIR}/unlock_daemon.py</string>
    <string>--serve</string>
    <string>--port</string>
    <string>18443</string>
  </array>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <true/>
  <key>StandardOutPath</key>
  <string>/var/log/sovereign-unlock.log</string>
  <key>StandardErrorPath</key>
  <string>/var/log/sovereign-unlock.err.log</string>
</dict>
</plist>
PLIST
sudo chown root:wheel /Library/LaunchDaemons/us.thisness.sovereign-unlock.plist
sudo chmod 644 /Library/LaunchDaemons/us.thisness.sovereign-unlock.plist
sudo launchctl bootout system /Library/LaunchDaemons/us.thisness.sovereign-unlock.plist 2>/dev/null || true
sudo launchctl bootstrap system /Library/LaunchDaemons/us.thisness.sovereign-unlock.plist

echo ""
echo "==> Done! Next 2 steps:"
echo "  1) Provision your 2-of-2 split-key vault interactively as root (never touches shell history):"
echo "       sudo /usr/bin/python3 -I \"${INSTALL_DIR}/unlock_daemon.py\" --provision"
echo "     (skip this if an existing vault was moved above)"
echo "  2) Once Tailscale is signed in, expose privately inside your Tailnet ONLY (Android-trusted Let's Encrypt HTTPS):"
echo "       /Applications/Tailscale.app/Contents/MacOS/Tailscale serve --bg --https=8445 http://127.0.0.1:18443"
echo "     (NEVER use 'tailscale funnel' — keep strictly private to your Tailnet!)"
echo "     Port 8445 on purpose: 8443 is the Pixel Peer Mesh and 8444 BookCast on the same Mac. If an older"
echo "     version of this script told you to serve the unlock daemon on 8443, move it:"
echo "       /Applications/Tailscale.app/Contents/MacOS/Tailscale serve status"
echo "       /Applications/Tailscale.app/Contents/MacOS/Tailscale serve --https=8443 off   # only if 8443 maps to 127.0.0.1:18443"
echo "     then point the watch app's macBaseUrl at :8445 and re-sideload it."
echo "  To deploy a newer unlock_daemon.py or helpers later, re-run this script. To remove: ./uninstall_daemon.sh"
