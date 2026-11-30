#!/data/data/com.termux/files/usr/bin/bash
# One-time Termux bootstrap on Android to enable automatic updates from mischa-thisness/pixel.
set -euo pipefail

REPO_SLUG="mischa-thisness/pixel"
REPO_DIR="${PIXEL_REPO_DIR:-${HOME}/pixel}"
DEPLOY_KEY="${HOME}/.ssh/id_ed25519_pixel_ro"
INTERVAL_MIN="${1:-10}"

echo "==> 1. Ensuring git, openssh, and cronie are installed..."
pkg update -y >/dev/null 2>&1 || true
pkg install -y git openssh cronie python >/dev/null

mkdir -p "${HOME}/.ssh"
chmod 700 "${HOME}/.ssh"

# Prefer read-only SSH deploy key for least-privilege private repo pulls
if [[ ! -f "$DEPLOY_KEY" ]]; then
  echo "==> 2. Generating dedicated read-only GitHub deploy key (${DEPLOY_KEY})..."
  ssh-keygen -t ed25519 -N "" -C "pixel-readonly-updater" -f "$DEPLOY_KEY" >/dev/null
  chmod 600 "$DEPLOY_KEY"
fi

export GIT_SSH_COMMAND="ssh -i ${DEPLOY_KEY} -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=8"

if ! git ls-remote "git@github.com:${REPO_SLUG}.git" refs/heads/main >/dev/null 2>&1; then
  echo ""
  echo "Add this READ-ONLY deploy key to https://github.com/${REPO_SLUG}/settings/keys"
  echo "(Do NOT check 'Allow write access'):"
  echo ""
  cat "${DEPLOY_KEY}.pub"
  echo ""
  echo "Then re-run this script to complete setup."
  exit 2
fi

if [[ ! -d "${REPO_DIR}/.git" ]]; then
  echo "==> 3. Cloning ${REPO_SLUG} to ${REPO_DIR}..."
  git clone --branch main "git@github.com:${REPO_SLUG}.git" "$REPO_DIR"
else
  echo "==> 3. Using existing repo at ${REPO_DIR}"
fi

chmod +x "${REPO_DIR}/android/termux/update.sh" "${REPO_DIR}/android/termux/install-autoupdate.sh"

echo "==> 4. Installing Termux crontab (every ${INTERVAL_MIN} min)..."
CRON_LINE="*/${INTERVAL_MIN} * * * * ${REPO_DIR}/android/termux/update.sh >/dev/null 2>&1"
EXISTING="$(crontab -l 2>/dev/null | grep -v 'android/termux/update.sh' || true)"
{
  [[ -n "$EXISTING" ]] && printf '%s\n' "$EXISTING"
  printf '%s\n' "$CRON_LINE"
} | crontab -

if ! pgrep -x crond >/dev/null 2>&1; then
  crond
fi

echo "==> 5. Running initial sync..."
"${REPO_DIR}/android/termux/update.sh" --force

echo "==> Done! Your device will now auto-update every ${INTERVAL_MIN} min (and via 'mesh update all')."
