#!/data/data/com.termux/files/usr/bin/bash
# Zero-exposure updater for Android / Termux mesh CLI, shortcuts, boot & Tasker scripts.
# Runs on demand (`mesh update`, widget, Tasker) or from the optional JobScheduler job that
# `install-autoupdate.sh --periodic` sets up; nothing polls from cron.
# Fast-paths via `git ls-remote` (~150ms, <1 KB) and only syncs when `android/termux/` changes.
set -euo pipefail

export PATH="${PREFIX:-/data/data/com.termux/files/usr}/bin:${HOME}/bin:${PATH:-}"

FORCE=0
CHECK_ONLY=0
for arg in "$@"; do
  case "$arg" in
    --force) FORCE=1 ;;
    --check|--check-only) CHECK_ONLY=1 ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="${PIXEL_REPO_DIR:-$(cd "${SCRIPT_DIR}/../.." && pwd)}"
PREFIX_DIR="${PREFIX:-/data/data/com.termux/files/usr}"
STATE_DIR="${HOME}/.local/state/pixel-updater"
STATE_FILE="${STATE_DIR}/state.json"
LOG_FILE="${STATE_DIR}/update.log"
LOCK_DIR="${TMPDIR:-${PREFIX_DIR}/tmp}/pixel-updater.lock"
DEPLOY_KEY="${HOME}/.ssh/id_ed25519_pixel_ro"
# Release branch to deploy (`stable` is fast-forwarded by CI only after every job passed on main).
# PIXEL_UPDATE_BRANCH=main follows every push again (not recommended).
BRANCH="${PIXEL_UPDATE_BRANCH:-stable}"
FALLBACK_BRANCH="main"
# Local branches the checkout may be on while it is updated (fast-forwarded to the release commit).
DEPLOY_BRANCHES=("$BRANCH" "$FALLBACK_BRANCH")

mkdir -p "$STATE_DIR" "$(dirname "$LOCK_DIR")"

if [[ -f "$DEPLOY_KEY" ]]; then
  export GIT_SSH_COMMAND="ssh -i ${DEPLOY_KEY} -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ConnectTimeout=8"
fi

# Rotate log at 512 KB
if [[ -f "$LOG_FILE" ]]; then
  LOG_SIZE=$(stat -c%s "$LOG_FILE" 2>/dev/null || echo 0)
  if [[ "$LOG_SIZE" -gt 524288 ]]; then
    mv -f "$LOG_FILE" "${LOG_FILE}.1"
  fi
fi

log() {
  local ts
  ts="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
  printf '[%s] %s\n' "$ts" "$*" | tee -a "$LOG_FILE"
}

write_state() {
  local status="$1" cur_sha="$2" rem_sha="$3" failed_sha="$4" err_msg="$5" updated_at="$6"
  python3 - "$STATE_FILE" "$status" "$cur_sha" "$rem_sha" "$failed_sha" "$err_msg" "$updated_at" <<'PY'
import json, sys, datetime, os
path, status, cur_sha, rem_sha, failed_sha, err_msg, updated_at = sys.argv[1:]
prev = {}
if os.path.exists(path):
    try:
        prev = json.load(open(path, encoding="utf-8"))
    except Exception:
        prev = {}
deployed_sha = cur_sha if status in ("updated", "up_to_date") else prev.get("deployed_sha", cur_sha)
data = {
    "status": status,
    "current_sha": cur_sha,
    "remote_sha": rem_sha,
    "deployed_sha": deployed_sha,
    "pending_restart": False,
    "last_failed_sha": failed_sha,
    "last_error": err_msg,
    "last_checked_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "last_updated_utc": updated_at if updated_at else prev.get("last_updated_utc", ""),
}
tmp = path + ".tmp"
with open(tmp, "w", encoding="utf-8") as f:
    json.dump(data, f, indent=2)
os.replace(tmp, path)
PY
}

acquire_lock() {
  if mkdir "$LOCK_DIR" 2>/dev/null; then
    echo $$ > "${LOCK_DIR}/pid"
    return 0
  fi
  if [[ -f "${LOCK_DIR}/pid" ]]; then
    local old_pid
    old_pid="$(cat "${LOCK_DIR}/pid" 2>/dev/null || true)"
    if [[ -n "$old_pid" ]] && ! kill -0 "$old_pid" 2>/dev/null; then
      rm -rf "$LOCK_DIR"
      if mkdir "$LOCK_DIR" 2>/dev/null; then
        echo $$ > "${LOCK_DIR}/pid"
        return 0
      fi
    fi
  fi
  return 1
}

