#!/data/data/com.termux/files/usr/bin/sh
# Termux:Boot launcher: starts sshd (and crond when it is installed).
#
# The Termux wake lock is opt-in because it stops the phone from ever deep-sleeping. Without it
# sshd still runs, but may not answer while the phone is dozing. To hold it from boot, set
#   PIXEL_WAKE_LOCK=1
# in ~/.config/pixel-mesh/config.env, or hold it only while charging with a Tasker
# power-connected profile running wake-lock.sh (exit task: wake-unlock.sh).
#
# sshd listens on every interface (port 8022) unless config.env restricts it:
#   PIXEL_SSHD_LISTEN=100.64.0.10        comma-separated addresses, e.g. the phone's Tailscale IP
#   PIXEL_SSHD_PASSWORD_AUTH=no          key-only logins (put your keys in ~/.ssh/authorized_keys first)
# A listen address that is not up yet at boot (Tailscale starts later) is retried for ~5 minutes.
ENV_FILE="${PIXEL_MESH_ENV:-${HOME}/.config/pixel-mesh/config.env}"

# Value of $1 from the environment, else from config.env (last assignment, quotes and spaces removed).
env_value() {
  eval "val=\${$1:-}"
  if [ -z "$val" ] && [ -f "$ENV_FILE" ]; then
    val="$(grep -E "^[[:space:]]*(export[[:space:]]+)?$1=" "$ENV_FILE" 2>/dev/null | tail -n 1 |
      sed -e 's/^[^=]*=//' -e 's/[[:space:]]#.*$//' -e "s/[\"'[:space:]]//g")"
  fi
  printf '%s' "$val"
}

case "$(env_value PIXEL_WAKE_LOCK)" in
  1|true|TRUE|yes|on) termux-wake-lock ;;
esac
command -v crond >/dev/null 2>&1 && crond

listen="$(env_value PIXEL_SSHD_LISTEN)"
case "$listen" in
  *[!0-9A-Za-z:.%_,-]*)
    echo "start-sshd: ignoring PIXEL_SSHD_LISTEN with unexpected characters; sshd not started" >&2
    exit 1 ;;
esac
set --
for addr in $(printf '%s' "$listen" | tr ',' ' '); do
  set -- "$@" -o "ListenAddress=${addr}"
done
case "$(env_value PIXEL_SSHD_PASSWORD_AUTH)" in
  0|no|false|FALSE|off) set -- "$@" -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no ;;
esac

if [ -z "$listen" ]; then
  sshd "$@"
  exit $?
fi
# sshd exits non-zero when it cannot bind any listen address (the tailnet interface may come up
# after Termux:Boot runs); retry in the background instead of falling back to every interface.
(
  tries=0
  until sshd "$@" 2>/dev/null; do
    tries=$((tries + 1))
    if [ "$tries" -ge 30 ]; then
      echo "start-sshd: could not bind ${listen} after ${tries} attempts; sshd not started" >&2
      exit 1
    fi
    sleep 10
  done
) &
