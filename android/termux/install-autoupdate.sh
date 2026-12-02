#!/data/data/com.termux/files/usr/bin/bash
# One-time Termux bootstrap on Android to enable updates from mischa-thisness/pixel.
#
# Usage: install-autoupdate.sh [--periodic[=HOURS]]
#   (default)            On-demand updates only: `mesh update`, the "10 Update All Devices" widget
#                        or Termux:Tasker update-mesh.sh. Nothing polls in the background.
#   --periodic[=HOURS]   Also check every HOURS (default 6) through Android's JobScheduler
#                        (termux-job-scheduler, needs the Termux:API app). The job only runs on an
#                        unmetered network while charging, so it respects Doze and needs no wake lock.
# Re-running this script removes the 10-minute cron poll that earlier versions installed.
set -euo pipefail

REPO_SLUG="mischa-thisness/pixel"
REPO_DIR="${PIXEL_REPO_DIR:-${HOME}/pixel}"
DEPLOY_KEY="${HOME}/.ssh/id_ed25519_pixel_ro"
JOB_ID=4317
PERIODIC_HOURS=0

for arg in "$@"; do
  case "$arg" in
    --periodic) PERIODIC_HOURS=6 ;;
    --periodic=*) PERIODIC_HOURS="${arg#--periodic=}" ;;
    ''|*[!0-9]*)
      echo "Unknown argument: $arg (usage: install-autoupdate.sh [--periodic[=HOURS]])" >&2
      exit 64 ;;
    *)
      echo "Note: the cron poll interval argument ($arg) is no longer used; updates are on demand." >&2
      echo "      Use --periodic[=HOURS] for a Doze-friendly background check." >&2 ;;
  esac
done
if [[ ! "$PERIODIC_HOURS" =~ ^[0-9]+$ ]]; then
  echo "--periodic expects a whole number of hours, got: ${PERIODIC_HOURS}" >&2
  exit 64
fi

echo "==> 1. Ensuring git, openssh, and python are installed..."
pkg update -y >/dev/null 2>&1 || true
pkg install -y git openssh python >/dev/null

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

echo "==> 4. Configuring update checks..."
# Remove the every-10-minutes cron poll installed by earlier versions of this script.
if command -v crontab >/dev/null 2>&1; then
  CURRENT_CRON="$(crontab -l 2>/dev/null || true)"
  if [[ "$CURRENT_CRON" == *android/termux/update.sh* ]]; then
    REST_CRON="$(printf '%s\n' "$CURRENT_CRON" | grep -v 'android/termux/update.sh' || true)"
    if [[ -n "$REST_CRON" ]]; then
      printf '%s\n' "$REST_CRON" | crontab -
    else
      crontab -r 2>/dev/null || true
    fi
    echo "    Removed the legacy cron poll."
  fi
fi

if [[ "$PERIODIC_HOURS" -gt 0 ]]; then
  if ! command -v termux-job-scheduler >/dev/null 2>&1; then
    pkg install -y termux-api >/dev/null 2>&1 || true
  fi
  if ! command -v termux-job-scheduler >/dev/null 2>&1; then
    echo "termux-job-scheduler is missing: install the Termux:API app and 'pkg install termux-api'," >&2
    echo "or re-run without --periodic for on-demand updates only." >&2
    exit 3
  fi
  termux-job-scheduler --job-id "$JOB_ID" \
    --script "${REPO_DIR}/android/termux/update.sh" \
    --period-ms $((PERIODIC_HOURS * 3600000)) \
    --network unmetered --charging true --persisted true
  echo "    Scheduled a check every ${PERIODIC_HOURS} h (unmetered network, while charging)."
else
  if command -v termux-job-scheduler >/dev/null 2>&1; then
    termux-job-scheduler --cancel --job-id "$JOB_ID" >/dev/null 2>&1 || true
  fi
  echo "    On-demand only: run 'mesh update' (or the Update widget / Tasker task) to update."
fi

echo "==> 5. Running initial sync..."
"${REPO_DIR}/android/termux/update.sh" --force

if [[ "$PERIODIC_HOURS" -gt 0 ]]; then
  echo "==> Done! Update with 'mesh update all'; a background check also runs every ${PERIODIC_HOURS} h while charging."
else
  echo "==> Done! Update on demand with 'mesh update all' (re-run with --periodic for background checks)."
fi