# One-time upgrade from versions that polled from cron every 10 min and held a permanent boot
# wake lock. Updates are on demand now (install-autoupdate.sh --periodic adds a Doze-friendly
# JobScheduler job instead) and the wake lock is opt-in (PIXEL_WAKE_LOCK=1 in config.env).
# Runs before the up-to-date fast path so it also happens when no newer commit exists.
migrate_legacy_power() {
  local marker="${STATE_DIR}/legacy-power-migrated"
  [[ -f "$marker" ]] && return 0

  if command -v crontab >/dev/null 2>&1; then
    local current rest
    current="$(crontab -l 2>/dev/null || true)"
    if [[ "$current" == *android/termux/update.sh* ]]; then
      rest="$(printf '%s\n' "$current" | grep -v 'android/termux/update.sh' || true)"
      if [[ -n "$rest" ]]; then
        printf '%s\n' "$rest" | crontab - || true
      else
        crontab -r 2>/dev/null || true
      fi
      log "removed legacy cron poll (update with 'mesh update' or install-autoupdate.sh --periodic)"
    fi
  fi

  local mesh_env="${PIXEL_MESH_ENV:-${HOME}/.config/pixel-mesh/config.env}" wake
  wake="$(grep -E '^[[:space:]]*(export[[:space:]]+)?PIXEL_WAKE_LOCK=' "$mesh_env" 2>/dev/null | tail -n 1 |
    sed -e 's/^[^=]*=//' -e 's/[[:space:]]#.*$//' -e "s/[\"'[:space:]]//g" || true)"
  case "$wake" in
    1|true|TRUE|yes|on) ;;
    *)
      if command -v termux-wake-unlock >/dev/null 2>&1; then
        termux-wake-unlock >/dev/null 2>&1 || true
        log "released the boot wake lock (set PIXEL_WAKE_LOCK=1 in ${mesh_env} to keep it)"
      fi ;;
  esac
  : > "$marker"
}

if ! acquire_lock; then
  exit 0
fi
trap 'rm -rf "$LOCK_DIR"' EXIT
migrate_legacy_power

cd "$REPO_DIR"
LOCAL_SHA="$(git rev-parse HEAD)"
# Set when the last sync of this commit failed its syntax check: retry instead of reporting up to date.
LAST_FAILED_SHA="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("last_failed_sha", ""))' "$STATE_FILE" 2>/dev/null || true)"
# Commit whose scripts were last installed: a HEAD that reached the release commit some other way
# (a manual pull) is installed too instead of being reported as up to date.
DEPLOYED_SHA="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("deployed_sha", ""))' "$STATE_FILE" 2>/dev/null || true)"
[[ -z "$DEPLOYED_SHA" ]] && DEPLOYED_SHA="$LOCAL_SHA"

LS_REMOTE="$(git ls-remote origin "refs/heads/${BRANCH}" "refs/heads/${FALLBACK_BRANCH}" 2>/dev/null || true)"
if [[ -z "$LS_REMOTE" ]]; then
  log "offline or git ls-remote failed (local=${LOCAL_SHA:0:7})"
  write_state "offline" "$LOCAL_SHA" "" "$LAST_FAILED_SHA" "git ls-remote unreachable" ""
  exit 1
fi
REMOTE_SHA="$(printf '%s\n' "$LS_REMOTE" | awk -v r="refs/heads/${BRANCH}" '$2 == r {print $1; exit}')"
if [[ -z "$REMOTE_SHA" ]]; then
  # Upgrade path: until CI has promoted a first green commit to the release branch, keep following main.
  log "release branch '${BRANCH}' not found on origin; following '${FALLBACK_BRANCH}' until CI creates it"
  BRANCH="$FALLBACK_BRANCH"
  REMOTE_SHA="$(printf '%s\n' "$LS_REMOTE" | awk -v r="refs/heads/${BRANCH}" '$2 == r {print $1; exit}')"
fi
if [[ -z "$REMOTE_SHA" ]]; then
  log "no '${BRANCH}' branch on origin (local=${LOCAL_SHA:0:7})"
  write_state "failed" "$LOCAL_SHA" "" "$LAST_FAILED_SHA" "release branch not found on origin" ""
  exit 1
