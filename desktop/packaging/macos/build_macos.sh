#!/usr/bin/env bash
# Build self-contained macOS Soniva.app bundle (Flutter Metal GPU UI + minimal headless jlink JVM engine).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
VERSION="${SONIVA_VERSION:-00.01.000-beta.3}"
ARCH_LABEL="$([[ "$(uname -m)" == "arm64" ]] && echo "arm64" || echo "x64")"
APP_BUNDLE="$ROOT_DIR/desktop/build/dist/Soniva.app"
DMG_STAGE="$ROOT_DIR/desktop/build/dist/dmg-stage"
OUT_DMG="$ROOT_DIR/desktop/build/dist/Soniva-${VERSION}-macos-${ARCH_LABEL}.dmg"

echo "==> [1/5] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/5] Building native Flutter macOS app..."
cd "$UI_DIR"
flutter build macos --release --tree-shake-icons --split-debug-info=build/debug-symbols

echo "==> [3/5] Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
mkdir -p "$(dirname "$APP_BUNDLE")"
SRC_APP="$UI_DIR/build/macos/Build/Products/Release/Soniva.app"
[[ -d "$SRC_APP" ]] || SRC_APP="$UI_DIR/build/macos/Build/Products/Release/soniva_ui.app"
cp -a "$SRC_APP" "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/Resources/engine"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$APP_BUNDLE/Contents/Resources/engine/"

if command -v jlink >/dev/null 2>&1; then
    jlink \
        --add-modules java.base,java.logging,java.desktop,jdk.httpserver,jdk.crypto.ec \
        --strip-debug \
        --no-header-files \
        --no-man-pages \
        --compress=zip-9 \
        --output "$APP_BUNDLE/Contents/Resources/runtime"
    rm -f "$APP_BUNDLE/Contents/Resources/runtime/lib/jrt-fs.jar" \
          "$APP_BUNDLE/Contents/Resources/runtime/bin/keytool" \
          "$APP_BUNDLE/Contents/Resources/runtime/bin/jwebserver" \
          "$APP_BUNDLE/Contents/Resources/runtime/lib/libsplashscreen.dylib"
fi

echo "==> [4/5] Re-signing $APP_BUNDLE (ad-hoc with Release entitlements for Apple Silicon compatibility)..."
codesign --force --deep --sign - --entitlements "$UI_DIR/macos/Runner/Release.entitlements" "$APP_BUNDLE"

echo "==> [5/5] Packaging $OUT_DMG..."
rm -rf "$DMG_STAGE" "$OUT_DMG"
mkdir -p "$DMG_STAGE"
cp -a "$APP_BUNDLE" "$DMG_STAGE/Soniva.app"
ln -s /Applications "$DMG_STAGE/Applications"
for attempt in 1 2 3; do
    if hdiutil create -volname "Soniva" -srcfolder "$DMG_STAGE" -ov -format UDZO "$OUT_DMG"; then
        break
    fi
    [[ "$attempt" -eq 3 ]] && exit 1
    sleep 3
done
rm -rf "$DMG_STAGE"
echo "Done: $OUT_DMG ($(du -h "$OUT_DMG" | cut -f1))"
