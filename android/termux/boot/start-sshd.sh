#!/data/data/com.termux/files/usr/bin/sh
# Termux:Boot launcher: starts sshd (and crond when it is installed).
#
# The Termux wake lock is opt-in because it stops the phone from ever deep-sleeping. Without it
# sshd still runs, but may not answer while the phone is dozing. To hold it from boot, set
#   PIXEL_WAKE_LOCK=1
# in ~/.config/pixel-mesh/config.env, or hold it only while charging with a Tasker
# power-connected profile running wake-lock.sh (exit task: wake-unlock.sh).
ENV_FILE="${PIXEL_MESH_ENV:-${HOME}/.config/pixel-mesh/config.env}"
wake="${PIXEL_WAKE_LOCK:-}"
if [ -z "$wake" ] && [ -f "$ENV_FILE" ]; then
  wake="$(grep -E '^[[:space:]]*(export[[:space:]]+)?PIXEL_WAKE_LOCK=' "$ENV_FILE" 2>/dev/null | tail -n 1 |
    sed -e 's/^[^=]*=//' -e 's/[[:space:]]#.*$//' -e "s/[\"'[:space:]]//g")"
fi
case "$wake" in
  1|true|TRUE|yes|on) termux-wake-lock ;;
esac
sshd
command -v crond >/dev/null 2>&1 && crond
