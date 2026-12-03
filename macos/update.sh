#!/usr/bin/env bash
# Zero-exposure, rollback-safe auto-updater for macOS Pixel.app.
# Follows the release branch (`stable`, fast-forwarded by CI only after every job passed on main),
# health-checks the relaunched menu-bar app and restores the previous bundle if it does not come up.
# Fast-paths via `git ls-remote` (~120ms, <1 KB) and only rebuilds when `macos/` changes.
set -euo pipefail

export PATH="/opt/homebrew/bin:/usr/local/bin:${HOME}/.local/bin:/usr/bin:/bin:/usr/sbin:/sbin"

FORCE=0
CHECK_ONLY=0
FORCE_RESTART=0
for arg in "$@"; do
  case "$arg" in
    --force) FORCE=1 ;;
    --check|--check-only) CHECK_ONLY=1 ;;
    --force-restart) FORCE_RESTART=1 ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# pixel_tray_running / pixel_stop_tray: the menu-bar app only, never `Pixel mcp` stdio servers or CLI calls.
source "${SCRIPT_DIR}/tray-process.sh"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
STATE_DIR="${HOME}/.local/state/pixel-updater"
STATE_FILE="${STATE_DIR}/state.json"
LOG_FILE="${STATE_DIR}/update.log"
# Per-user lock under the state folder (not /tmp, where another account could pre-create it).
LOCK_DIR="${STATE_DIR}/update.lock"
APP_PLIST="${HOME}/Library/LaunchAgents/us.thisness.pixelapp.plist"
UPDATER_PLIST="${HOME}/Library/LaunchAgents/us.thisness.pixel-updater.plist"
APP_BUNDLE="/Applications/Pixel.app"
BACKUP_BUNDLE="/Applications/Pixel.app.prev"
# Release branch to deploy. PIXEL_UPDATE_BRANCH=main follows every push again (not recommended).
BRANCH="${PIXEL_UPDATE_BRANCH:-stable}"
FALLBACK_BRANCH="main"
# Local branches the checkout may be on while it is updated (fast-forwarded to the release commit).
DEPLOY_BRANCHES=("$BRANCH" "$FALLBACK_BRANCH")
# Signed release tags: when this file (kept outside the repo) exists, only the newest vX.Y.Z tag whose
# SSH signature verifies against it is deployed, instead of the release branch. See README.
ALLOWED_SIGNERS="${PIXEL_UPDATE_ALLOWED_SIGNERS:-${HOME}/.config/pixel/allowed_signers}"

mkdir -p "$STATE_DIR"

# Rotate log at 512 KB
if [[ -f "$LOG_FILE" ]]; then
  LOG_SIZE=$(stat -f%z "$LOG_FILE" 2>/dev/null || stat -c%s "$LOG_FILE" 2>/dev/null || echo 0)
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
  # Optional 9th argument: the commit whose bundle was just staged in macos/PixelApp/dist (kept while
  # a deferred restart is pending, cleared otherwise).
  local status="$1" cur_sha="$2" rem_sha="$3" deployed_sha="$4" pending="$5" failed_sha="$6" err_msg="$7" updated_at="$8" staged_sha="${9:-}"
  python3 - "$STATE_FILE" "$status" "$cur_sha" "$rem_sha" "$deployed_sha" "$pending" "$failed_sha" "$err_msg" "$updated_at" "$staged_sha" <<'PY'
import json, sys, datetime, os
path, status, cur_sha, rem_sha, deployed_sha, pending, failed_sha, err_msg, updated_at, staged_sha = sys.argv[1:]
prev = {}
if os.path.exists(path):
    try:
        prev = json.load(open(path, encoding="utf-8"))
    except Exception:
        prev = {}
