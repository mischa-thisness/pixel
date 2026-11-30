#!/usr/bin/env bash
# One-time bootstrap to enable automatic background updates for Pixel.app on macOS.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
AGENTS_DIR="${HOME}/Library/LaunchAgents"
STATE_DIR="${HOME}/.local/state/pixel-updater"
TARGET_PLIST="${AGENTS_DIR}/us.thisness.pixel-updater.plist"
APP_PLIST="${AGENTS_DIR}/us.thisness.pixelapp.plist"

mkdir -p "$AGENTS_DIR" "$STATE_DIR"
chmod +x "${REPO_DIR}/macos/update.sh" "${REPO_DIR}/macos/PixelApp/build.sh" "${REPO_DIR}/macos/raycast/pixel-hud.sh"

# Ensure Pixel.app LaunchAgent exists and includes AbandonProcessGroup
if [[ ! -f "$APP_PLIST" ]] || ! grep -q "AbandonProcessGroup" "$APP_PLIST" 2>/dev/null; then
  cp "${REPO_DIR}/macos/launchagents/us.thisness.pixelapp.plist" "$APP_PLIST"
fi

# Render and install us.thisness.pixel-updater.plist with resolved paths
sed \
  -e "s|__REPO_DIR__|${REPO_DIR}|g" \
  -e "s|__HOME__|${HOME}|g" \
  "${REPO_DIR}/macos/launchagents/us.thisness.pixel-updater.plist" > "$TARGET_PLIST"

echo "==> Installing LaunchAgent ${TARGET_PLIST} (5-minute poll)..."
launchctl bootout "gui/$(id -u)" "$TARGET_PLIST" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$TARGET_PLIST"

echo "==> Running initial update & deploy..."
"${REPO_DIR}/macos/update.sh" --force

echo "==> Done! Verify status:"
"${HOME}/.local/bin/pixel" status || true
