#!/usr/bin/env bash
# Build self-contained Linux x86_64/aarch64 Soniva Desktop bundle (Flutter GPU + Headless JVM Engine).
# Optimized for Arch Linux + Hyprland (Wayland) + NVIDIA GPUs.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
VERSION="${SONIVA_VERSION:-00.02.000-beta.1}"
ARCH="$(uname -m)"
FLUTTER_ARCH="$([[ "$ARCH" == "aarch64" ]] && echo "arm64" || echo "x64")"
STAGE_DIR="$ROOT_DIR/desktop/build/dist/linux-stage/soniva"
OUT_TAR="$ROOT_DIR/desktop/build/dist/Soniva-${VERSION}-linux-${FLUTTER_ARCH}.tar.gz"

echo "==> [1/4] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/4] Building native Flutter Linux desktop UI..."
cd "$UI_DIR"
flutter build linux --release --tree-shake-icons --split-debug-info=build/debug-symbols

echo "==> [3/4] Staging Linux bundle into $STAGE_DIR..."
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/engine" "$STAGE_DIR/share/applications" "$STAGE_DIR/share/icons/hicolor/scalable/apps" "$STAGE_DIR/share/doc/soniva"

cp -a "$UI_DIR/build/linux/$FLUTTER_ARCH/release/bundle/." "$STAGE_DIR/"
chmod +x "$STAGE_DIR/soniva"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$STAGE_DIR/engine/"
cp "$SCRIPT_DIR/soniva.desktop" "$STAGE_DIR/share/applications/soniva.desktop"
cp "$SCRIPT_DIR/hyprland-soniva.conf" "$STAGE_DIR/share/doc/soniva/hyprland-soniva.conf"
cp "$SCRIPT_DIR/app.soniva.desktop.svg" "$STAGE_DIR/share/icons/hicolor/scalable/apps/app.soniva.desktop.svg"

if [[ "${BUNDLE_JRE:-1}" == "1" ]] && command -v jlink >/dev/null 2>&1; then
    echo "==> [3.5/4] Creating minimal headless jlink runtime..."
    jlink \
        --add-modules java.base,java.logging,java.desktop,jdk.httpserver,jdk.crypto.ec \
        --strip-debug \
        --no-header-files \
        --no-man-pages \
        --compress=zip-9 \
        --output "$STAGE_DIR/runtime"
    rm -f "$STAGE_DIR/runtime/lib/jrt-fs.jar" \
          "$STAGE_DIR/runtime/bin/keytool" \
          "$STAGE_DIR/runtime/bin/jwebserver" \
          "$STAGE_DIR/runtime/lib/libsplashscreen.so"
fi

echo "==> [4/4] Archiving $OUT_TAR..."
mkdir -p "$(dirname "$OUT_TAR")"
tar -C "$(dirname "$STAGE_DIR")" -czf "$OUT_TAR" soniva
echo "Done: $OUT_TAR ($(du -h "$OUT_TAR" | cut -f1))"
