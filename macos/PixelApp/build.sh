#!/usr/bin/env bash
set -euo pipefail

STAGE_ONLY=0
DEPLOY_STAGED=0
KEEP_BACKUP=0
UNIVERSAL=0
RECORD_REPO_DIR=1
for arg in "$@"; do
  case "$arg" in
    --stage-only) STAGE_ONLY=1 ;;
    # Deploy the bundle an earlier --stage-only run left in dist/ instead of compiling again (update.sh uses
    # this once the mirror window that deferred an update has closed).
    --deploy-staged) DEPLOY_STAGED=1 ;;
    # Leave Pixel.app.prev in place so update.sh can restore it if the relaunched app fails its health check.
    --keep-backup) KEEP_BACKUP=1 ;;
    # arm64 + x86_64 in one binary (release builds); the default is this Mac's architecture only.
    --universal) UNIVERSAL=1 ;;
    # Do not record this checkout in the bundle (release builds: a download has no checkout to update from).
    --no-repo-dir) RECORD_REPO_DIR=0 ;;
  esac
done

# Signing identity: unset = ad-hoc ("-"). Set PIXEL_CODESIGN_IDENTITY to a "Developer ID Application: ..."
# identity in your keychain for a stable, notarizable signature. Both use the hardened runtime.
CODESIGN_IDENTITY="${PIXEL_CODESIGN_IDENTITY:--}"
SIGN_TIMESTAMP=0
[[ "$CODESIGN_IDENTITY" != "-" ]] && SIGN_TIMESTAMP=1
# Unattended updates do not see PIXEL_CODESIGN_IDENTITY, so a stable local identity (for example a self-signed
# code-signing certificate) can be named on the first line of this file instead. An ad-hoc signature changes on
# every rebuild, and macOS may then forget the app's Local Network and Automation permissions.
IDENTITY_FILE="${HOME}/.config/pixel/codesign-identity"
if [[ -z "${PIXEL_CODESIGN_IDENTITY:-}" && -f "$IDENTITY_FILE" ]]; then
  FILE_IDENTITY="$(head -n 1 "$IDENTITY_FILE" | tr -d '\r' | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
  if [[ -n "$FILE_IDENTITY" ]]; then
    # Not -v: a self-signed certificate that is not marked trusted still signs fine.
    if security find-identity -p codesigning 2>/dev/null | grep -Fq -- "$FILE_IDENTITY"; then
      CODESIGN_IDENTITY="$FILE_IDENTITY"
    else
      echo "!! Signing identity '${FILE_IDENTITY}' from ${IDENTITY_FILE} is not in the keychain; signing ad hoc" >&2
    fi
  fi
fi

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
# pixel_stop_tray: stops the menu-bar app but not `Pixel mcp` stdio servers or CLI calls.
source "${PROJECT_DIR}/../tray-process.sh"
APP_BUNDLE="/Applications/Pixel.app"
BACKUP_BUNDLE="/Applications/Pixel.app.prev"
BUILD_OUT="${PROJECT_DIR}/dist"
STAGED_BUNDLE="${BUILD_OUT}/Pixel.app"
SDK_PATH="$(xcrun --show-sdk-path)"

mkdir -p "$BUILD_OUT"

if [[ "$DEPLOY_STAGED" -eq 1 ]]; then
  if [[ "$STAGE_ONLY" -eq 1 ]]; then
    echo "!! --deploy-staged and --stage-only cannot be combined" >&2
    exit 2
  fi
  if [[ ! -x "${STAGED_BUNDLE}/Contents/MacOS/Pixel" ]]; then
    echo "!! No staged bundle at ${STAGED_BUNDLE}; run build.sh --stage-only first" >&2
    exit 1
  fi
  echo "==> 1-3. Reusing staged bundle ${STAGED_BUNDLE} (--deploy-staged)..."
  codesign --verify --strict --verbose=1 "$STAGED_BUNDLE"
  "${STAGED_BUNDLE}/Contents/MacOS/Pixel" --help >/dev/null
else
# Steps 1-3 compile, sign and verify a new bundle in dist/ (skipped with --deploy-staged).

if [[ "$UNIVERSAL" -eq 1 ]]; then
  ARCHS=(arm64 x86_64)
elif [[ "$(sysctl -n hw.optional.arm64 2>/dev/null || echo 0)" == "1" ]]; then
  ARCHS=(arm64)   # Apple silicon, also from a Rosetta shell
else
  ARCHS=(x86_64)
fi