data = {
    "status": status,
    "current_sha": cur_sha,
    "remote_sha": rem_sha,
    "deployed_sha": deployed_sha if deployed_sha else prev.get("deployed_sha", ""),
    "pending_restart": pending == "1",
    "staged_sha": (staged_sha or prev.get("staged_sha", "")) if pending == "1" else "",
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

read_state_field() {
  local field="$1"
  python3 - "$STATE_FILE" "$field" <<'PY' 2>/dev/null || true
import json, sys, os
path, field = sys.argv[1], sys.argv[2]
if os.path.exists(path):
    d = json.load(open(path, encoding="utf-8"))
    v = d.get(field, "")
    if isinstance(v, bool):
        print("1" if v else "0")
    else:
        print(v or "")
PY
}

# Atomic single-instance lock with stale-PID recovery
acquire_lock() {
  if mkdir "$LOCK_DIR" 2>/dev/null; then
    echo $$ > "${LOCK_DIR}/pid"
    return 0
  fi
  # The lock no longer sits in /tmp, so it survives reboots: a lock older than an hour (left by a
  # run killed at shutdown, whose pid may since belong to an unrelated process) is stale too.
  local old_lock=0
  if [[ -n "$(find "$LOCK_DIR" -maxdepth 0 -type d -mmin +60 2>/dev/null)" ]]; then
    old_lock=1
  fi
  if [[ -f "${LOCK_DIR}/pid" || "$old_lock" == "1" ]]; then
    local old_pid
    old_pid="$(cat "${LOCK_DIR}/pid" 2>/dev/null || true)"
    if [[ "$old_lock" == "1" ]] || { [[ -n "$old_pid" ]] && ! kill -0 "$old_pid" 2>/dev/null; }; then
      rm -rf "$LOCK_DIR"
      if mkdir "$LOCK_DIR" 2>/dev/null; then
        echo $$ > "${LOCK_DIR}/pid"
        return 0
      fi
    fi
  fi
  return 1
}

if ! acquire_lock; then
  # A scheduled run already holds the lock. An explicit --force run (install-autoupdate.sh, a retry of a failed
  # build) waits for it instead of exiting as if it had updated.
  [[ "$FORCE" -eq 1 ]] || exit 0
  echo "Waiting for another update run to finish..."
  LOCK_WAITED=0
  until acquire_lock; do
    if (( LOCK_WAITED >= ${PIXEL_UPDATE_LOCK_WAIT:-600} )); then
      echo "Another update run still holds ${LOCK_DIR}; try again later." >&2
      exit 1
    fi
    sleep 5
    LOCK_WAITED=$((LOCK_WAITED + 5))
  done
fi
trap 'rm -rf "$LOCK_DIR"' EXIT

cd "$REPO_DIR"
LOCAL_SHA="$(git rev-parse HEAD)"
PENDING_RESTART="$(read_state_field pending_restart)"
LAST_FAILED_SHA="$(read_state_field last_failed_sha)"
# Commit of the bundle last installed by this updater. Empty without a state file (first run): nothing is known to
# be installed, so the checkout is built instead of being recorded as deployed.
DEPLOYED_SHA="$(read_state_field deployed_sha)"
# Commit of the bundle a deferred update left staged in macos/PixelApp/dist (empty when none).
STAGED_SHA="$(read_state_field staged_sha)"

# Why the allowed-signers file cannot be trusted, or nothing: it must be a regular file outside the
# checkout (a pushed commit could otherwise replace it) that only its owner can write.
signers_problem() {
  local dir real
  if [[ ! -f "$ALLOWED_SIGNERS" || -L "$ALLOWED_SIGNERS" ]]; then
    echo "${ALLOWED_SIGNERS} is not a regular file"
    return 0
  fi
  dir="$(cd "$(dirname "$ALLOWED_SIGNERS")" && pwd -P)"
  real="${dir}/$(basename "$ALLOWED_SIGNERS")"
  case "$real/" in
    "$(cd "$REPO_DIR" && pwd -P)/"*) echo "${ALLOWED_SIGNERS} is inside the repository"; return 0 ;;
  esac
  if [[ -n "$(find "$real" -maxdepth 0 \( -perm -0020 -o -perm -0002 \) 2>/dev/null)" ]]; then
    echo "${ALLOWED_SIGNERS} is writable by other users (chmod 600 it)"
  fi
  return 0
}