fi

# Only the release commit itself is installed: never a feature branch, a detached HEAD, uncommitted
# edits or local commits that are not on the release ref. Prints the reason, or nothing when it may.
deploy_blocker() {
  local cur b
  cur="$(git symbolic-ref --quiet --short HEAD 2>/dev/null || true)"
  if [[ -z "$cur" ]]; then
    echo "checkout is not on a branch (detached HEAD); switch to ${DEPLOY_BRANCHES[0]} or ${FALLBACK_BRANCH}"
    return 0
  fi
  for b in "${DEPLOY_BRANCHES[@]}"; do
    [[ "$cur" == "$b" ]] && cur=""
  done
  if [[ -n "$cur" ]]; then
    echo "checkout is on branch '${cur}', not ${DEPLOY_BRANCHES[0]} or ${FALLBACK_BRANCH}"
    return 0
  fi
  if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]] && git cat-file -e "${REMOTE_SHA}^{commit}" 2>/dev/null \
    && ! git merge-base --is-ancestor "$LOCAL_SHA" "$REMOTE_SHA" 2>/dev/null; then
    echo "local HEAD ${LOCAL_SHA:0:7} has commits that are not on origin/${BRANCH} (${REMOTE_SHA:0:7})"
  fi
  return 0
}

skip_branch() {
  log "not deploying: $1"
  write_state "branch_skipped" "$LOCAL_SHA" "$REMOTE_SHA" "$LAST_FAILED_SHA" "$1" ""
  echo "Skipped auto-update: $1."
  exit 1
}

if [[ "$CHECK_ONLY" -eq 1 ]]; then
  BLOCKER="$(deploy_blocker)"
  if [[ -n "$BLOCKER" ]]; then
    echo "BRANCH_SKIPPED ${LOCAL_SHA:0:7} (${BLOCKER})"
  elif [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
    echo "UPDATE_AVAILABLE ${LOCAL_SHA:0:7} -> ${REMOTE_SHA:0:7}"
  else
    echo "UP_TO_DATE ${LOCAL_SHA:0:7}"
  fi
  exit 0
fi

if [[ "$LOCAL_SHA" == "$REMOTE_SHA" && "$DEPLOYED_SHA" == "$LOCAL_SHA" && "$FORCE" -eq 0 && "$LAST_FAILED_SHA" != "$LOCAL_SHA" ]]; then
  write_state "up_to_date" "$LOCAL_SHA" "$REMOTE_SHA" "" "" ""
  echo "Pixel Termux is up to date (${LOCAL_SHA:0:7})."
  exit 0
fi

NEEDS_SYNC=0
OLD_SHA="$DEPLOYED_SHA"

# Protect local uncommitted work, and never install it (also not when HEAD already is the release commit)
if [[ -n "$(git status --porcelain)" ]]; then
  log "dirty working tree in ${REPO_DIR} — skipping auto-update"
  write_state "dirty_skipped" "$LOCAL_SHA" "$REMOTE_SHA" "$LAST_FAILED_SHA" "Local uncommitted changes present" ""
  echo "Skipped auto-update: local working tree has uncommitted changes."
  exit 1
fi
BLOCKER="$(deploy_blocker)"
[[ -n "$BLOCKER" ]] && skip_branch "$BLOCKER"

if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
  log "fetching origin/${BRANCH} (${LOCAL_SHA:0:7} -> ${REMOTE_SHA:0:7})"
  if ! git fetch --quiet --no-tags origin "+refs/heads/${BRANCH}:refs/remotes/origin/${BRANCH}"; then
    log "git fetch failed for ${REMOTE_SHA:0:7}"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$LAST_FAILED_SHA" "git fetch failed" ""
    exit 1
  fi
  # Re-check now that the release commit is present locally (local commits not on the release ref).
  BLOCKER="$(deploy_blocker)"
  [[ -n "$BLOCKER" ]] && skip_branch "$BLOCKER"
  if ! git merge --ff-only --quiet "$REMOTE_SHA"; then
    log "fast-forward to ${REMOTE_SHA:0:7} failed"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$REMOTE_SHA" "git merge --ff-only failed" ""
    exit 1
  fi

  LOCAL_SHA="$(git rev-parse HEAD)"
  if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
    log "HEAD ${LOCAL_SHA:0:7} is not the release commit ${REMOTE_SHA:0:7} after fast-forward"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$REMOTE_SHA" "checkout did not land on the release commit" ""
    exit 1
  fi
fi

if [[ "$OLD_SHA" != "$LOCAL_SHA" ]]; then
  if git cat-file -e "${OLD_SHA}^{commit}" 2>/dev/null; then
    CHANGED="$(git diff --name-only "$OLD_SHA" "$LOCAL_SHA" || true)"
    if echo "$CHANGED" | grep -qE '^android/termux/'; then
      NEEDS_SYNC=1
    fi
  else
    NEEDS_SYNC=1
  fi
fi

if [[ "$FORCE" -eq 1 || "$LAST_FAILED_SHA" == "$LOCAL_SHA" ]]; then
  NEEDS_SYNC=1
fi

if [[ "$NEEDS_SYNC" -eq 0 ]]; then
  NOW_UTC="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
  log "pulled ${LOCAL_SHA:0:7} (no Termux changes — skipped sync)"
  write_state "up_to_date" "$LOCAL_SHA" "$REMOTE_SHA" "" "" "$NOW_UTC"
  echo "Updated repo to ${LOCAL_SHA:0:7} (no Termux sync needed)."
  exit 0
fi

# Atomic file install helper (preserves secrets & tokens)
install_exec() {
  local src="$1" dst="$2"
  local tmp="${dst}.tmp.$$"
  cp "$src" "$tmp"
  chmod 700 "$tmp"
  mv -f "$tmp" "$dst"
}

SRC_BASE="${REPO_DIR}/android/termux"

# Syntax-check every script before installing any of them, so a broken commit cannot replace working ones.
verify_sources() {
  local f first
  for f in "${SRC_BASE}/bin/"* "${SRC_BASE}/boot/"* "${SRC_BASE}/shortcuts/"* "${SRC_BASE}/shortcuts/tasks/"* "${SRC_BASE}/tasker/"*; do
    [[ -f "$f" ]] || continue
    first="$(head -n 1 "$f" 2>/dev/null || true)"
    case "$first" in
      '#!'*python*)
        python3 -c 'import ast, sys; ast.parse(open(sys.argv[1], encoding="utf-8").read(), sys.argv[1])' "$f" || return 1 ;;
      '#!'*bash*|'#!'*/sh*)
        bash -n "$f" || return 1 ;;
    esac
  done
}

