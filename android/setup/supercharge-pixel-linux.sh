#!/usr/bin/env bash
# ==============================================================================
# Android 17 AVF Debian Linux Terminal — Sovereign Dev & Agent Supercharger
# ==============================================================================
# Run inside Android 17's native Linux Terminal app (com.android.virtualization.terminal):
#   bash /mnt/shared/Download/supercharge-pixel-linux.sh
#   (On Android 16 where Downloads is mounted directly: bash /mnt/shared/supercharge-pixel-linux.sh)
#
# Zero secrets or personal details are hardcoded in this script. Optional local
# companion files placed in Android's /sdcard/Download (mounted at /mnt/shared/Download):
#   - pixel-linux-authorized_keys.pub  (SSH public keys to trust)
#   - pixel-linux-env.sh               (Git identity & optional bridge URL)
# ==============================================================================

set -euo pipefail

if [[ -d "/mnt/shared/Download" ]]; then
  SHARED_DIR="/mnt/shared/Download"
elif [[ -d "/mnt/shared" ]]; then
  SHARED_DIR="/mnt/shared"
else
  SHARED_DIR="$HOME/shared"
  mkdir -p "$SHARED_DIR"
fi

log() { printf '\n\033[1;36m[pixel-linux]\033[0m %s\n' "$*"; }

log "Updating apt packages & installing modern dev / agent toolchain..."
export DEBIAN_FRONTEND=noninteractive
sudo apt-get update -qq
sudo apt-get install -y -qq \
  git curl wget ca-certificates gnupg unzip jq sqlite3 \
  ripgrep fd-find fzf tmux htop rsync mosh zsh \
  build-essential pkg-config libssl-dev cmake \
  python3 python3-venv python3-pip \
  nodejs npm \
  openssh-server zstd

# Symlink fd-find -> fd if needed
mkdir -p "$HOME/.local/bin" "$HOME/bin" "$HOME/projects"
if command -v fdfind >/dev/null 2>&1 && ! command -v fd >/dev/null 2>&1; then
  ln -sf "$(command -v fdfind)" "$HOME/.local/bin/fd"
fi

# Link Android shared storage for instant file exchange
if [[ -d "$SHARED_DIR" ]]; then
  ln -sfn "$SHARED_DIR" "$HOME/shared"
  log "Linked ~/shared -> $SHARED_DIR"
fi

# Install uv (fast Python package & virtualenv manager)
if ! command -v uv >/dev/null 2>&1 && [[ ! -x "$HOME/.local/bin/uv" ]]; then
  log "Installing uv (Astral)..."
  curl -LsSf https://astral.sh/uv/install.sh | sh
fi

# Configure key-only OpenSSH server on port 2222 (and keep port 22 available)
log "Configuring key-only OpenSSH server (port 2222)..."
mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
touch "$HOME/.ssh/authorized_keys"
chmod 600 "$HOME/.ssh/authorized_keys"

