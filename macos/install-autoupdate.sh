#!/usr/bin/env bash
# One-time bootstrap to enable automatic background updates for Pixel.app on macOS.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
AGENTS_DIR="${HOME}/Library/LaunchAgents"
STATE_DIR="${HOME}/.local/state/pixel-updater"
TARGET_PLIST="${AGENTS_DIR}/us.thisness.pixel-updater.plist"
APP_PLIST="${AGENTS_DIR}/us.thisness.pixelapp.plist"

case "${1:-}" in
  "") ;;
  --uninstall)
    # Pixel.app's Auto-Update toggle does the same: unload the agent and delete its plist.
    launchctl bootout "gui/$(id -u)" "$TARGET_PLIST" 2>/dev/null || true
    rm -f "$TARGET_PLIST"
    echo "==> Removed LaunchAgent ${TARGET_PLIST}."
    exit 0
    ;;
  *)
    echo "usage: $0 [--uninstall]" >&2
    exit 2
    ;;
esac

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

# Unload an earlier copy and run the forced first deploy before loading the agent: its RunAtLoad run would
# otherwise race this one for the update lock.
launchctl bootout "gui/$(id -u)" "$TARGET_PLIST" 2>/dev/null || true

echo "==> Running initial update & deploy..."
UPDATE_RC=0
"${REPO_DIR}/macos/update.sh" --force || UPDATE_RC=$?

echo "==> Installing LaunchAgent ${TARGET_PLIST} (5-minute poll)..."
launchctl bootstrap "gui/$(id -u)" "$TARGET_PLIST"

if [[ "$UPDATE_RC" -ne 0 ]]; then
  echo "!! The initial update failed (exit ${UPDATE_RC}); see ${STATE_DIR}/update.log. The LaunchAgent retries every 5 minutes." >&2
  exit "$UPDATE_RC"
fi

echo "==> Done! Verify status:"
"${HOME}/.local/bin/pixel" status || true
