#!/usr/bin/env bash
# Build self-contained macOS Soniva.app bundle (Metal wgpu native Rust UI + minimal headless jlink JVM engine).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-rust"
VERSION="${SONIVA_VERSION:-00.01.000-beta.1}"
APP_BUNDLE="$ROOT_DIR/desktop/build/dist/Soniva.app"

echo "==> [1/3] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/3] Building native Rust + iced (Metal wgpu) UI..."
cd "$UI_DIR"
cargo build --release

echo "==> [3/3] Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/MacOS" "$APP_BUNDLE/Contents/Resources/engine"

cp "$UI_DIR/target/release/soniva-ui" "$APP_BUNDLE/Contents/MacOS/Soniva"
chmod +x "$APP_BUNDLE/Contents/MacOS/Soniva"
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

cat > "$APP_BUNDLE/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleName</key><string>Soniva</string>
    <key>CFBundleDisplayName</key><string>Soniva</string>
    <key>CFBundleIdentifier</key><string>app.soniva.desktop</string>
    <key>CFBundleVersion</key><string>${VERSION}</string>
    <key>CFBundleShortVersionString</key><string>0.1.0</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleExecutable</key><string>Soniva</string>
    <key>LSMinimumSystemVersion</key><string>12.0</string>
    <key>NSHighResolutionCapable</key><true/>
</dict>
</plist>
EOF

echo "Done: $APP_BUNDLE"
