#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK_JAR="${ANDROID_JAR:-$ROOT/sdk/android.jar}"
BUILD="$ROOT/build"
OUT_APK="$ROOT/MarsrutStudiyasi.apk"
KEYSTORE="$ROOT/marsrut-release.jks"

if [ ! -f "$SDK_JAR" ] && [ -n "${ANDROID_HOME:-}" ] && [ -f "$ANDROID_HOME/platforms/android-34/android.jar" ]; then
  SDK_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
fi

if [ ! -f "$SDK_JAR" ]; then
  echo "[0/6] Downloading Android 34 platform android.jar..."
  mkdir -p "$ROOT/sdk"
  curl -fsSL "https://dl.google.com/android/repository/platform-34-ext7_r02.zip" -o "$ROOT/sdk/platform.zip"
  python3 - "$ROOT/sdk/platform.zip" "$SDK_JAR" <<'PY'
import sys, zipfile, shutil
with zipfile.ZipFile(sys.argv[1]) as z:
    target = [n for n in z.namelist() if n.endswith("/android.jar")][0]
    with z.open(target) as src, open(sys.argv[2], "wb") as dst:
        shutil.copyfileobj(src, dst)
PY
  rm -f "$ROOT/sdk/platform.zip"
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "[1/6] Compiling resources with aapt2..."
aapt2 compile --dir "$ROOT/res" -o "$BUILD/res.zip"

echo "[2/6] Linking APK resources..."
aapt2 link \
  -o "$BUILD/base.apk" \
  -I "$SDK_JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  "$BUILD/res.zip"

KOTLIN_STDLIB="${KOTLIN_STDLIB:-}"
if [ -z "$KOTLIN_STDLIB" ] || [ ! -f "$KOTLIN_STDLIB" ]; then
  KOTLINC_BIN="$(command -v kotlinc || true)"
  if [ -n "$KOTLINC_BIN" ]; then
    CAND="$(cd "$(dirname "$KOTLINC_BIN")/.." && pwd)/lib/kotlin-stdlib.jar"
    [ -f "$CAND" ] && KOTLIN_STDLIB="$CAND"
  fi
fi
if [ -z "$KOTLIN_STDLIB" ] || [ ! -f "$KOTLIN_STDLIB" ]; then
  KOTLIN_STDLIB="/data/data/com.termux/files/usr/opt/kotlin/lib/kotlin-stdlib.jar"
fi
if [ ! -f "$KOTLIN_STDLIB" ]; then
  echo "ERROR: kotlin-stdlib.jar tapılmadı. Termux-da 'pkg install kotlin' icra edin." >&2
  exit 1
fi

echo "[3/6] Compiling R.java and Pure Kotlin sources..."
javac \
  -source 11 -target 11 \
  -Xlint:-options \
  -cp "$SDK_JAR" \
  -d "$BUILD/classes" \
  $(find "$BUILD/gen" -name "*.java")

kotlinc \
  -J-Xmx768m \
  -jvm-target 11 \
  -cp "$SDK_JAR:$BUILD/classes" \
  -d "$BUILD/classes" \
  $(find "$ROOT/src" -name "*.kt")

echo "[4/6] Dexing bytecode + kotlin-stdlib with d8..."
d8 \
  --lib "$SDK_JAR" \
  --min-api 24 \
  --release \
  --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name "*.class") \
  "$KOTLIN_STDLIB"

echo "[5/6] Packaging DEX files and 4-byte aligning stored entries..."
python3 - "$BUILD/base.apk" "$BUILD/dex" "$BUILD/aligned.apk" <<'PY'
import sys, zipfile, struct, zlib, os, glob

base_apk, dex_dir, out_apk = sys.argv[1], sys.argv[2], sys.argv[3]

entries = []
with zipfile.ZipFile(base_apk, 'r') as zin:
    for info in zin.infolist():
        data = zin.read(info.filename)
        if info.filename == 'resources.arsc':
            compress = zipfile.ZIP_STORED
        else:
            compress = info.compress_type
        entries.append((info.filename, data, compress))

dex_files = sorted(glob.glob(os.path.join(dex_dir, 'classes*.dex')))
assert dex_files, f"No classes*.dex found in {dex_dir}"
for df in dex_files:
    with open(df, 'rb') as f:
        entries.append((os.path.basename(df), f.read(), zipfile.ZIP_STORED))

dos_time = 0x0821  # 01:01:02
dos_date = 0x0221  # 1981-01-01

offset = 0
central_dir = []
with open(out_apk, 'wb') as out:
    for name, raw_data, compress in entries:
        name_bytes = name.encode('utf-8')
        crc = zlib.crc32(raw_data) & 0xffffffff
        uncomp_size = len(raw_data)
        if compress == zipfile.ZIP_DEFLATED:
            comp_obj = zlib.compressobj(9, zlib.DEFLATED, -zlib.MAX_WBITS)
            payload = comp_obj.compress(raw_data) + comp_obj.flush()
            method = 8
        else:
            payload = raw_data
            method = 0
        comp_size = len(payload)

        local_hdr_len = 30 + len(name_bytes)
        extra = b''
        if method == 0:
            rem = (offset + local_hdr_len) % 4
            if rem != 0:
                extra = b'\x00' * (4 - rem)

        flags = 0x0800
        local_hdr = struct.pack(
            '<IHHHHHIIIHH',
            0x04034b50, 20, flags, method, dos_time, dos_date,
            crc, comp_size, uncomp_size, len(name_bytes), len(extra)
        )
        out.write(local_hdr)
        out.write(name_bytes)
        out.write(extra)
        data_offset = offset + len(local_hdr) + len(name_bytes) + len(extra)
        if method == 0:
            assert data_offset % 4 == 0, f"Unaligned stored entry {name}: {data_offset}"
        out.write(payload)

        cd_hdr = struct.pack(
            '<IHHHHHHIIIHHHHHII',
            0x02014b50, 20, 20, flags, method, dos_time, dos_date,
            crc, comp_size, uncomp_size, len(name_bytes), 0, 0,
            0, 0, 0, offset
        )
        central_dir.append(cd_hdr + name_bytes)
        offset = data_offset + comp_size

    cd_offset = offset
    cd_data = b''.join(central_dir)
    out.write(cd_data)
    eocd = struct.pack(
        '<IHHHHIIH',
        0x06054b50, 0, 0, len(central_dir), len(central_dir),
        len(cd_data), cd_offset, 0
    )
    out.write(eocd)
print(f"Packaged aligned APK ({len(entries)} entries)")
PY

if [ ! -f "$KEYSTORE" ]; then
  echo "[6/6] Generating signing keystore..."
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android123 \
    -keypass android123 \
    -alias marsrut \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Marsrut Studiyasi, O=Marsrut, C=AZ" >/dev/null 2>&1
fi

echo "[6/6] Signing APK..."
apksigner sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android123 \
  --key-pass pass:android123 \
  --ks-key-alias marsrut \
  --out "$OUT_APK" \
  "$BUILD/aligned.apk"

apksigner verify --verbose "$OUT_APK"
ls -lh "$OUT_APK"
