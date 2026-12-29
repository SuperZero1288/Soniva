#!/usr/bin/env bash
# Build self-contained macOS Soniva.app bundle (Flutter Metal GPU UI + minimal headless jlink JVM engine).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
APP_BUNDLE="$ROOT_DIR/desktop/build/dist/Soniva.app"

echo "==> [1/4] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/4] Building native Flutter macOS app..."
cd "$UI_DIR"
flutter build macos --release --tree-shake-icons --split-debug-info=build/debug-symbols

echo "==> [3/4] Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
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

echo "==> [4/4] Re-signing $APP_BUNDLE (ad-hoc for Apple Silicon compatibility)..."
codesign --force --deep --sign - "$APP_BUNDLE"
echo "Done: $APP_BUNDLE"