PUB_CANDIDATES=(
  "$SHARED_DIR/pixel-linux-authorized_keys.pub"
  "$SHARED_DIR/Download/pixel-linux-authorized_keys.pub"
)
for pubfile in "${PUB_CANDIDATES[@]}"; do
  if [[ -f "$pubfile" ]]; then
    while IFS= read -r keyline; do
      [[ -z "$keyline" || "$keyline" == \#* ]] && continue
      grep -qxF "$keyline" "$HOME/.ssh/authorized_keys" || echo "$keyline" >> "$HOME/.ssh/authorized_keys"
    done < "$pubfile"
    log "Imported SSH public keys from $pubfile"
  fi
done

sudo mkdir -p /etc/ssh/sshd_config.d
sudo tee /etc/ssh/sshd_config.d/99-pixel-linux.conf >/dev/null <<'EOF'
Port 2222
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
ClientAliveInterval 30
ClientAliveCountMax 4
EOF

sudo ssh-keygen -A >/dev/null 2>&1 || true
if command -v systemctl >/dev/null 2>&1 && systemctl is-system-running >/dev/null 2>&1; then
  sudo systemctl enable --now ssh >/dev/null 2>&1 || sudo service ssh restart || true
else
  sudo service ssh restart >/dev/null 2>&1 || sudo /usr/sbin/sshd || true
fi

# Install Tailscale (native or userspace fallback inside pKVM)
if ! command -v tailscale >/dev/null 2>&1; then
  log "Installing Tailscale..."
  curl -fsSL https://tailscale.com/install.sh | sh
fi

cat > "$HOME/bin/ts-up" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
HOSTNAME_ARG="${1:-m-pixel-linux}"
if [[ -c /dev/net/tun ]]; then
  echo "[ts-up] Kernel TUN available — starting native tailscaled..."
  sudo systemctl enable --now tailscaled >/dev/null 2>&1 || (sudo tailscaled --state=/var/lib/tailscale/tailscaled.state >/tmp/tailscaled.log 2>&1 &)
  sleep 2
  sudo tailscale up --hostname="$HOSTNAME_ARG" --ssh
else
  echo "[ts-up] No /dev/net/tun — starting userspace tailscaled (SOCKS5/HTTP :1055)..."
  mkdir -p "$HOME/.local/state/tailscale"
  pkill -f "tailscaled --tun=userspace-networking" 2>/dev/null || true
  nohup tailscaled \
    --tun=userspace-networking \
    --state="$HOME/.local/state/tailscale/tailscaled.state" \
    --socket="$HOME/.local/state/tailscale/tailscaled.sock" \
    --socks5-server=127.0.0.1:1055 \
    --outbound-http-proxy-listen=127.0.0.1:1055 \
    >"$HOME/.local/state/tailscale/tailscaled.log" 2>&1 &
  sleep 2
  tailscale --socket="$HOME/.local/state/tailscale/tailscaled.sock" up --hostname="$HOSTNAME_ARG" --ssh
fi
EOF
chmod +x "$HOME/bin/ts-up"

# Install pixel-bridge CLI helper for calling the Android host Homelab (:1822) API
cat > "$HOME/bin/pixel-bridge" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
ENV_FILE="$HOME/.config/pixel-linux/bridge.env"
[[ -f "$ENV_FILE" ]] && source "$ENV_FILE"
BRIDGE_URL="${PIXEL_BRIDGE_URL:-http://127.0.0.1:1822}"
BRIDGE_TOKEN="${PIXEL_BRIDGE_TOKEN:-}"
if [[ -z "$BRIDGE_TOKEN" ]]; then
  echo "Set PIXEL_BRIDGE_TOKEN in $ENV_FILE to authenticate with Homelab :1822" >&2
  exit 1
fi
CMD="${1:-status}"
shift || true
case "$CMD" in
  status)
    curl -fsS -H "Authorization: Bearer $BRIDGE_TOKEN" "$BRIDGE_URL/status" | jq .
    ;;
  shizuku)
    curl -fsS -H "Authorization: Bearer $BRIDGE_TOKEN" "$BRIDGE_URL/shizuku/status" | jq .
    ;;
  agy)
    PROMPT="$*"
    jq -n --arg p "$PROMPT" '{prompt:$p,timeout_s:120}' | \
      curl -fsS -X POST -H "Authorization: Bearer $BRIDGE_TOKEN" -H "Content-Type: application/json" \
        -d @- "$BRIDGE_URL/agy/prompt" | jq -r '.stdout // .error // .'
    ;;
  notify)
    TITLE="${1:-Pixel Linux}"
    BODY="${2:-Task completed}"
    jq -n --arg t "$TITLE" --arg b "$BODY" '{title:$t,body:$b}' | \
      curl -fsS -X POST -H "Authorization: Bearer $BRIDGE_TOKEN" -H "Content-Type: application/json" \
        -d @- "$BRIDGE_URL/notify" | jq .
    ;;
  *)
    echo "Usage: pixel-bridge {status|shizuku|agy <prompt>|notify <title> <body>}" >&2
    exit 2
    ;;
esac
EOF
chmod +x "$HOME/bin/pixel-bridge"

# Install Offline Field AI helpers (Ollama ARM64 + whisper.cpp NEON)
log "Configuring 100% Offline Field AI helpers (Ollama + whisper.cpp)..."
if ! command -v ollama >/dev/null 2>&1; then
  log "Installing Ollama (linux/arm64)..."
  curl -fsSL https://ollama.com/install.sh | sh || echo "[warn] ollama install skipped; retry with offline-ai-setup"
fi

# Bind Ollama to 0.0.0.0:11434 so Android host apps (e.g. Homelab Antigravity Offline AI)
# can reach the local VM over the private AVF TAP link or Terminal port forwarding.
if command -v systemctl >/dev/null 2>&1 && [[ -d /etc/systemd/system ]]; then
  sudo mkdir -p /etc/systemd/system/ollama.service.d
  sudo tee /etc/systemd/system/ollama.service.d/override.conf >/dev/null <<'EOF'
[Service]
Environment="OLLAMA_HOST=0.0.0.0:11434"
EOF
  sudo systemctl daemon-reload >/dev/null 2>&1 || true
  sudo systemctl enable --now ollama >/dev/null 2>&1 || true
  sudo systemctl restart ollama >/dev/null 2>&1 || true
fi

# Record current private AVF TAP IP in shared storage for zero-config Android host discovery
VM_IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
if [[ -n "$VM_IP" && -d "$SHARED_DIR" ]]; then
  printf '%s\n' "$VM_IP" > "$SHARED_DIR/.pixel-linux-ip" 2>/dev/null || true
fi

cat > "$HOME/bin/offline-ai-setup" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
MEM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
echo "[offline-ai] Detected Debian VM RAM: ${MEM_MB} MB"
if ! command -v ollama >/dev/null 2>&1; then
  curl -fsSL https://ollama.com/install.sh | sh
fi
if ! pgrep -x ollama >/dev/null 2>&1; then
  OLLAMA_HOST=0.0.0.0:11434 nohup ollama serve >/tmp/ollama.log 2>&1 &
  sleep 3