echo "==> 1. Compiling native ${ARCHS[*]} Pixel.app..."
ARCH_BINARIES=()
for arch in "${ARCHS[@]}"; do
  swiftc -O -whole-module-optimization \
    -target "${arch}-apple-macosx14.0" \
    -sdk "$SDK_PATH" \
    -framework AppKit -framework SwiftUI -framework Combine -framework Foundation -framework Carbon -framework IOKit \
    "${PROJECT_DIR}/Sources/PixelValidation.swift" \
    "${PROJECT_DIR}/Sources/PixelPreflight.swift" \
    "${PROJECT_DIR}/Sources/PixelEngine.swift" \
    "${PROJECT_DIR}/Sources/PixelIpcServer.swift" \
    "${PROJECT_DIR}/Sources/PixelAgentServer.swift" \
    "${PROJECT_DIR}/Sources/PixelMenuUI.swift" \
    "${PROJECT_DIR}/Sources/main.swift" \
    -o "${BUILD_OUT}/Pixel-${arch}"
  ARCH_BINARIES+=("${BUILD_OUT}/Pixel-${arch}")
done
if [[ "${#ARCH_BINARIES[@]}" -gt 1 ]]; then
  lipo -create "${ARCH_BINARIES[@]}" -output "${BUILD_OUT}/Pixel"
else
  cp "${ARCH_BINARIES[0]}" "${BUILD_OUT}/Pixel"
fi
rm -f "${ARCH_BINARIES[@]}"

echo "==> 2. Generating vector AppIcon.icns..."
ICON_TMP="$(mktemp -d)"
ICONSET="${ICON_TMP}/AppIcon.iconset"
mkdir -p "$ICONSET"

swift - "$ICONSET" <<'SWIFT'
import AppKit
import Foundation

let iconsetPath = CommandLine.arguments[1]
let sizes: [(String, Int)] = [
    ("icon_16x16.png", 16), ("icon_16x16@2x.png", 32),
    ("icon_32x32.png", 32), ("icon_32x32@2x.png", 64),
    ("icon_128x128.png", 128), ("icon_128x128@2x.png", 256),
    ("icon_256x256.png", 256), ("icon_256x256@2x.png", 512),
    ("icon_512x512.png", 512), ("icon_512x512@2x.png", 1024),
]

for (name, px) in sizes {
    let s = CGFloat(px)
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px,
                               bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true,
                               isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)

    let rect = NSRect(x: 0, y: 0, width: s, height: s)
    let bg = NSBezierPath(roundedRect: rect.insetBy(dx: s * 0.06, dy: s * 0.06), xRadius: s * 0.22, yRadius: s * 0.22)
    let grad = NSGradient(starting: NSColor(calibratedRed: 0.07, green: 0.18, blue: 0.20, alpha: 1),
                          ending: NSColor(calibratedRed: 0.04, green: 0.09, blue: 0.14, alpha: 1))!
    grad.draw(in: bg, angle: -90)

    NSColor(calibratedRed: 0.22, green: 0.90, blue: 0.72, alpha: 0.4).setStroke()
    bg.lineWidth = max(1, s * 0.02)
    bg.stroke()

    if let sym = NSImage(systemSymbolName: "iphone.gen3.radiowaves.left.and.right", accessibilityDescription: nil) {
        let cfg = NSImage.SymbolConfiguration(pointSize: s * 0.44, weight: .semibold).applying(.preferringMonochrome())
        let mono = sym.withSymbolConfiguration(cfg) ?? sym
        mono.isTemplate = true
        let imgSize = mono.size
        let tinted = NSImage(size: imgSize, flipped: false) { r in
            mono.draw(in: r, from: .zero, operation: .sourceOver, fraction: 1.0)
            NSColor(calibratedRed: 0.28, green: 0.94, blue: 0.76, alpha: 1.0).setFill()
            r.fill(using: .sourceAtop)
            return true
        }
        let dest = NSRect(x: (s - imgSize.width) / 2, y: (s - imgSize.height) / 2, width: imgSize.width, height: imgSize.height)
        tinted.draw(in: dest, from: .zero, operation: .sourceOver, fraction: 1.0)
    }

    NSGraphicsContext.restoreGraphicsState()
    let data = rep.representation(using: .png, properties: [:])!
    try data.write(to: URL(fileURLWithPath: iconsetPath).appendingPathComponent(name))
}
SWIFT

iconutil -c icns "$ICONSET" -o "${BUILD_OUT}/AppIcon.icns"
rm -rf "$ICON_TMP"

