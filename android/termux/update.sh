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
KNOWN_HOSTS="${SCRIPT_DIR}/github_known_hosts"
export GIT_TERMINAL_PROMPT=0
# Release branch to deploy (`stable` is fast-forwarded by CI only after every job passed on main).
# PIXEL_UPDATE_BRANCH=main follows every push again (not recommended).
BRANCH="${PIXEL_UPDATE_BRANCH:-stable}"
FALLBACK_BRANCH="main"
# Local branches the checkout may be on while it is updated (fast-forwarded to the release commit).
DEPLOY_BRANCHES=("$BRANCH" "$FALLBACK_BRANCH")
# Signed release tags: when this file (kept outside the repo) exists, only the newest vX.Y.Z tag whose
# SSH signature verifies against it is deployed, instead of the release branch. See README.
ALLOWED_SIGNERS="${PIXEL_UPDATE_ALLOWED_SIGNERS:-${HOME}/.config/pixel/allowed_signers}"

mkdir -p "$STATE_DIR" "$(dirname "$LOCK_DIR")"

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
# Only a finished install (or a commit with no android/termux changes since the last one) counts as deployed.
deployed_sha = cur_sha if status in ("updated", "up_to_date") else prev.get("deployed_sha", "")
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

# The repository is public, so it is fetched over HTTPS. Checkouts made by earlier installers fetch
# over SSH with a deploy key and trust-on-first-use host keys: switch those to HTTPS when that URL
# works (a private fork keeps SSH), unless PIXEL_REPO_SSH=1. SSH remotes that stay are checked
# strictly against GitHub's published host keys in android/termux/github_known_hosts.
configure_transport() {
  local origin slug https
  origin="$(git -C "$REPO_DIR" remote get-url origin 2>/dev/null || true)"
  [[ "$origin" =~ ^(git@github\.com:|ssh://git@github\.com/)([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)/?$ ]] || return 0
  slug="${BASH_REMATCH[2]%.git}"
  case "$(mesh_env_value PIXEL_REPO_SSH)" in
    1|true|TRUE|yes|on) ;;
    *)
      https="https://github.com/${slug}.git"
      if GIT_TERMINAL_PROMPT=0 git ls-remote "$https" HEAD >/dev/null 2>&1; then
        git -C "$REPO_DIR" remote set-url origin "$https"
        log "switched origin from SSH to ${https}; the deploy key is no longer used (remove it on GitHub and delete ${DEPLOY_KEY})"
        return 0
      fi ;;
  esac
  local opts="-o BatchMode=yes -o ConnectTimeout=8 -o StrictHostKeyChecking=yes -o UserKnownHostsFile='${KNOWN_HOSTS}'"
  [[ -f "$DEPLOY_KEY" ]] && opts="-i '${DEPLOY_KEY}' -o IdentitiesOnly=yes ${opts}"
  export GIT_SSH_COMMAND="ssh ${opts}"
}

if ! acquire_lock; then
  exit 0
fi
trap 'rm -rf "$LOCK_DIR"' EXIT
migrate_legacy_power
configure_transport

cd "$REPO_DIR"
LOCAL_SHA="$(git rev-parse HEAD)"
# Set when the last sync of this commit failed its syntax check: retry instead of reporting up to date.
LAST_FAILED_SHA="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("last_failed_sha", ""))' "$STATE_FILE" 2>/dev/null || true)"
# Commit whose scripts were last installed, written only after the install loop finished: a HEAD that
# reached the release commit some other way (a manual pull, or a sync that was killed or failed after
# `git merge` advanced HEAD) is installed on the next run instead of being reported as up to date.
# Empty without a state file: nothing is known to be installed, so everything is synced.
DEPLOYED_SHA="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("deployed_sha", ""))' "$STATE_FILE" 2>/dev/null || true)"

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
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$LAST_FAILED_SHA" "$1" ""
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
    write_state "offline" "$LOCAL_SHA" "" "$LAST_FAILED_SHA" "git ls-remote unreachable" ""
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
  RELEASE_LABEL="origin/${BRANCH}"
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
    echo "local HEAD ${LOCAL_SHA:0:7} has commits that are not on ${RELEASE_LABEL} (${REMOTE_SHA:0:7})"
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
  elif [[ "$DEPLOYED_SHA" != "$LOCAL_SHA" ]]; then
    echo "UPDATE_AVAILABLE ${LOCAL_SHA:0:7} (android/termux scripts not installed for this commit yet)"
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
MANIFEST="${SRC_BASE}/install-manifest.txt"
# Commands in $PREFIX/bin this updater installed; any other existing file there is never replaced.
INSTALLED_BIN="${STATE_DIR}/installed-bin.txt"
# Installed by every earlier version, so they may be replaced on the first manifest-based update.
LEGACY_BIN_NAMES="mesh"

# Destination of a manifest entry ("<folder>/<name>", relative to android/termux), or nothing when the
# entry is not allowed: only the folders below, one plain file name, no hidden or path-like names.
manifest_dest() {
  local entry="$1" dir name
  dir="${entry%/*}"
  name="${entry##*/}"
  [[ "$entry" == */* && -n "$name" && "$name" != .* && "$name" != *..* ]] || return 0
  case "$dir" in
    bin) echo "${PREFIX_DIR}/bin/${name}" ;;
    boot) echo "${HOME}/.termux/boot/${name}" ;;
    shortcuts) echo "${HOME}/.shortcuts/${name}" ;;
    shortcuts/tasks) echo "${HOME}/.shortcuts/tasks/${name}" ;;
    tasker) echo "${HOME}/.termux/tasker/${name}" ;;
  esac
  return 0
}

# Reads the manifest into MANIFEST_SRC / MANIFEST_DST and checks every entry before anything is
# installed. Only listed files are installed: a file added under android/termux without a manifest
# entry is ignored, and a bin/ entry may not replace a command that this updater did not install.
load_manifest() {
  local line dest name
  MANIFEST_SRC=()
  MANIFEST_DST=()
  if [[ ! -f "$MANIFEST" ]]; then
    echo "install manifest ${MANIFEST} is missing"
    return 1
  fi
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%$'\r'}"
    [[ -z "${line//[[:space:]]/}" || "$line" == \#* ]] && continue
    dest="$(manifest_dest "$line")"
    if [[ -z "$dest" ]]; then
      echo "install manifest entry '${line}' is not allowed"
      return 1
    fi
    if [[ ! -f "${SRC_BASE}/${line}" || -L "${SRC_BASE}/${line}" ]]; then
      echo "install manifest entry '${line}' is not a regular file in android/termux"
      return 1
    fi
    if [[ "$line" == bin/* ]]; then
      name="${line#bin/}"
      if [[ -e "$dest" || -L "$dest" ]] && ! grep -qxF -- "$name" "$INSTALLED_BIN" 2>/dev/null \
        && [[ " ${LEGACY_BIN_NAMES} " != *" ${name} "* ]]; then
        echo "refusing to replace ${dest}: it was not installed by the Pixel updater"
        return 1
      fi
    fi
    MANIFEST_SRC+=("${SRC_BASE}/${line}")
    MANIFEST_DST+=("$dest")
  done < "$MANIFEST"
  if [[ "${#MANIFEST_SRC[@]}" -eq 0 ]]; then
    echo "install manifest ${MANIFEST} lists no files"
    return 1
  fi
}

# Syntax-check every listed script before installing any of them, so a broken commit cannot replace working ones.
verify_sources() {
  local f first
  for f in "${MANIFEST_SRC[@]}"; do
    first="$(head -n 1 "$f" 2>/dev/null || true)"
    case "$first" in
      '#!'*python*)
        python3 -c 'import ast, sys; ast.parse(open(sys.argv[1], encoding="utf-8").read(), sys.argv[1])' "$f" || return 1 ;;
      '#!'*bash*|'#!'*/sh*)
        bash -n "$f" || return 1 ;;
    esac
  done
}

if ! load_manifest >>"$LOG_FILE" 2>&1; then
  log "install manifest check failed for ${LOCAL_SHA:0:7}; keeping the installed scripts"
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$LOCAL_SHA" "android/termux/install-manifest.txt check failed (see update.log)" ""
  exit 1
fi

if ! verify_sources >>"$LOG_FILE" 2>&1; then
  log "syntax check failed for ${LOCAL_SHA:0:7}; keeping the installed scripts"
  write_state "failed" "$LOCAL_SHA" "$REMOTE_SHA" "$LOCAL_SHA" "Syntax check of android/termux scripts failed (see update.log)" ""
  exit 1
fi

mkdir -p "${PREFIX_DIR}/bin" "${HOME}/.termux/boot" "${HOME}/.termux/tasker" "${HOME}/.shortcuts/tasks"

for i in "${!MANIFEST_SRC[@]}"; do
  install_exec "${MANIFEST_SRC[$i]}" "${MANIFEST_DST[$i]}"
  if [[ "${MANIFEST_DST[$i]}" == "${PREFIX_DIR}/bin/"* ]]; then
    name="${MANIFEST_DST[$i]##*/}"
    grep -qxF -- "$name" "$INSTALLED_BIN" 2>/dev/null || printf '%s\n' "$name" >> "$INSTALLED_BIN"
  fi
done

# Widgets renamed from "Mac ..." to "Host ...": drop the old copies an earlier version installed
# (recognised by their `mesh display` call) so they do not show up twice.
for old_name in "02 Mac Phone Res" "03 Mac Desk Res" "04 Mac Virtual 20x9" "05 Mac Wake"; do
  old_path="${HOME}/.shortcuts/tasks/${old_name}"
  if [[ -f "$old_path" && ! -L "$old_path" ]] && grep -q 'mesh display' "$old_path" 2>/dev/null; then
    rm -f "$old_path"
  fi
done

# termux.properties is no longer seeded: allow-external-apps=true lets any app holding the Termux
# RUN_COMMAND permission run commands (and the mesh CLI) here, so it is a manual opt-in (see
# termux.properties.example). Earlier versions copied it into place; point that out once.
EXT_MARKER="${STATE_DIR}/external-apps-notice-shown"
if [[ ! -f "$EXT_MARKER" ]]; then
  if grep -qE '^[[:space:]]*allow-external-apps[[:space:]]*=[[:space:]]*true' "${HOME}/.termux/termux.properties" 2>/dev/null; then
    log "note: ~/.termux/termux.properties has allow-external-apps=true (earlier versions seeded it); remove that line and run termux-reload-settings unless an app needs RUN_COMMAND"
  fi
  : > "$EXT_MARKER"
fi

NOW_UTC="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
write_state "updated" "$LOCAL_SHA" "$REMOTE_SHA" "" "" "$NOW_UTC"
log "synced Termux mesh scripts @ ${LOCAL_SHA:0:7}"
echo "Updated Pixel Termux scripts to ${LOCAL_SHA:0:7}."
