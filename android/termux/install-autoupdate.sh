#!/data/data/com.termux/files/usr/bin/bash
# One-time Termux bootstrap on Android to enable updates from mischa-thisness/pixel.
# The repository is public: it is cloned and updated over HTTPS, no GitHub key is needed.
#
# Usage: install-autoupdate.sh [--periodic[=HOURS]]
#   (default)            On-demand updates only: `mesh update`, the "10 Update All Devices" widget
#                        or Termux:Tasker update-mesh.sh. Nothing polls in the background.
#   --periodic[=HOURS]   Also check every HOURS (default 6) through Android's JobScheduler
#                        (termux-job-scheduler, needs the Termux:API app). The job only runs on an
#                        unmetered network while charging, so it respects Doze and needs no wake lock.
# Re-running this script removes the 10-minute cron poll that earlier versions installed.
#
# Environment (or ~/.config/pixel-mesh/config.env):
#   PIXEL_REPO_DIR    checkout location (default ~/pixel)
#   PIXEL_REPO_SLUG   GitHub owner/repo to follow, for forks (default mischa-thisness/pixel)
#   PIXEL_REPO_SSH=1  fetch over SSH with a read-only deploy key instead (private forks only). GitHub's
#                     host keys are pinned from android/termux/github_known_hosts; nothing is trusted
#                     on first use. Without it, an existing SSH checkout of a public repo is switched
#                     to HTTPS.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
MESH_ENV="${PIXEL_MESH_ENV:-${HOME}/.config/pixel-mesh/config.env}"

# Value of KEY from the environment, else from config.env (last assignment, quotes stripped).
mesh_env_value() {
  local key="$1" val
  val="${!key:-}"
  if [[ -z "$val" && -f "$MESH_ENV" ]]; then
    val="$(grep -E "^[[:space:]]*(export[[:space:]]+)?${key}=" "$MESH_ENV" 2>/dev/null | tail -n 1 |
      sed -e 's/^[^=]*=//' -e 's/[[:space:]]#.*$//' -e "s/[\"'[:space:]]//g" || true)"
  fi
  printf '%s' "$val"
}

REPO_SLUG="$(mesh_env_value PIXEL_REPO_SLUG)"
REPO_SLUG="${REPO_SLUG:-mischa-thisness/pixel}"
if [[ ! "$REPO_SLUG" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ || "$REPO_SLUG" == *..* ]]; then
  echo "PIXEL_REPO_SLUG must look like owner/repo, got: ${REPO_SLUG}" >&2
  exit 64
fi
REPO_DIR="${PIXEL_REPO_DIR:-${HOME}/pixel}"
HTTPS_URL="https://github.com/${REPO_SLUG}.git"
SSH_URL="git@github.com:${REPO_SLUG}.git"
USE_SSH=0
case "$(mesh_env_value PIXEL_REPO_SSH)" in 1|true|TRUE|yes|on) USE_SSH=1 ;; esac
DEPLOY_KEY="${HOME}/.ssh/id_ed25519_pixel_ro"
KNOWN_HOSTS="${SCRIPT_DIR}/github_known_hosts"
# Never stop at a username/password prompt (a private repo over HTTPS fails instead).
export GIT_TERMINAL_PROMPT=0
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

if [[ "$USE_SSH" -eq 1 ]]; then
  if [[ ! -f "$KNOWN_HOSTS" ]]; then
    echo "PIXEL_REPO_SSH=1 needs ${KNOWN_HOSTS} (GitHub's pinned host keys): run this script from a clone." >&2
    exit 2
  fi
  mkdir -p "${HOME}/.ssh"
  chmod 700 "${HOME}/.ssh"
  if [[ ! -f "$DEPLOY_KEY" ]]; then
    echo "==> 2. Generating dedicated read-only GitHub deploy key (${DEPLOY_KEY})..."
    ssh-keygen -t ed25519 -N "" -C "pixel-readonly-updater" -f "$DEPLOY_KEY" >/dev/null
    chmod 600 "$DEPLOY_KEY"
  fi
  # Strict checking against GitHub's published keys: the first fetch is authenticated too.
  export GIT_SSH_COMMAND="ssh -i '${DEPLOY_KEY}' -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes -o UserKnownHostsFile='${KNOWN_HOSTS}' -o ConnectTimeout=8"
  if ! git ls-remote "$SSH_URL" refs/heads/main >/dev/null 2>&1; then
    echo ""
    echo "PIXEL_REPO_SSH=1: add this READ-ONLY deploy key to https://github.com/${REPO_SLUG}/settings/keys"
    echo "(Do NOT check 'Allow write access'; only repository admins can add it):"
    echo ""
    cat "${DEPLOY_KEY}.pub"
    echo ""
    echo "Then re-run this script. For a public repository, unset PIXEL_REPO_SSH and use HTTPS instead."
    exit 2
  fi
  REPO_URL="$SSH_URL"
else
  echo "==> 2. Using ${HTTPS_URL} (set PIXEL_REPO_SSH=1 for a private fork over SSH)"
  REPO_URL="$HTTPS_URL"
fi

if [[ ! -d "${REPO_DIR}/.git" ]]; then
  echo "==> 3. Cloning ${REPO_SLUG} to ${REPO_DIR}..."
  git clone --branch main "$REPO_URL" "$REPO_DIR"
else
  echo "==> 3. Using existing repo at ${REPO_DIR}"
  ORIGIN_URL="$(git -C "$REPO_DIR" remote get-url origin 2>/dev/null || true)"
  if [[ "$USE_SSH" -eq 0 && "$ORIGIN_URL" =~ ^(git@github\.com:|ssh://git@github\.com/) ]]; then
    # Checkouts made by earlier versions fetch over SSH with a deploy key; the public repo needs none.
    if git ls-remote "$HTTPS_URL" HEAD >/dev/null 2>&1; then
      git -C "$REPO_DIR" remote set-url origin "$HTTPS_URL"
      echo "    Switched origin from SSH to ${HTTPS_URL}."
      if [[ -f "$DEPLOY_KEY" ]]; then
        echo "    The deploy key is no longer used: remove it from https://github.com/${REPO_SLUG}/settings/keys"
        echo "    and delete ${DEPLOY_KEY} and ${DEPLOY_KEY}.pub."
      fi
    else
      echo "    ${HTTPS_URL} is not reachable; keeping origin ${ORIGIN_URL} (set PIXEL_REPO_SSH=1 to silence this)."
    fi
  fi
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
