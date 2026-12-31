#!/usr/bin/env bash
# Build self-contained Universal macOS Soniva.app bundle (Apple Silicon arm64 + Intel x86_64):
# Flutter Universal Metal GPU UI + dual minimal headless jlink JVM engines (runtime-arm64 & runtime-x64)
# + easy one-click "Install Soniva.command" helper inside the DMG.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
VERSION="${SONIVA_VERSION:-00.02.000-beta.1}"
APP_BUNDLE="$ROOT_DIR/desktop/build/dist/Soniva.app"
DMG_STAGE="$ROOT_DIR/desktop/build/dist/dmg-stage"
TMP_X64_DIR="$ROOT_DIR/desktop/build/tmp-jdk-x64"
OUT_DMG="$ROOT_DIR/desktop/build/dist/Soniva-${VERSION}-macos-universal.dmg"

trim_runtime() {
    local rt="$1"
    rm -f "$rt/lib/jrt-fs.jar" \
          "$rt/bin/keytool" \
          "$rt/bin/jwebserver" \
          "$rt/lib/libsplashscreen.dylib"
}

build_jlink_runtime() {
    local module_path="$1"
    local out_dir="$2"
    rm -rf "$out_dir"
    jlink \
        --module-path "$module_path" \
        --add-modules java.base,java.logging,java.desktop,jdk.httpserver,jdk.crypto.ec \
        --strip-debug \
        --no-header-files \
        --no-man-pages \
        --compress=zip-9 \
        --output "$out_dir"
    trim_runtime "$out_dir"
}

echo "==> [1/6] Building headless JVM engine JARs (:desktop:prepareEngineLibs)..."
cd "$ROOT_DIR"
./gradlew :desktop:prepareEngineLibs --console=plain

echo "==> [2/6] Building native Universal Flutter macOS app..."
cd "$UI_DIR"
flutter build macos --release --tree-shake-icons --split-debug-info=build/debug-symbols

echo "==> [3/6] Assembling Universal $APP_BUNDLE (arm64 + x86_64)..."
rm -rf "$APP_BUNDLE" "$TMP_X64_DIR"
mkdir -p "$(dirname "$APP_BUNDLE")"
SRC_APP="$UI_DIR/build/macos/Build/Products/Release/Soniva.app"
[[ -d "$SRC_APP" ]] || SRC_APP="$UI_DIR/build/macos/Build/Products/Release/soniva_ui.app"
cp -a "$SRC_APP" "$APP_BUNDLE"

MAIN_BIN="$APP_BUNDLE/Contents/MacOS/Soniva"
[[ -f "$MAIN_BIN" ]] || MAIN_BIN="$(find "$APP_BUNDLE/Contents/MacOS" -maxdepth 1 -type f -perm +111 | head -n 1)"
ARCHS="$(lipo -archs "$MAIN_BIN")"
echo "Flutter binary architectures: $ARCHS"
if [[ "$ARCHS" != *"arm64"* || "$ARCHS" != *"x86_64"* ]]; then
    echo "ERROR: Expected Universal macOS binary (arm64 + x86_64), got: $ARCHS" >&2
    exit 1
fi

mkdir -p "$APP_BUNDLE/Contents/Resources/engine"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$APP_BUNDLE/Contents/Resources/engine/"

HOST_ARCH="$(uname -m)"
HOST_JAVA_HOME="$(dirname "$(dirname "$(command -v jlink)")")"

if [[ "$HOST_ARCH" == "arm64" ]]; then
    echo "==> [3.1/6] Linking native Apple Silicon (arm64) headless JRE..."
    build_jlink_runtime "$HOST_JAVA_HOME/jmods" "$APP_BUNDLE/Contents/Resources/runtime-arm64"

    echo "==> [3.2/6] Downloading Adoptium Temurin JDK 21 (macOS x64) for cross-jlink..."
    mkdir -p "$TMP_X64_DIR"
    curl -fsSL --retry 3 --retry-delay 2 \
        "https://api.adoptium.net/v3/binary/latest/21/ga/mac/x64/jdk/hotspot/normal/eclipse" \
        -o "$TMP_X64_DIR/jdk-x64.tar.gz"
    tar -xzf "$TMP_X64_DIR/jdk-x64.tar.gz" -C "$TMP_X64_DIR"
    X64_JMODS="$(find "$TMP_X64_DIR" -maxdepth 4 -type d -name jmods | head -n 1)"
    if [[ -z "$X64_JMODS" || ! -d "$X64_JMODS" ]]; then
        echo "ERROR: Failed to locate x64 jmods after extracting Temurin JDK 21" >&2
        exit 1
    fi
    echo "==> [3.3/6] Cross-linking Intel Mac (x86_64) headless JRE..."
    build_jlink_runtime "$X64_JMODS" "$APP_BUNDLE/Contents/Resources/runtime-x64"
    rm -rf "$TMP_X64_DIR"
