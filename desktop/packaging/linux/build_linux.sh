#!/usr/bin/env bash
# Build self-contained Linux x86_64/aarch64 Soniva Desktop packages (.tar.gz + Debian/Ubuntu .deb):
# Flutter GPU UI + Headless JVM Engine + minimal jlink JRE.
# Optimized for Arch Linux + Hyprland (Wayland) + NVIDIA GPUs as well as Debian / Ubuntu.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
VERSION="${SONIVA_VERSION:-00.02.000-beta.1}"
ARCH="$(uname -m)"
FLUTTER_ARCH="$([[ "$ARCH" == "aarch64" ]] && echo "arm64" || echo "x64")"
DEB_ARCH="$([[ "$ARCH" == "aarch64" ]] && echo "arm64" || echo "amd64")"
STAGE_DIR="$ROOT_DIR/desktop/build/dist/linux-stage/soniva"
DEB_STAGE="$ROOT_DIR/desktop/build/dist/deb-stage"
OUT_TAR="$ROOT_DIR/desktop/build/dist/Soniva-${VERSION}-linux-${FLUTTER_ARCH}.tar.gz"
OUT_DEB="$ROOT_DIR/desktop/build/dist/Soniva-${VERSION}-linux-${DEB_ARCH}.deb"

echo "==> [1/5] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/5] Building native Flutter Linux desktop UI..."
cd "$UI_DIR"
flutter build linux --release --tree-shake-icons --split-debug-info=build/debug-symbols

echo "==> [3/5] Staging Linux bundle into $STAGE_DIR..."
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/engine" "$STAGE_DIR/share/applications" "$STAGE_DIR/share/icons/hicolor/scalable/apps" "$STAGE_DIR/share/doc/soniva"

cp -a "$UI_DIR/build/linux/$FLUTTER_ARCH/release/bundle/." "$STAGE_DIR/"
chmod +x "$STAGE_DIR/soniva"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$STAGE_DIR/engine/"
cp "$SCRIPT_DIR/soniva.desktop" "$STAGE_DIR/share/applications/soniva.desktop"
cp "$SCRIPT_DIR/hyprland-soniva.conf" "$STAGE_DIR/share/doc/soniva/hyprland-soniva.conf"
cp "$SCRIPT_DIR/app.soniva.desktop.svg" "$STAGE_DIR/share/icons/hicolor/scalable/apps/app.soniva.desktop.svg"

if [[ "${BUNDLE_JRE:-1}" == "1" ]] && command -v jlink >/dev/null 2>&1; then
    echo "==> [3.5/5] Creating minimal headless jlink runtime..."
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

echo "==> [4/5] Archiving $OUT_TAR..."
mkdir -p "$(dirname "$OUT_TAR")"
tar -C "$(dirname "$STAGE_DIR")" -czf "$OUT_TAR" soniva
echo "Done: $OUT_TAR ($(du -h "$OUT_TAR" | cut -f1))"

if command -v dpkg-deb >/dev/null 2>&1; then
    echo "==> [5/5] Packaging Debian/Ubuntu .deb ($OUT_DEB)..."
    rm -rf "$DEB_STAGE" "$OUT_DEB"
    mkdir -p "$DEB_STAGE/DEBIAN" \
             "$DEB_STAGE/usr/bin" \
             "$DEB_STAGE/usr/lib/soniva" \
             "$DEB_STAGE/usr/share/applications" \
             "$DEB_STAGE/usr/share/icons/hicolor/scalable/apps" \
             "$DEB_STAGE/usr/share/doc/soniva"

    # Copy Flutter binary, lib/, data/, engine/, and bundled jlink runtime into /usr/lib/soniva
    cp -a "$STAGE_DIR/." "$DEB_STAGE/usr/lib/soniva/"
    rm -rf "$DEB_STAGE/usr/lib/soniva/share"
    chmod 0755 "$DEB_STAGE/usr/lib/soniva/soniva"
    ln -s /usr/lib/soniva/soniva "$DEB_STAGE/usr/bin/soniva"

    cp "$SCRIPT_DIR/soniva.desktop" "$DEB_STAGE/usr/share/applications/soniva.desktop"
    cp "$SCRIPT_DIR/app.soniva.desktop.svg" "$DEB_STAGE/usr/share/icons/hicolor/scalable/apps/app.soniva.desktop.svg"
    cp "$SCRIPT_DIR/hyprland-soniva.conf" "$DEB_STAGE/usr/share/doc/soniva/hyprland-soniva.conf"
    chmod 0644 "$DEB_STAGE/usr/share/applications/soniva.desktop" \
               "$DEB_STAGE/usr/share/icons/hicolor/scalable/apps/app.soniva.desktop.svg" \
               "$DEB_STAGE/usr/share/doc/soniva/hyprland-soniva.conf"

    # Convert pre-release hyphen (-alpha/-beta/-rc) to Debian tilde (~) so upgrades to final sort cleanly
    DEB_VER="$(echo "$VERSION" | sed -E 's/-(alpha|beta|rc)/~\1/I')"
    INSTALLED_KB="$(du -sk "$DEB_STAGE/usr" | cut -f1)"

    cat <<EOF > "$DEB_STAGE/DEBIAN/control"
Package: soniva-desktop
Version: ${DEB_VER}
Section: sound
Priority: optional
Architecture: ${DEB_ARCH}
Installed-Size: ${INSTALLED_KB}
Maintainer: SuperZero1288 <SuperZero1288@users.noreply.github.com>
Homepage: https://github.com/SuperZero1288/Soniva-Desktop
Depends: libgtk-3-0t64 | libgtk-3-0, libepoxy0, libasound2t64 | libasound2, ffmpeg
Recommends: xdg-desktop-portal, pipewire-alsa | pulseaudio
Description: Native GPU-accelerated desktop client for Soniva
 Soniva Desktop combines a native GPU Flutter interface with a lightweight
 headless 24-bit audio engine for YouTube Music, SoundCloud, local Hi-Res
 playback, DSEE, 10-band EQ, Mix Studio, synced lyrics, and Discord RPC.
EOF

    cat <<'EOF' > "$DEB_STAGE/DEBIAN/postinst"
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF

    cat <<'EOF' > "$DEB_STAGE/DEBIAN/postrm"
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
    chmod 0755 "$DEB_STAGE/DEBIAN/postinst" "$DEB_STAGE/DEBIAN/postrm"

    dpkg-deb --root-owner-group --build "$DEB_STAGE" "$OUT_DEB"
    dpkg-deb --info "$OUT_DEB"
    CONTENTS="$(dpkg-deb --contents "$OUT_DEB")"
    grep -q './usr/bin/soniva' <<< "$CONTENTS"
    grep -q './usr/lib/soniva/soniva' <<< "$CONTENTS"
    grep -q './usr/share/applications/soniva.desktop' <<< "$CONTENTS"
    rm -rf "$DEB_STAGE"
    echo "Done: $OUT_DEB ($(du -h "$OUT_DEB" | cut -f1))"
else
    echo "==> [5/5] Skipping .deb (dpkg-deb not available on this host)"
fi
