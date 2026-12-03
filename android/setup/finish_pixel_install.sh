#!/usr/bin/env bash
# Run this once with your Pixel 10 Pro XL screen UNLOCKED to finish installing the 3 APKs
# that Google Play Protect held behind the lockscreen (Termux, Termux:Boot, Mobilerun Portal),
# allow Restricted Settings for the sideloaded apps that need them, and apply the Doze whitelist
# (Termux, Tasker and Tailscale only; PIXEL_DOZE_EXEMPT_PACKAGES adds more).
#
# Sensitive notification content (one-time codes) is NOT opened to any app by default. To grant
# RECEIVE_SENSITIVE_NOTIFICATIONS to specific notification-listener apps, list them explicitly:
#   PIXEL_SENSITIVE_NOTIFICATION_PACKAGES="com.termux.api" ./finish_pixel_install.sh
# To revoke a grant made by an earlier version of this script:
#   adb shell cmd appops set --user 0 <package> RECEIVE_SENSITIVE_NOTIFICATIONS default
#
# APKs are installed only when their SHA-256 matches a line in SHA256SUMS next to them (the
# `sha256sum` / `shasum -a 256` format: "<64 hex>  <file name>"). Copy each hash from the publisher
# (the F-Droid package page for Termux and Termux:Boot, the GitHub release for Mobilerun Portal),
# never from a hash you computed over the file you downloaded. An APK without a matching line is skipped.
#   PIXEL_APK_DIR=/path/to/apks ./finish_pixel_install.sh      (default: ~/pixel-10-pro-setup/apks)
set -euo pipefail
export PATH="/opt/homebrew/bin:$PATH"
cd "${PIXEL_APK_DIR:-$HOME/pixel-10-pro-setup/apks}"

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{print $1}'
  else shasum -a 256 "$1" | awk '{print $1}'; fi
}

# Prints the pinned SHA-256 for a file name from SHA256SUMS (lower-case), or nothing.
pinned_sha256() {
  [[ -f SHA256SUMS ]] || return 0
  awk -v f="$1" '{ name = $2; sub(/^\*/, "", name); if (name == f && length($1) == 64 && $1 ~ /^[0-9A-Fa-f]+$/) { print tolower($1); exit } }' SHA256SUMS
}

for apk in \
  com.termux_fdroid_1002.apk \
  com.termux.boot_fdroid_1000.apk \
  mobilerun-portal-v0.8.2.apk; do
  if [[ -f "$apk" ]]; then
    want="$(pinned_sha256 "$apk")"
    if [[ -z "$want" ]]; then
      echo "==> Skipping $apk: no SHA-256 for it in $(pwd)/SHA256SUMS (see the header of this script)." >&2
      continue
    fi
    got="$(sha256_of "$apk" | tr 'A-F' 'a-f')"
    if [[ "$got" != "$want" ]]; then
      echo "==> Skipping $apk: SHA-256 $got does not match the pinned $want. Re-download it." >&2
      continue
    fi
    echo "==> Installing $apk (SHA-256 verified; approve Play Protect dialog on Pixel screen if prompted)..."
    adb install -r --no-streaming "$apk"
  fi
done

installed() { adb shell pm list packages | grep -qx "package:$1"; }

# Android 17 Restricted Settings: only sideloaded apps that must be granted an accessibility or
# notification-listener service need it.
#   com.termux.api         - notification listener behind termux-notification-list
#   com.mobilerun.portal   - accessibility service the Portal clipboard/UI bridge runs on
#   org.kde.kdeconnect_tp  - notification listener for KDE Connect notification sync (F-Droid build)
for pkg in com.termux.api com.mobilerun.portal org.kde.kdeconnect_tp; do
  if installed "$pkg"; then
    adb shell appops set "$pkg" ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true
  fi
done

# Sensitive notifications (one-time codes, message bodies): opt-in, explicit package names only.
pkg_re='^[A-Za-z0-9_]+([.][A-Za-z0-9_]+)+$'
for pkg in ${PIXEL_SENSITIVE_NOTIFICATION_PACKAGES:-}; do
  if [[ ! "$pkg" =~ $pkg_re ]]; then
    echo "==> Skipping invalid package name: $pkg" >&2
    continue
  fi
  if installed "$pkg"; then
    echo "==> Granting RECEIVE_SENSITIVE_NOTIFICATIONS to $pkg (it can read one-time codes)"
    adb shell cmd appops set --user 0 "$pkg" RECEIVE_SENSITIVE_NOTIFICATIONS allow 2>/dev/null || true
  fi
done

# Doze whitelist, kept to the apps that must run in the background: Termux (sshd and the mesh
# scripts; its Termux:API/Boot/Tasker plugins share its user ID), Tasker and Tailscale. Every
# other app keeps normal Doze and App Standby. Add more apps explicitly if you need them:
#   PIXEL_DOZE_EXEMPT_PACKAGES="org.kde.kdeconnect_tp" ./finish_pixel_install.sh
doze_keep="com.termux net.dinglisch.android.taskerm com.tailscale.ipn"
for pkg in ${PIXEL_DOZE_EXEMPT_PACKAGES:-}; do
  if [[ "$pkg" =~ $pkg_re ]]; then
    doze_keep="$doze_keep $pkg"
  else
    echo "==> Skipping invalid package name: $pkg" >&2
  fi
done
for pkg in $doze_keep; do
  if installed "$pkg"; then
    adb shell dumpsys deviceidle whitelist +"$pkg" 2>/dev/null || true
  fi
done

# Earlier versions of this script also exempted these apps from Doze and pinned them to the
# 'active' standby bucket; undo that unless they are listed above. Android re-ranks the standby
# bucket from real usage once it is no longer pinned.
for pkg in \
  com.termux.api \
  com.termux.boot \
  com.termux.tasker \
  com.mobilerun.portal \
  org.kde.kdeconnect_tp \
  moe.shizuku.privileged.api \
  com.google.android.apps.messaging \
  me.kavishdevar.librepods; do
  case " $doze_keep " in *" $pkg "*) continue ;; esac
  if installed "$pkg"; then
    adb shell dumpsys deviceidle whitelist -"$pkg" >/dev/null 2>&1 || true
    adb shell am set-standby-bucket "$pkg" working_set 2>/dev/null || true
  fi
done

if [[ -n "${PIXEL_SENSITIVE_NOTIFICATION_PACKAGES:-}" ]]; then
  echo "==> Done! Reboot your Pixel 10 Pro XL once so NotificationManagerService reloads RECEIVE_SENSITIVE_NOTIFICATIONS."
else
  echo "==> Done! No app was granted sensitive-notification access (set PIXEL_SENSITIVE_NOTIFICATION_PACKAGES to opt in)."
fi