else
    echo "==> [3.1/6] Linking native Intel Mac (x86_64) headless JRE..."
    build_jlink_runtime "$HOST_JAVA_HOME/jmods" "$APP_BUNDLE/Contents/Resources/runtime-x64"

    echo "==> [3.2/6] Downloading Adoptium Temurin JDK 21 (macOS arm64) for cross-jlink..."
    mkdir -p "$TMP_X64_DIR"
    curl -fsSL --retry 3 --retry-delay 2 \
        "https://api.adoptium.net/v3/binary/latest/21/ga/mac/aarch64/jdk/hotspot/normal/eclipse" \
        -o "$TMP_X64_DIR/jdk-arm64.tar.gz"
    tar -xzf "$TMP_X64_DIR/jdk-arm64.tar.gz" -C "$TMP_X64_DIR"
    ARM64_JMODS="$(find "$TMP_X64_DIR" -maxdepth 4 -type d -name jmods | head -n 1)"
    if [[ -z "$ARM64_JMODS" || ! -d "$ARM64_JMODS" ]]; then
        echo "ERROR: Failed to locate arm64 jmods after extracting Temurin JDK 21" >&2
        exit 1
    fi
    echo "==> [3.3/6] Cross-linking Apple Silicon (arm64) headless JRE..."
    build_jlink_runtime "$ARM64_JMODS" "$APP_BUNDLE/Contents/Resources/runtime-arm64"
    rm -rf "$TMP_X64_DIR"
fi

# Verify BOTH bundled JRE binaries have exact native Mach-O CPU architectures!
ARM_INFO="$(file "$APP_BUNDLE/Contents/Resources/runtime-arm64/bin/java")"
X64_INFO="$(file "$APP_BUNDLE/Contents/Resources/runtime-x64/bin/java")"
echo "Verified arm64 JRE: $ARM_INFO"
echo "Verified x64   JRE: $X64_INFO"
[[ "$ARM_INFO" == *"arm64"* ]] || { echo "ERROR: runtime-arm64 java is not arm64!" >&2; exit 1; }
[[ "$X64_INFO" == *"x86_64"* ]] || { echo "ERROR: runtime-x64 java is not x86_64!" >&2; exit 1; }

echo "==> [4/6] Re-signing Universal $APP_BUNDLE (ad-hoc with Release entitlements)..."
codesign --force --deep --sign - --entitlements "$UI_DIR/macos/Runner/Release.entitlements" "$APP_BUNDLE"

echo "==> [5/6] Staging Universal DMG with 1-click Install Soniva.command..."
rm -rf "$DMG_STAGE" "$OUT_DMG"
mkdir -p "$DMG_STAGE"
cp -a "$APP_BUNDLE" "$DMG_STAGE/Soniva.app"
ln -s /Applications "$DMG_STAGE/Applications"

cat <<'EOF' > "$DMG_STAGE/Install Soniva.command"
#!/usr/bin/env bash
set -euo pipefail
DMG_DIR="$(cd "$(dirname "$0")" && pwd)"
SRC_APP="$DMG_DIR/Soniva.app"
DEST_APP="/Applications/Soniva.app"

echo "=========================================="
echo "  Soniva Desktop — macOS インストーラー"
echo "=========================================="
if [[ ! -d "$SRC_APP" ]]; then
    echo "エラー: Soniva.app が見つかりませんでした。"
    read -r -p "Enter キーを押して閉じてください..."
    exit 1
fi

echo "1) 実行中の Soniva を終了しています..."
osascript -e 'tell application "Soniva" to quit' >/dev/null 2>&1 || true
sleep 1

echo "2) /Applications/Soniva.app へコピーしています..."
if rm -rf "$DEST_APP" 2>/dev/null && cp -R "$SRC_APP" "$DEST_APP" 2>/dev/null; then
    :
else
    echo "   管理者権限が必要です（Mac のログインパスワードを入力してください）:"
    sudo rm -rf "$DEST_APP"
    sudo cp -R "$SRC_APP" "$DEST_APP"
fi

echo "3) Gatekeeper 検疫属性を解除しています..."
xattr -dr com.apple.quarantine "$DEST_APP" 2>/dev/null || sudo xattr -dr com.apple.quarantine "$DEST_APP" 2>/dev/null || true

if ! command -v ffmpeg >/dev/null 2>&1 && [[ ! -x /opt/homebrew/bin/ffmpeg && ! -x /usr/local/bin/ffmpeg ]]; then
    echo ""
    echo "[ヒント] 音声再生には FFmpeg が必要です。未導入の場合は以下を実行してください:"
    echo "  brew install ffmpeg"
fi

echo ""
echo "インストールが完了しました！ Soniva を起動します..."
open "$DEST_APP"
EOF
chmod +x "$DMG_STAGE/Install Soniva.command"

echo "==> [6/6] Packaging $OUT_DMG..."
for attempt in 1 2 3; do
    if hdiutil create -volname "Soniva" -srcfolder "$DMG_STAGE" -ov -format UDZO "$OUT_DMG"; then
        break
    fi
    [[ "$attempt" -eq 3 ]] && exit 1
    sleep 3
done
rm -rf "$DMG_STAGE"
echo "Done: $OUT_DMG ($(du -h "$OUT_DMG" | cut -f1))"
