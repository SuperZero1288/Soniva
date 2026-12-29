#!/usr/bin/env bash
# Build self-contained macOS Soniva.app bundle (Flutter Metal GPU UI + minimal headless jlink JVM engine).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
APP_BUNDLE="$ROOT_DIR/desktop/build/dist/Soniva.app"

echo "==> [1/3] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/3] Building native Flutter macOS app..."
cd "$UI_DIR"
flutter build macos --release

echo "==> [3/3] Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
cp -a "$UI_DIR/build/macos/Build/Products/Release/soniva_ui.app" "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/Resources/engine"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$APP_BUNDLE/Contents/Resources/engine/"

if command -v jlink >/dev/null 2>&1; then
    jlink \
        --add-modules java.base,java.logging,java.desktop,java.net.http,jdk.httpserver,jdk.crypto.ec,java.management \
        --strip-debug \
        --no-header-files \
        --no-man-pages \
        --compress=zip-6 \
        --output "$APP_BUNDLE/Contents/Resources/runtime"
fi

echo "Done: $APP_BUNDLE"
