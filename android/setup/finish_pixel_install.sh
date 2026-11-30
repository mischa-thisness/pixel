#!/usr/bin/env bash
# Run this once with your Pixel 10 Pro XL screen UNLOCKED to finish installing the 3 APKs
# that Google Play Protect held behind the lockscreen (Termux, Termux:Boot, Mobilerun Portal),
# plus apply unredacted OTP & Doze whitelists!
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

# Grant Android 17 Restricted Settings + Unredacted OTP notifications + Doze whitelist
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
  if adb shell pm list packages | grep -qx "package:$pkg"; then
    adb shell appops set "$pkg" ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true
    adb shell cmd appops set --user 0 "$pkg" RECEIVE_SENSITIVE_NOTIFICATIONS allow 2>/dev/null || true
    adb shell dumpsys deviceidle whitelist +"$pkg" 2>/dev/null || true
    adb shell am set-standby-bucket "$pkg" active 2>/dev/null || true
  fi
done

echo "==> Done! Reboot your Pixel 10 Pro XL once so NotificationManagerService reloads RECEIVE_SENSITIVE_NOTIFICATIONS."
