#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
AND_DIR="$ROOT_DIR/android"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
OUT_DIR="$AND_DIR/build"
APK_OUT="$ROOT_DIR/khotaty.apk"
KEYSTORE="${KHOTATY_KEYSTORE:-$HOME/.android/khotaty.keystore}"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR/gen" "$OUT_DIR/classes" "$OUT_DIR/dex" "$OUT_DIR/assets"

# Copy latest web assets into APK bundle
cp "$ROOT_DIR/index.html" "$ROOT_DIR/manifest.json" "$ROOT_DIR/icon-192.png" "$ROOT_DIR/icon-512.png" "$ROOT_DIR/sw.js" "$OUT_DIR/assets/"

# Generate crisp launcher mipmap icons from icon-512.png (if missing)
python3 - "$ROOT_DIR/icon-512.png" "$AND_DIR/res" <<'PY'
import sys, os, zlib, struct
src_path, res_dir = sys.argv[1], sys.argv[2]
sizes = {'mipmap-mdpi': 48, 'mipmap-hdpi': 72, 'mipmap-xhdpi': 96, 'mipmap-xxhdpi': 144, 'mipmap-xxxhdpi': 192}

def make_icon(size, out_path):
    bg = (14, 18, 20, 255)
    card = (22, 29, 33, 255)
    accent = (16, 185, 129, 255)
    accent2 = (52, 211, 153, 255)
    def dist(x1, y1, x2, y2): return ((x1-x2)**2 + (y1-y2)**2)**0.5
    def tri(px, py, ax, ay, bx, by, cx, cy):
        def s(x1, y1, x2, y2, x3, y3): return (x1-x3)*(y2-y3) - (x2-x3)*(y1-y3)
        d1, d2, d3 = s(px,py,ax,ay,bx,by), s(px,py,bx,by,cx,cy), s(px,py,cx,cy,ax,ay)
        return not (((d1<0) or (d2<0) or (d3<0)) and ((d1>0) or (d2>0) or (d3>0)))
    def rr(x, y, x0, y0, x1, y1, r):
        cx = max(x0+r, min(x1-r, x)); cy = max(y0+r, min(y1-r, y))
        return dist(x, y, cx, cy) <= r
    raw = bytearray()
    pad = size * 0.14; rad = size * 0.18; lw = max(2.0, size * 0.08)
    for y in range(size):
        raw.append(0)
        for x in range(size):
            px, py = x+0.5, y+0.5
            col = bg
            if rr(px, py, pad*0.45, pad*0.45, size-pad*0.45, size-pad*0.45, rad):
                col = card
                if not rr(px, py, pad*0.45+size*0.02, pad*0.45+size*0.02, size-pad*0.45-size*0.02, size-pad*0.45-size*0.02, max(1.5, rad-size*0.02)):
                    col = accent
            lx0 = size*0.23
            if rr(px, py, lx0, size*0.29-lw/2, size*0.77, size*0.29+lw/2, lw/2): col = accent2
            elif rr(px, py, lx0, size*0.50-lw/2, size*0.56, size*0.50+lw/2, lw/2): col = accent
            elif rr(px, py, lx0, size*0.71-lw/2, size*0.46, size*0.71+lw/2, lw/2): col = accent
            if tri(px, py, size*0.60, size*0.48, size*0.80, size*0.625, size*0.60, size*0.77): col = accent2
            raw.extend(col)
    def chunk(tag, data): return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag+data) & 0xffffffff)
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as f: f.write(png)

for folder, sz in sizes.items():
    out = os.path.join(res_dir, folder, "ic_launcher.png")
    if not os.path.exists(out):
        make_icon(sz, out)
PY

# 1. Compile Android resources with aapt2
"$BUILD_TOOLS/aapt2" compile --dir "$AND_DIR/res" -o "$OUT_DIR/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT_DIR/unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$AND_DIR/AndroidManifest.xml" \
  -A "$OUT_DIR/assets" \
  --java "$OUT_DIR/gen" \
  "$OUT_DIR/res.zip" \
  --auto-add-overlay

# 2. Compile Java sources (target Java 11 bytecode for d8 compatibility)
find "$AND_DIR/src" "$OUT_DIR/gen" -name "*.java" > "$OUT_DIR/sources.txt"
javac --release 11 -encoding UTF-8 -cp "$PLATFORM" -d "$OUT_DIR/classes" @"$OUT_DIR/sources.txt"

# 3. Dex bytecode with d8
find "$OUT_DIR/classes" -name "*.class" > "$OUT_DIR/classes.txt"
"$BUILD_TOOLS/d8" --lib "$PLATFORM" --min-api 24 --output "$OUT_DIR/dex" $(cat "$OUT_DIR/classes.txt")

# 4. Add classes.dex to APK
(cd "$OUT_DIR/dex" && zip -q "$OUT_DIR/unsigned.apk" classes.dex)

# 5. Zipalign
"$BUILD_TOOLS/zipalign" -f 4 "$OUT_DIR/unsigned.apk" "$OUT_DIR/aligned.apk"

# 6. Create signing keystore if missing (never committed to git)
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias khotaty \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass khotaty123 -keypass khotaty123 \
    -dname "CN=Khotaty, O=Khotaty, C=YE"
fi

# 7. Sign APK (v1 + v2 + v3)
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias khotaty \
  --ks-pass pass:khotaty123 \
  --key-pass pass:khotaty123 \
  --out "$APK_OUT" \
  "$OUT_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$APK_OUT" | head -n 4
ls -lh "$APK_OUT"
