#!/usr/bin/env bash
# Activates Karabiner-DriverKit-VirtualHIDDevice v8.8.0 and installs root LaunchDaemons
# for both Karabiner-VirtualHIDDevice-Daemon and MacSovereignUnlock (127.0.0.1:18443).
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

echo "==> Step 3: Install MacSovereignUnlock split-key root LaunchDaemon (127.0.0.1:18443)..."
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
TARGET_USER="${SUDO_USER:-$USER}"
TARGET_HOME="$(eval echo "~${TARGET_USER}")"
CONSOLE_UID="$(id -u "$TARGET_USER")"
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
    <string>${TARGET_HOME}/.config/sovereign-unlock</string>
    <key>SOVEREIGN_UNLOCK_BASE_DIR</key>
    <string>${SCRIPT_DIR}</string>
    <key>SOVEREIGN_CONSOLE_UID</key>
    <string>${CONSOLE_UID}</string>
  </dict>
  <key>ProgramArguments</key>
  <array>
    <string>/usr/bin/python3</string>
    <string>${SCRIPT_DIR}/unlock_daemon.py</string>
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
echo "  1) Provision your 2-of-2 split-key vault interactively (never touches shell history):"
echo "       python3 ~/pixel-10-pro-setup/sovereign-unlock/unlock_daemon.py --provision"
echo "  2) Once Tailscale is signed in, expose privately inside your Tailnet ONLY (Android-trusted Let's Encrypt HTTPS):"
echo "       /Applications/Tailscale.app/Contents/MacOS/Tailscale serve --bg --https=8443 http://127.0.0.1:18443"
echo "     (NEVER use 'tailscale funnel' — keep strictly private to your Tailnet!)"