if ! verify_sources >>"$LOG_FILE" 2>&1; then
  log "syntax check failed for ${LOCAL_SHA:0:7}; keeping the installed scripts"
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$LOCAL_SHA" "Syntax check of android/termux scripts failed (see update.log)" ""
  exit 1
fi

mkdir -p "${PREFIX_DIR}/bin" "${HOME}/.termux/boot" "${HOME}/.termux/tasker" "${HOME}/.shortcuts/tasks"

for f in "${SRC_BASE}/bin/"*; do
  [[ -f "$f" ]] && install_exec "$f" "${PREFIX_DIR}/bin/$(basename "$f")"
done

for f in "${SRC_BASE}/boot/"*; do
  [[ -f "$f" ]] && install_exec "$f" "${HOME}/.termux/boot/$(basename "$f")"
done

for f in "${SRC_BASE}/shortcuts/"*; do
  [[ -f "$f" ]] && install_exec "$f" "${HOME}/.shortcuts/$(basename "$f")"
done

for f in "${SRC_BASE}/shortcuts/tasks/"*; do
  [[ -f "$f" ]] && install_exec "$f" "${HOME}/.shortcuts/tasks/$(basename "$f")"
done

for f in "${SRC_BASE}/tasker/"*; do
  [[ -f "$f" ]] && install_exec "$f" "${HOME}/.termux/tasker/$(basename "$f")"
done

# Seed termux.properties only if absent (never clobber user overrides)
if [[ ! -f "${HOME}/.termux/termux.properties" && -f "${SRC_BASE}/termux.properties.example" ]]; then
  cp "${SRC_BASE}/termux.properties.example" "${HOME}/.termux/termux.properties"
fi

NOW_UTC="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
write_state "updated" "$LOCAL_SHA" "$REMOTE_SHA" "" "" "$NOW_UTC"
log "synced Termux mesh scripts @ ${LOCAL_SHA:0:7}"
echo "Updated Pixel Termux scripts to ${LOCAL_SHA:0:7}."
