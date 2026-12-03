#!/usr/bin/env bash
# Removes the MacSovereignUnlock root LaunchDaemon and its root-owned files installed by
# install_daemon.sh. The vault (the encrypted Mac password and K_mac) is kept unless
# --purge-vault is given; the Karabiner daemon is kept unless --remove-karabiner-daemon is given.
#
#   ./uninstall_daemon.sh [--purge-vault] [--remove-karabiner-daemon]
#
# Also remove the `tailscale serve` mapping you created for the unlock port, and delete the
# provisioned keys from the phone/watch.
set -euo pipefail

PURGE_VAULT=0
REMOVE_KARABINER=0
for arg in "$@"; do
  case "$arg" in
    --purge-vault) PURGE_VAULT=1 ;;
    --remove-karabiner-daemon) REMOVE_KARABINER=1 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done

INSTALL_DIR="/Library/Application Support/SovereignUnlock"
VAULT_DIR="/var/db/sovereign-unlock"
PLIST="/Library/LaunchDaemons/us.thisness.sovereign-unlock.plist"

echo "==> Stopping and removing the MacSovereignUnlock LaunchDaemon..."
sudo launchctl bootout system "$PLIST" 2>/dev/null || true
sudo rm -f "$PLIST"
sudo rm -rf "$INSTALL_DIR"
sudo rm -f /var/log/sovereign-unlock.log /var/log/sovereign-unlock.err.log

if [[ "$PURGE_VAULT" == 1 ]]; then
  echo "==> Deleting the vault in ${VAULT_DIR}..."
  sudo rm -rf "$VAULT_DIR"
else
  echo "==> Kept the vault in ${VAULT_DIR} (root-only). Re-run with --purge-vault to delete it."
fi

if [[ "$REMOVE_KARABINER" == 1 ]]; then
  KPLIST="/Library/LaunchDaemons/org.pqrs.Karabiner-VirtualHIDDevice-Daemon.plist"
  echo "==> Removing the Karabiner-VirtualHIDDevice-Daemon LaunchDaemon (the driver extension stays installed)..."
  sudo launchctl bootout system "$KPLIST" 2>/dev/null || true
  sudo rm -f "$KPLIST"
fi

echo "==> Done. Remove the Tailscale mapping too, e.g.:"
echo "       /Applications/Tailscale.app/Contents/MacOS/Tailscale serve --https=<unlock port> off"
