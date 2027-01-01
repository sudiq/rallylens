#!/usr/bin/env bash
# Builds RallyLens without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Set ANDROID_HOME to an SDK with platforms/android-34 and build-tools/34.0.0.
set -euo pipefail
cd "$(dirname "$0")"

# This tree carries the pose detector, which needs the ML Kit dependency to
# compile and to run. Gradle is the build that bundles it; this script would
# produce an APK with the switch but no model behind it.
if [ -f java/com/sudiq/rallylens/PoseScanner.java ]; then
  echo "This tree needs Gradle: RALLYLENS_STOREPASS=... gradle assembleRelease" >&2
  echo "build.sh is kept for the plain line without the pose dependency." >&2
  exit 2
fi

: "${ANDROID_HOME:=/tmp/toolchain/sdk}"
: "${JAVA_HOME:=$(ls -d /tmp/toolchain/dl/jdk-17* | head -1)}"
BT="$ANDROID_HOME/build-tools/34.0.0"
PLATFORM="$ANDROID_HOME/platforms/android-34/android.jar"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

rm -rf build
mkdir -p build/gen build/classes build/dex

echo "[1/8] icon"
mkdir -p res/drawable
python3 - <<'PY2'
import zlib, struct
W = H = 192
rows = []
for y in range(H):
    row = []
    for x in range(W):
        dx, dy = x - 96, y - 96
        d = (dx * dx + dy * dy) ** 0.5
        row.append((198, 255, 0, 255) if d < 62 else (20, 20, 20, 255))
    rows.append(row)
raw = b''.join(b'\x00' + b''.join(struct.pack('BBBB', *p) for p in row) for row in rows)
def chunk(t, d):
    return struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xffffffff)
png = (b'\x89PNG\r\n\x1a\n'
       + chunk(b'IHDR', struct.pack('>IIBBBBB', W, H, 8, 6, 0, 0, 0))
       + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b''))
open('res/drawable/ic_launcher.png', 'wb').write(png)
PY2

echo "[2/8] resources"
"$BT/aapt2" compile --dir res -o build/res.zip
# Gradle owns the namespace now, so the manifest no longer carries a package
# attribute. aapt2 still needs one, so put it back into a build copy.
python3 - build/AndroidManifest.xml <<'PYM'
import sys
s = open('AndroidManifest.xml').read()
s = s.replace('<manifest', '<manifest package="com.sudiq.rallylens"', 1)
open(sys.argv[1], 'w').write(s)
PYM

"$BT/aapt2" link -o build/unsigned.apk -I "$PLATFORM" \
    --manifest build/AndroidManifest.xml -R build/res.zip \
    --java build/gen --min-sdk-version 26 --target-sdk-version 34 \
    --version-code 23 --version-name 0.4.5 --auto-add-overlay

echo "[3/8] javac"
find java build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options -classpath "$PLATFORM" \
    -d build/classes @build/sources.txt

echo "[4/8] d8"
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --lib "$PLATFORM" --min-api 26 --output build/dex @build/classes.txt

echo "[5/8] package dex"
python3 - "$PWD/build/unsigned.apk" "$PWD/build/dex/classes.dex" <<'PY'
import sys, zipfile, shutil
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
print('  added classes.dex')
PY

echo "[6/8] zipalign"
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

echo "[7/8] signing key"
# The signing key lives OUTSIDE this repo on purpose: whoever holds it can sign
# an APK that installs over Sad's. Default location is the private keystore
# directory; override with RALLYLENS_KEYSTORE and RALLYLENS_KEYSTORE_PASS_FILE.
KEYSTORE="${RALLYLENS_KEYSTORE:-/workspace/keystore/rallylens.jks}"
PASSFILE="${RALLYLENS_KEYSTORE_PASS_FILE:-/workspace/keystore/pass.txt}"
if [ -f "$KEYSTORE" ] && [ -f "$PASSFILE" ]; then
    STOREPASS=$(cat "$PASSFILE")
elif [ ! -f "$KEYSTORE" ]; then
    echo "  WARNING: no signing key at $KEYSTORE - generating a throwaway one."
    echo "  That APK will NOT install over an earlier build. Use the real key."
    KEYSTORE=build/throwaway.jks
    STOREPASS=throwaway
    keytool -genkeypair -keystore "$KEYSTORE" -storepass "$STOREPASS" -keypass "$STOREPASS" \
        -alias rallylens -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=RallyLens, OU=Sad, O=Sadiq, L=London, C=GB" >/dev/null 2>&1
else
    echo "  ERROR: keystore found but no password file at $PASSFILE"
    exit 1
fi

echo "[8/8] sign"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$STOREPASS" --key-pass "pass:$STOREPASS" \
    --min-sdk-version 26 --out build/RallyLens.apk build/aligned.apk
"$BT/apksigner" verify --print-certs build/RallyLens.apk | head -5
ls -l build/RallyLens.apk