fi
# Pick model sized safely for current VM RAM (bump VM RAM in Terminal Settings -> Memory to 4GB+ for 3B)
if (( MEM_MB >= 3200 )); then
  MODEL="${1:-qwen2.5:3b}"
elif (( MEM_MB >= 1800 )); then
  MODEL="${1:-llama3.2:1b}"
else
  MODEL="${1:-qwen2.5:0.5b}"
fi
echo "[offline-ai] Pulling offline model: $MODEL ..."
ollama pull "$MODEL"

# Build whisper.cpp with ARM64 NEON for 100% offline speech-to-text field notes
if [[ ! -x "$HOME/.local/bin/whisper-cli" ]]; then
  echo "[offline-ai] Building whisper.cpp (ARM64 NEON)..."
  mkdir -p "$HOME/src" "$HOME/.local/share/whisper"
  if [[ ! -d "$HOME/src/whisper.cpp" ]]; then
    git clone --depth 1 https://github.com/ggml-org/whisper.cpp.git "$HOME/src/whisper.cpp"
  fi
  BUILD_JOBS=2
  if (( MEM_MB >= 2400 )); then
    BUILD_JOBS="$(nproc)"
  fi
  cmake -S "$HOME/src/whisper.cpp" -B "$HOME/src/whisper.cpp/build" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF
  cmake --build "$HOME/src/whisper.cpp/build" --target whisper-cli -j"$BUILD_JOBS"
  cp "$HOME/src/whisper.cpp/build/bin/whisper-cli" "$HOME/.local/bin/whisper-cli"
  if [[ ! -f "$HOME/.local/share/whisper/ggml-tiny.en.bin" ]]; then
    curl -fsSL -o "$HOME/.local/share/whisper/ggml-tiny.en.bin" \
      https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin
  fi
fi
echo "[offline-ai] Ready! Run: offline-ai 'summarize trail notes' or offline-transcribe audio.wav"
EOF
chmod +x "$HOME/bin/offline-ai-setup"

cat > "$HOME/bin/offline-ai" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
if ! pgrep -x ollama >/dev/null 2>&1; then
  OLLAMA_HOST=0.0.0.0:11434 nohup ollama serve >/tmp/ollama.log 2>&1 &
  sleep 2
fi
MODEL="${OFFLINE_AI_MODEL:-$(ollama list 2>/dev/null | awk 'NR==2{print $1}')}"
MODEL="${MODEL:-qwen2.5:0.5b}"
ollama run "$MODEL" "$*"
EOF
chmod +x "$HOME/bin/offline-ai"

cat > "$HOME/bin/offline-transcribe" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
AUDIO="${1:?Usage: offline-transcribe <16khz-wav-file>}"
MODEL="${WHISPER_MODEL:-$HOME/.local/share/whisper/ggml-tiny.en.bin}"
"$HOME/.local/bin/whisper-cli" -m "$MODEL" -f "$AUDIO" --no-timestamps
EOF
chmod +x "$HOME/bin/offline-transcribe"

# Load optional local user environment (Git identity, non-secret preferences)
mkdir -p "$HOME/.config/pixel-linux"
ENV_CANDIDATES=(
  "$SHARED_DIR/pixel-linux-env.sh"
  "$SHARED_DIR/Download/pixel-linux-env.sh"
)
for envf in "${ENV_CANDIDATES[@]}"; do
  if [[ -f "$envf" ]]; then
    cp "$envf" "$HOME/.config/pixel-linux/env.sh"
    chmod 600 "$HOME/.config/pixel-linux/env.sh"
    # shellcheck disable=SC1090
    source "$HOME/.config/pixel-linux/env.sh"
    log "Applied environment defaults from $envf"
  fi
done

# Configure tmux and shell PATH cleanly
cat > "$HOME/.tmux.conf" <<'EOF'
set -g mouse on
set -g history-limit 50000
set -g base-index 1
setw -g pane-base-index 1
set -g status-style "bg=#12151c,fg=#c8d3f5"
EOF

if ! grep -q '# pixel-linux-supercharge' "$HOME/.bashrc" 2>/dev/null; then
  cat >> "$HOME/.bashrc" <<'EOF'

# pixel-linux-supercharge
export PATH="$HOME/.local/bin:$HOME/bin:$PATH"
[[ -f "$HOME/.config/pixel-linux/env.sh" ]] && source "$HOME/.config/pixel-linux/env.sh"
alias ll='ls -lah'
alias gs='git status -sb'
EOF
fi

log "Supercharge complete!"
echo "  User:     $(whoami)@$(hostname)"
echo "  IP:       $(hostname -I 2>/dev/null | xargs || echo 'local')"
echo "  SSH:      port 2222 (key-only; enable Port 2222 in Terminal -> Settings -> Port forwarding)"
echo "  Shared:   ~/shared -> $SHARED_DIR"
echo "  Tools:    python3 $(python3 --version | awk '{print $2}'), node $(node -v 2>/dev/null || echo n/a), uv $("$HOME/.local/bin/uv" --version 2>/dev/null || echo n/a), rg, fd, tmux, fzf"
echo "  Next:     Run 'ts-up m-pixel-linux' to connect this Debian VM directly to your tailnet!"
