#!/usr/bin/env bash
# Run this once with your Pixel 10 Pro XL screen UNLOCKED to finish installing the 3 APKs
# that Google Play Protect held behind the lockscreen (Termux, Termux:Boot, Mobilerun Portal),
# allow Restricted Settings for the sideloaded apps that need them, and apply the Doze whitelist.
#
# Sensitive notification content (one-time codes) is NOT opened to any app by default. To grant
# RECEIVE_SENSITIVE_NOTIFICATIONS to specific notification-listener apps, list them explicitly:
#   PIXEL_SENSITIVE_NOTIFICATION_PACKAGES="com.termux.api" ./finish_pixel_install.sh
# To revoke a grant made by an earlier version of this script:
#   adb shell cmd appops set --user 0 <package> RECEIVE_SENSITIVE_NOTIFICATIONS default
set -euo pipefail
export PATH="/opt/homebrew/bin:$PATH"
cd "$HOME/pixel-10-pro-setup/apks"

for apk in \
  com.termux_fdroid_1002.apk \
  com.termux.boot_fdroid_1000.apk \
  mobilerun-portal-v0.8.2.apk; do
  if [[ -f "$apk" ]]; then
    echo "==> Installing $apk (approve Play Protect dialog on Pixel screen if prompted)..."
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

# Doze whitelist and active standby bucket for the background bridge apps.
for pkg in \
  com.termux \
  com.termux.api \
  com.termux.boot \
  com.termux.tasker \
  com.mobilerun.portal \
  org.kde.kdeconnect_tp \
  net.dinglisch.android.taskerm \
  moe.shizuku.privileged.api \
  com.tailscale.ipn \
  com.google.android.apps.messaging \
  me.kavishdevar.librepods; do
  if installed "$pkg"; then
    adb shell dumpsys deviceidle whitelist +"$pkg" 2>/dev/null || true
    adb shell am set-standby-bucket "$pkg" active 2>/dev/null || true
  fi
done

if [[ -n "${PIXEL_SENSITIVE_NOTIFICATION_PACKAGES:-}" ]]; then
  echo "==> Done! Reboot your Pixel 10 Pro XL once so NotificationManagerService reloads RECEIVE_SENSITIVE_NOTIFICATIONS."
else
  echo "==> Done! No app was granted sensitive-notification access (set PIXEL_SENSITIVE_NOTIFICATION_PACKAGES to opt in)."
fi
