#!/usr/bin/env bash
# Build self-contained Universal macOS Soniva.app bundle (Apple Silicon arm64 + Intel x86_64):
# Flutter Universal Metal GPU UI + dual minimal headless jlink JVM engines (runtime-arm64 & runtime-x64)
# + easy one-click "Install Soniva.command" helper inside the DMG.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
UI_DIR="$ROOT_DIR/desktop/ui-flutter"
VERSION="${SONIVA_VERSION:-00.02.000-beta.2}"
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

mkdir -p "$APP_BUNDLE/Contents/Resources/engine" "$APP_BUNDLE/Contents/Resources/bin"
cp "$ROOT_DIR/desktop/build/engine-libs/"*.jar "$APP_BUNDLE/Contents/Resources/engine/"

echo "==> [3.0/6] Compiling Universal macOS CoreAudio 32-bit Float decoder (arm64 + x86_64)..."
MAC_DEC_SRC="$ROOT_DIR/desktop/native/macos/SonivaMacDecoder.swift"
MAC_DEC_OUT="$APP_BUNDLE/Contents/Resources/bin/soniva-mac-dec"
MAC_DEC_TMP="$ROOT_DIR/desktop/build/tmp-mac-dec"
rm -rf "$MAC_DEC_TMP" && mkdir -p "$MAC_DEC_TMP"
swiftc -O -parse-as-library -target arm64-apple-macos12.0 \
    -framework Foundation -framework AudioToolbox \
    "$MAC_DEC_SRC" -o "$MAC_DEC_TMP/soniva-mac-dec-arm64"
swiftc -O -parse-as-library -target x86_64-apple-macos12.0 \
    -framework Foundation -framework AudioToolbox \
    "$MAC_DEC_SRC" -o "$MAC_DEC_TMP/soniva-mac-dec-x86_64"
lipo -create -output "$MAC_DEC_OUT" \
    "$MAC_DEC_TMP/soniva-mac-dec-arm64" \
    "$MAC_DEC_TMP/soniva-mac-dec-x86_64"
chmod +x "$MAC_DEC_OUT"
DEC_ARCHS="$(lipo -archs "$MAC_DEC_OUT")"
echo "Verified Universal decoder architectures: $DEC_ARCHS"
if [[ "$DEC_ARCHS" != *"arm64"* || "$DEC_ARCHS" != *"x86_64"* ]]; then
    echo "ERROR: soniva-mac-dec must be Universal (arm64 + x86_64), got: $DEC_ARCHS" >&2
    exit 1
fi

echo "==> [3.0b/6] Smoke-testing soniva-mac-dec (local M4A, local ADTS AAC + seek + probe, HTTP 206 Range, HTTP streaming)..."
python3 - "$MAC_DEC_OUT" "$MAC_DEC_TMP" <<'PY'
import http.server, math, os, socketserver, struct, subprocess, sys, threading, wave

dec, tmp = sys.argv[1], sys.argv[2]
wav_p = os.path.join(tmp, "tone.wav")
m4a_p = os.path.join(tmp, "tone.m4a")
aac_p = os.path.join(tmp, "tone.aac")

sr = 48000
n_frames = sr * 2 # 2.0 seconds stereo 440Hz sine
with wave.open(wav_p, "wb") as w:
    w.setnchannels(2)
    w.setsampwidth(2)
    w.setframerate(sr)
    samples = bytearray()
    for i in range(n_frames):
        v = int(16000 * math.sin(2.0 * math.pi * 440.0 * i / sr))
        samples += struct.pack("<hh", v, v)
    w.writeframes(samples)

subprocess.run(["afconvert", "-f", "m4af", "-d", "aac", wav_p, m4a_p], check=True)
subprocess.run(["afconvert", "-f", "adts", "-d", "aac", wav_p, aac_p], check=True)