# Newest vMAJOR[.MINOR[.PATCH[.BUILD]]] tag in `git ls-remote --tags` output and the commit it points at.
newest_release_tag() {
  python3 -c '
import re, sys
direct, peeled = {}, {}
for line in sys.stdin:
    parts = line.split()
    if len(parts) != 2:
        continue
    m = re.fullmatch(r"refs/tags/(v[0-9]+(?:[.][0-9]+){0,3})(\^\{\})?", parts[1])
    if m:
        (peeled if m.group(2) else direct)[m.group(1)] = parts[0]
best = None
for name in direct:
    key = tuple(int(x) for x in name[1:].split("."))
    key += (0,) * (4 - len(key))
    if best is None or key > best[0]:
        best = (key, name)
if best:
    print(best[1], peeled.get(best[1], direct[best[1]]))
'
}

# Fetches the release tag and prints why it must not be deployed, or nothing when its SSH signature
# verifies against the allowed-signers file and it points at the advertised commit.
release_tag_problem() {
  local obj commit
  if ! git fetch --quiet --no-tags origin "+refs/tags/${RELEASE_TAG}:refs/tags/${RELEASE_TAG}" >>"$LOG_FILE" 2>&1; then
    echo "could not fetch tag ${RELEASE_TAG}"
    return 0
  fi
  obj="$(git cat-file tag "refs/tags/${RELEASE_TAG}" 2>/dev/null || true)"
  # git verifies the first signature block it finds (PGP, X.509 or SSH), so require that block to be the
  # SSH one: otherwise a GPG-signed tag would be checked against the gpg keyring, not allowed_signers.
  if [[ "$(printf '%s
' "$obj" | awk '/^-----BEGIN /{print; exit}')" != "-----BEGIN SSH SIGNATURE-----" ]]; then
    echo "tag ${RELEASE_TAG} is not an SSH-signed annotated tag"
    return 0
  fi
  # The signed object must carry this tag name, so a tag signed for something else (or an older
  # release) cannot be re-published under a newer vX.Y.Z name.
  if [[ "$(printf '%s
' "$obj" | awk '/^tag /{print substr($0, 5); exit} /^$/{exit}')" != "$RELEASE_TAG" ]]; then
    echo "tag ${RELEASE_TAG} was signed under a different tag name"
    return 0
  fi
  if ! git -c gpg.ssh.allowedSignersFile="$ALLOWED_SIGNERS" verify-tag "refs/tags/${RELEASE_TAG}" >>"$LOG_FILE" 2>&1; then
    echo "signature on tag ${RELEASE_TAG} does not verify against ${ALLOWED_SIGNERS}"
    return 0
  fi
  commit="$(git rev-parse --verify --quiet "refs/tags/${RELEASE_TAG}^{commit}" 2>/dev/null || true)"
  if [[ "$commit" != "$REMOTE_SHA" ]]; then
    echo "tag ${RELEASE_TAG} points at ${commit:0:7}, not the advertised ${REMOTE_SHA:0:7}"
  fi
  return 0
}

fail_unverified() {
  log "not deploying: $1"
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "$1" ""
  echo "Refused auto-update: $1."
  exit 1
}

SIGNED_MODE=0
RELEASE_TAG=""
if [[ -e "$ALLOWED_SIGNERS" || -L "$ALLOWED_SIGNERS" ]]; then
  SIGNED_MODE=1
  PROBLEM="$(signers_problem)"
  if [[ -n "$PROBLEM" ]]; then
    REMOTE_SHA=""
    fail_unverified "$PROBLEM"
  fi
elif [[ "${PIXEL_UPDATE_REQUIRE_SIGNED:-0}" == "1" ]]; then
  REMOTE_SHA=""
  fail_unverified "PIXEL_UPDATE_REQUIRE_SIGNED=1 but ${ALLOWED_SIGNERS} does not exist"
fi

if [[ "$SIGNED_MODE" == "1" ]]; then
  if ! LS_REMOTE="$(git ls-remote --tags origin 'refs/tags/v*' 2>/dev/null)"; then
    log "offline or git ls-remote failed (local=${LOCAL_SHA:0:7})"
    write_state "offline" "$LOCAL_SHA" "" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "git ls-remote unreachable" ""
    exit 1
  fi
  read -r RELEASE_TAG REMOTE_SHA <<<"$(printf '%s\n' "$LS_REMOTE" | newest_release_tag)" || true
  if [[ -z "${RELEASE_TAG:-}" || -z "${REMOTE_SHA:-}" ]]; then
    REMOTE_SHA=""
    fail_unverified "no vX.Y.Z release tag on origin"
  fi
  RELEASE_LABEL="tag ${RELEASE_TAG}"
else
  # Fast ~120ms remote SHA probe (zero pack transfer if unchanged)
  LS_REMOTE="$(git ls-remote origin "refs/heads/${BRANCH}" "refs/heads/${FALLBACK_BRANCH}" 2>/dev/null || true)"
  if [[ -z "$LS_REMOTE" ]]; then
    log "offline or git ls-remote failed (local=${LOCAL_SHA:0:7})"
    write_state "offline" "$LOCAL_SHA" "" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "git ls-remote unreachable" ""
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
    write_state "failed" "$LOCAL_SHA" "" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "release branch not found on origin" ""
    exit 1
  fi
  RELEASE_LABEL="origin/${BRANCH}"
fi

# Only the release commit itself is deployed: never a feature branch, a detached HEAD, uncommitted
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
    echo "local HEAD ${LOCAL_SHA:0:7} has commits that are not on ${RELEASE_LABEL} (${REMOTE_SHA:0:7})"
  fi
  return 0
}

skip_branch() {
  log "not deploying: $1"
  write_state "branch_skipped" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "$1" ""
  echo "Skipped auto-update: $1."
  exit 1
}

if [[ "$CHECK_ONLY" -eq 1 ]]; then
  BLOCKER="$(deploy_blocker)"
  if [[ -n "$BLOCKER" ]]; then
    echo "BRANCH_SKIPPED ${LOCAL_SHA:0:7} (${BLOCKER})"
    exit 0
  elif [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
    echo "UPDATE_AVAILABLE ${LOCAL_SHA:0:7} -> ${REMOTE_SHA:0:7}"
    exit 0
  elif [[ "$PENDING_RESTART" == "1" ]]; then
    echo "PENDING_RESTART ${LOCAL_SHA:0:7}"
    exit 0
  elif [[ -n "$LAST_FAILED_SHA" && "$LAST_FAILED_SHA" == "$LOCAL_SHA" && "$DEPLOYED_SHA" != "$LOCAL_SHA" ]]; then
    echo "BUILD_FAILED ${LOCAL_SHA:0:7}"
    exit 0
  else
    echo "UP_TO_DATE ${LOCAL_SHA:0:7}"
    exit 0
  fi
fi

# Backoff on repeated broken commit unless --force
if [[ "$REMOTE_SHA" == "$LAST_FAILED_SHA" && "$FORCE" -eq 0 && "$PENDING_RESTART" != "1" ]]; then
  log "skipping previously failed commit ${REMOTE_SHA:0:7} (pass --force to retry)"
  exit 0
fi

# Nothing new, deployed matches HEAD, and no deferred restart waiting -> fast exit
if [[ "$LOCAL_SHA" == "$REMOTE_SHA" && "$DEPLOYED_SHA" == "$LOCAL_SHA" && "$PENDING_RESTART" != "1" && "$FORCE" -eq 0 ]]; then
  write_state "up_to_date" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "0" "" "" ""
  echo "Pixel is up to date (${LOCAL_SHA:0:7})."
  exit 0
fi

NEEDS_MAC_BUILD=0
BASE_SHA="$DEPLOYED_SHA"

# Protect local uncommitted work, and never build it (also not when HEAD already is the release commit)
if [[ -n "$(git status --porcelain)" ]]; then
  log "dirty working tree in ${REPO_DIR} — skipping auto-update"
  write_state "dirty_skipped" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "Local uncommitted changes present" ""
  echo "Skipped auto-update: local working tree has uncommitted changes."
  exit 1
fi
BLOCKER="$(deploy_blocker)"
[[ -n "$BLOCKER" ]] && skip_branch "$BLOCKER"

# Signed mode: verify the tag even when HEAD already is its commit (it may have arrived by a manual pull).
if [[ "$SIGNED_MODE" == "1" ]]; then
  PROBLEM="$(release_tag_problem)"
  [[ -n "$PROBLEM" ]] && fail_unverified "$PROBLEM"
  log "verified signed release tag ${RELEASE_TAG} (${REMOTE_SHA:0:7})"
fi

if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
  log "fetching ${RELEASE_LABEL} (${LOCAL_SHA:0:7} -> ${REMOTE_SHA:0:7})"
  if [[ "$SIGNED_MODE" != "1" ]] && ! git fetch --quiet --no-tags origin "+refs/heads/${BRANCH}:refs/remotes/origin/${BRANCH}"; then
    log "git fetch failed for ${REMOTE_SHA:0:7}"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$LAST_FAILED_SHA" "git fetch failed" ""
    exit 1
  fi
  # Re-check now that the release commit is present locally (local commits not on the release ref).
  BLOCKER="$(deploy_blocker)"
  [[ -n "$BLOCKER" ]] && skip_branch "$BLOCKER"
  if ! git merge --ff-only --quiet "$REMOTE_SHA"; then
    log "fast-forward to ${REMOTE_SHA:0:7} failed"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$REMOTE_SHA" "git merge --ff-only failed" ""
    exit 1
  fi

  LOCAL_SHA="$(git rev-parse HEAD)"
  if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
    log "HEAD ${LOCAL_SHA:0:7} is not the release commit ${REMOTE_SHA:0:7} after fast-forward"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "${PENDING_RESTART:-0}" "$REMOTE_SHA" "checkout did not land on the release commit" ""
    exit 1
  fi
fi

if [[ "$BASE_SHA" != "$LOCAL_SHA" ]]; then
  if git cat-file -e "${BASE_SHA}^{commit}" 2>/dev/null; then
    CHANGED="$(git diff --name-only "$BASE_SHA" "$LOCAL_SHA" || true)"
    if echo "$CHANGED" | grep -qE '^macos/'; then
      NEEDS_MAC_BUILD=1
    fi
  else
    NEEDS_MAC_BUILD=1
  fi
fi

if [[ "$PENDING_RESTART" == "1" || "$FORCE" -eq 1 ]]; then
  NEEDS_MAC_BUILD=1
fi

if [[ "$NEEDS_MAC_BUILD" -eq 0 ]]; then
  NOW_UTC="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
  log "pulled ${LOCAL_SHA:0:7} (no macOS changes — skipped rebuild)"
  write_state "up_to_date" "$LOCAL_SHA" "$REMOTE_SHA" "$LOCAL_SHA" "0" "" "" "$NOW_UTC"
  echo "Updated repo to ${LOCAL_SHA:0:7} (no macOS rebuild needed)."
  exit 0
fi

# A deferred update whose bundle is already staged for this exact commit is not compiled again: while the
# mirror stays open each run only re-checks it, and once it closes the staged bundle itself is deployed.
STAGED_BUNDLE="${REPO_DIR}/macos/PixelApp/dist/Pixel.app"
REUSE_STAGED=0
if [[ "$PENDING_RESTART" == "1" && "$FORCE" -eq 0 && -n "$STAGED_SHA" && "$STAGED_SHA" == "$LOCAL_SHA"   && -x "${STAGED_BUNDLE}/Contents/MacOS/Pixel" ]]; then
  REUSE_STAGED=1
fi

# Never interrupt an active scrcpy mirror window unless --force-restart is specified
if [[ "$FORCE_RESTART" -eq 0 ]] && pgrep -x scrcpy >/dev/null 2>&1; then
  if [[ "$REUSE_STAGED" -eq 1 ]]; then
    write_state "deferred_mirror_active" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "1" "" "Staged ${LOCAL_SHA:0:7}; waiting for mirror window to close" ""
    echo "Update ${LOCAL_SHA:0:7} already staged (deferred while scrcpy is active)."
    exit 0
  fi
  log "scrcpy is active — staging build for ${LOCAL_SHA:0:7} and deferring restart"
  if "${REPO_DIR}/macos/PixelApp/build.sh" --stage-only >>"$LOG_FILE" 2>&1; then
    write_state "deferred_mirror_active" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "1" "" "Staged ${LOCAL_SHA:0:7}; waiting for mirror window to close" "" "$LOCAL_SHA"
    echo "Update ${LOCAL_SHA:0:7} staged (deferred while scrcpy is active)."
    exit 0
  else
    log "staged build failed for ${LOCAL_SHA:0:7}"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "0" "$LOCAL_SHA" "swiftc staged build failed (see update.log)" ""
    exit 1
  fi
fi

launch_app() {
  if [[ -f "$APP_PLIST" ]]; then
    launchctl kickstart -k "gui/$(id -u)/us.thisness.pixelapp" 2>/dev/null \
      || launchctl bootstrap "gui/$(id -u)" "$APP_PLIST" 2>/dev/null \
      || open -gj -a "$APP_BUNDLE"
  else
    open -gj -a "$APP_BUNDLE"
  fi
}

# Healthy = the menu-bar app answers `pixel status --json` over its IPC socket with tray_running=true
# and is still alive a few seconds later. (`Pixel --help` returns before NSApplication even starts.)
app_is_healthy() {
  local deadline=$((SECONDS + ${PIXEL_UPDATE_HEALTH_TIMEOUT:-30}))
  while (( SECONDS < deadline )); do
    if pixel_tray_running \
      && "${APP_BUNDLE}/Contents/MacOS/Pixel" status --json 2>/dev/null \
        | python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin).get("tray_running") is True else 1)' 2>/dev/null; then
      sleep 3
      pixel_tray_running && return 0
    fi
    sleep 2
  done
  return 1
}

if [[ "$REUSE_STAGED" -eq 1 ]]; then
  log "deploying the Pixel.app staged for ${LOCAL_SHA:0:7}..."
  if ! "${REPO_DIR}/macos/PixelApp/build.sh" --deploy-staged --keep-backup >>"$LOG_FILE" 2>&1; then
    log "staged bundle for ${LOCAL_SHA:0:7} could not be deployed; rebuilding"
    REUSE_STAGED=0
  fi
fi
if [[ "$REUSE_STAGED" -eq 0 ]]; then
  log "building & deploying Pixel.app for ${LOCAL_SHA:0:7}..."
  if ! "${REPO_DIR}/macos/PixelApp/build.sh" --keep-backup >>"$LOG_FILE" 2>&1; then
    log "build.sh failed for ${LOCAL_SHA:0:7}"
    write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "0" "$LOCAL_SHA" "Pixel.app build failed (see update.log)" ""
    exit 1
  fi
fi

# Reload Pixel.app cleanly (build.sh already replaced the bundle and stopped the prior instance)
launch_app

if ! app_is_healthy; then
  log "health check failed for ${LOCAL_SHA:0:7} (menu-bar app not answering); restoring previous Pixel.app"
  pixel_stop_tray
  sleep 0.5
  if [[ -d "$BACKUP_BUNDLE" ]]; then
    rm -rf "$APP_BUNDLE"
    mv "$BACKUP_BUNDLE" "$APP_BUNDLE"
    launch_app
  fi
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$DEPLOYED_SHA" "0" "$LOCAL_SHA" "Pixel.app did not start after update; previous build restored (see update.log)" ""
  exit 1
fi
rm -rf "$BACKUP_BUNDLE"

NOW_UTC="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
write_state "updated" "$LOCAL_SHA" "$REMOTE_SHA" "$LOCAL_SHA" "0" "" "" "$NOW_UTC"
log "deployed Pixel.app @ ${LOCAL_SHA:0:7}"
echo "Updated Pixel.app to ${LOCAL_SHA:0:7}."
