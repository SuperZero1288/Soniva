#!/usr/bin/env bash
# Build self-contained Linux x86_64/aarch64 Soniva Desktop bundle (Arch/Hyprland/NVIDIA first-class).
# Produces: desktop/build/dist/soniva-<version>-linux-<arch>.tar.gz
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-rust"
VERSION="${SONIVA_VERSION:-00.01.000-beta.1}"
ARCH="$(uname -m)"
STAGE_DIR="$ROOT_DIR/desktop/build/dist/linux-stage/soniva"
OUT_TAR="$ROOT_DIR/desktop/build/dist/soniva-${VERSION}-linux-${ARCH}.tar.gz"

echo "==> [1/4] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/4] Building native Rust + iced (wgpu/Wayland/X11) UI..."
cd "$UI_DIR"
cargo build --release

echo "==> [3/4] Staging Linux bundle into $STAGE_DIR..."
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/engine" "$STAGE_DIR/share/applications" "$STAGE_DIR/share/icons/hicolor/scalable/apps" "$STAGE_DIR/share/doc/soniva"

cp "$UI_DIR/target/release/soniva-ui" "$STAGE_DIR/soniva"
chmod +x "$STAGE_DIR/soniva"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$STAGE_DIR/engine/"
cp "$SCRIPT_DIR/soniva.desktop" "$STAGE_DIR/share/applications/soniva.desktop"
cp "$SCRIPT_DIR/hyprland-soniva.conf" "$STAGE_DIR/share/doc/soniva/hyprland-soniva.conf"
cp "$SCRIPT_DIR/app.soniva.desktop.svg" "$STAGE_DIR/share/icons/hicolor/scalable/apps/app.soniva.desktop.svg"

# Bundle minimal headless jlink JRE when jlink is present (set BUNDLE_JRE=0 to rely on system java-runtime-headless)
if [[ "${BUNDLE_JRE:-1}" == "1" ]] && command -v jlink >/dev/null 2>&1; then
    echo "==> [3.5/4] Creating minimal headless jlink runtime..."
    jlink \
        --add-modules java.base,java.logging,java.desktop,java.net.http,jdk.httpserver,jdk.crypto.ec,java.management \
        --strip-debug \
        --no-header-files \
        --no-man-pages \
        --compress=zip-6 \
        --output "$STAGE_DIR/runtime"
fi

echo "==> [4/4] Archiving $OUT_TAR..."
mkdir -p "$(dirname "$OUT_TAR")"
tar -C "$(dirname "$STAGE_DIR")" -czf "$OUT_TAR" soniva
echo "Done: $OUT_TAR ($(du -h "$OUT_TAR" | cut -f1))"