echo "==> 3. Staging & signing ${STAGED_BUNDLE} (identity: ${CODESIGN_IDENTITY})..."
rm -rf "$STAGED_BUNDLE"
mkdir -p "${STAGED_BUNDLE}/Contents/MacOS" "${STAGED_BUNDLE}/Contents/Resources"
cp "${BUILD_OUT}/Pixel" "${STAGED_BUNDLE}/Contents/MacOS/Pixel"
cp "${PROJECT_DIR}/Info.plist" "${STAGED_BUNDLE}/Contents/Info.plist"
# Record the checkout this bundle was built from, so the in-app updater and `pixel update` find
# <repo>/macos/update.sh wherever the repo was cloned (the app still applies its owner/permission check).
if [[ "$RECORD_REPO_DIR" -eq 1 ]]; then
  REPO_DIR="$(cd "${PROJECT_DIR}/../.." && pwd -P)"
  plutil -insert PixelRepoDir -string "$REPO_DIR" "${STAGED_BUNDLE}/Contents/Info.plist"
fi
cp "${BUILD_OUT}/AppIcon.icns" "${STAGED_BUNDLE}/Contents/Resources/AppIcon.icns"
# The app's Start at Login and Auto-Update toggles install these templates, the same files
# install-autoupdate.sh uses, so each LaunchAgent is defined only in macos/launchagents/.
cp "${PROJECT_DIR}/../launchagents/us.thisness.pixelapp.plist" \
   "${PROJECT_DIR}/../launchagents/us.thisness.pixel-updater.plist" \
   "${STAGED_BUNDLE}/Contents/Resources/"
chmod +x "${STAGED_BUNDLE}/Contents/MacOS/Pixel"

# Hardened runtime: no DYLD_* injection or unsigned libraries. The entitlements only allow the Apple
# events that the Termux SSH button sends to Terminal through osascript.
SIGN_ARGS=(--force --options runtime --entitlements "${PROJECT_DIR}/Pixel.entitlements" --identifier "us.thisness.pixelapp")
if [[ "$SIGN_TIMESTAMP" -eq 1 ]]; then
  SIGN_ARGS+=(--timestamp)
fi
codesign "${SIGN_ARGS[@]}" --sign "$CODESIGN_IDENTITY" "$STAGED_BUNDLE"
codesign --verify --strict --verbose=1 "$STAGED_BUNDLE"
"${STAGED_BUNDLE}/Contents/MacOS/Pixel" --help >/dev/null
fi

if [[ "$STAGE_ONLY" -eq 1 ]]; then
  echo "==> Staged verified bundle at ${STAGED_BUNDLE} (--stage-only)"
  exit 0
fi

echo "==> 4. Atomically swapping ${APP_BUNDLE}..."
pixel_stop_tray
sleep 0.25

rm -rf "$BACKUP_BUNDLE"
if [[ -d "$APP_BUNDLE" ]]; then
  mv "$APP_BUNDLE" "$BACKUP_BUNDLE"
fi

if ! mv "$STAGED_BUNDLE" "$APP_BUNDLE"; then
  echo "!! Swap failed — rolling back previous Pixel.app" >&2
  if [[ -d "$BACKUP_BUNDLE" ]]; then
    mv "$BACKUP_BUNDLE" "$APP_BUNDLE"
  fi
  exit 1
fi

if ! "${APP_BUNDLE}/Contents/MacOS/Pixel" --help >/dev/null 2>&1; then
  echo "!! Verification failed — rolling back previous Pixel.app" >&2
  rm -rf "$APP_BUNDLE"
  if [[ -d "$BACKUP_BUNDLE" ]]; then
    mv "$BACKUP_BUNDLE" "$APP_BUNDLE"
  fi
  exit 1
fi

if [[ "$KEEP_BACKUP" -eq 0 ]]; then
  rm -rf "$BACKUP_BUNDLE"
fi
mkdir -p "${HOME}/.local/bin"
ln -sf "${APP_BUNDLE}/Contents/MacOS/Pixel" "${HOME}/.local/bin/pixel"
ls -lh "${APP_BUNDLE}/Contents/MacOS/Pixel" "${HOME}/.local/bin/pixel"

# ~/.local/bin is not on the default macOS PATH: say how to add it instead of leaving `pixel` unfound.
case ":${PATH}:" in
  *":${HOME}/.local/bin:"*) ;;
  *)
    echo "==> Note: ${HOME}/.local/bin is not on your PATH, so the 'pixel' command is not found yet. Add it with:"
    echo "      echo 'export PATH=\"\$HOME/.local/bin:\$PATH\"' >> ~/.zprofile && source ~/.zprofile"
    ;;
esac
echo "==> Run 'pixel doctor' to check adb, scrcpy (>= 5.0) and the phone connection."