def check_spf2(label, target, start_ms=0, min_frames=24000, use_pipe=True):
    if use_pipe:
        # Mirror Java ProcessBuilder: keep stdin pipe open while reading full decoded PCM stdout
        proc = subprocess.Popen([dec, target, str(start_ms)], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            data = proc.stdout.read()
            err = proc.stderr.read()
            proc.stdin.close()
            rc = proc.wait(timeout=15)
        finally:
            if proc.poll() is None:
                proc.kill()
    else:
        res = subprocess.run([dec, target, str(start_ms)], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
        data, err, rc = res.stdout, res.stderr, res.returncode
    assert rc == 0, f"{label}: rc={rc} stderr={err.decode(errors='replace')}"
    assert len(data) >= 20, f"{label}: short stdout {len(data)} stderr={err.decode(errors='replace')}"
    magic = data[:4]
    assert magic == b"SPF2", f"{label}: bad magic {magic!r}"
    out_sr, out_ch, out_bits, dur_ms = struct.unpack("<ihhq", data[4:20])
    assert out_sr in (44100, 48000), f"{label}: bad sr {out_sr}"
    assert out_ch == 2 and out_bits == 32, f"{label}: bad ch/bits {out_ch}/{out_bits}"
    pcm_bytes = len(data) - 20
    frames = pcm_bytes // (out_ch * 4)
    assert frames >= min_frames, f"{label}: too few frames {frames} (expected >= {min_frames})"
    # Verify non-silent finite float audio past AAC priming delay (2112 frames)
    mid_frame = frames // 2
    sample_count = min(4096, (frames - mid_frame) * out_ch)
    byte_off = 20 + mid_frame * out_ch * 4
    floats = struct.unpack(f"<{sample_count}f", data[byte_off:byte_off + sample_count * 4])
    peak = max(abs(x) for x in floats if math.isfinite(x))
    assert peak > 0.05, f"{label}: audio peak too quiet ({peak})"
    print(f"  PASS {label}: sr={out_sr} ch={out_ch} durMs={dur_ms} frames={frames} peak={peak:.3f}")

# 1) Probe duration
probe = subprocess.run([dec, "--probe", m4a_p], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=10, check=True)
p_ms = int(probe.stdout.decode().strip())
assert 1500 <= p_ms <= 2600, f"probe duration out of range: {p_ms}"
print(f"  PASS --probe m4a: {p_ms}ms")

# 2) Local M4A (both live stdin pipe & DEVNULL) & Local ADTS AAC (with seek!)
check_spf2("local M4A (pipe)", m4a_p, 0, min_frames=80000, use_pipe=True)
check_spf2("local M4A (devnull)", m4a_p, 0, min_frames=80000, use_pipe=False)
check_spf2("local ADTS AAC", aac_p, 0, min_frames=80000)
check_spf2("local ADTS AAC seek 500ms", aac_p, 500, min_frames=50000)

# 3) Local HTTP server (Range 206 M4A + unbounded streaming ADTS AAC)
m4a_bytes = open(m4a_p, "rb").read()
aac_bytes = open(aac_p, "rb").read()

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def do_GET(self):
        if self.path.startswith("/range.m4a"):
            total = len(m4a_bytes)
            rng = self.headers.get("Range")
            if rng and rng.startswith("bytes="):
                s, _, e = rng[6:].partition("-")
                start = int(s) if s else 0
                end = min(int(e), total - 1) if e else total - 1
                chunk = m4a_bytes[start:end + 1]
                self.send_response(206)
                self.send_header("Content-Type", "audio/mp4")
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                self.send_header("Content-Length", str(len(chunk)))
                self.end_headers()
                self.wfile.write(chunk)
            else:
                self.send_response(200)
                self.send_header("Content-Type", "audio/mp4")
                self.send_header("Content-Length", str(total))
                self.end_headers()
                self.wfile.write(m4a_bytes)
        elif self.path.startswith("/stream.aac"):
            self.send_response(200)
            self.send_header("Content-Type", "audio/aac")
            self.end_headers()
            for off in range(0, len(aac_bytes), 4096):
                self.wfile.write(aac_bytes[off:off + 4096])
        else:
            self.send_response(404)
            self.end_headers()

srv = socketserver.TCPServer(("127.0.0.1", 0), Handler)
port = srv.server_address[1]
t = threading.Thread(target=srv.serve_forever, daemon=True)
t.start()
try:
    check_spf2("HTTP 206 Range M4A", f"http://127.0.0.1:{port}/range.m4a", 0, min_frames=80000)
    check_spf2("HTTP streaming ADTS AAC", f"http://127.0.0.1:{port}/stream.aac", 0, min_frames=80000)
finally:
    srv.shutdown()
    srv.server_close()
PY
rm -rf "$MAC_DEC_TMP"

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
