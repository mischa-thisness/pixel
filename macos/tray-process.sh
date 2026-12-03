#!/usr/bin/env bash
# Sourced by macos/PixelApp/build.sh and macos/update.sh (not run on its own).
#
# A deploy must stop only the Pixel menu-bar app. `Pixel mcp` stdio servers that AI clients keep open, and
# `pixel <command>` CLI calls (including the `pixel update` that may have started this deploy), run the same
# binary, so `pkill -x Pixel` would cut them off mid-session. A Pixel process whose first argument is a CLI
# command is left alone; `toggle` is the exception because it falls through to the GUI when no app is running.
# Keep the command list in step with cliCommands in macos/PixelApp/Sources/PixelIpcServer.swift.

# Prints the PIDs (one per line) of running Pixel menu-bar app instances.
pixel_tray_pids() {
  local pids pid _exe first lower
  pids="$(pgrep -x Pixel 2>/dev/null | tr '\n' ',' || true)"
  pids="${pids%,}"
  [[ -n "$pids" ]] || return 0
  { ps -ww -o pid=,args= -p "$pids" 2>/dev/null || true; } | while read -r pid _exe first _; do
    lower="$(printf '%s' "${first:-}" | tr '[:upper:]' '[:lower:]')"
    case "$lower" in
      -h) continue ;;
    esac
    case "${lower#--}" in
      status|mirror|flex|webcam|stop|reconnect|notifications|beam-audio|warp|wake|sleep|lock|desk-presence|update|doctor|mcp|mcp-config|help) continue ;;
    esac
    printf '%s\n' "$pid"
  done
}

# True while a Pixel menu-bar app instance is running.
pixel_tray_running() {
  [[ -n "$(pixel_tray_pids)" ]]
}

# Sends SIGTERM to the Pixel menu-bar app only.
pixel_stop_tray() {
  local pids
  pids="$(pixel_tray_pids)"
  [[ -n "$pids" ]] || return 0
  # shellcheck disable=SC2086 # one PID per word
  kill $pids 2>/dev/null || true
}
