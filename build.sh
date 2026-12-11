#!/bin/bash
# Builds VideoSaver APK without Gradle: aapt2 + javac + d8 + apksigner.
# Works both locally and on CI: everything is discovered from the environment.
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/sdk}"
BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
AJ="$(ls -d "$SDK"/platforms/*/android.jar 2>/dev/null | sort -V | tail -1)"
if [ -z "$BT" ] || [ -z "$AJ" ]; then echo "Android SDK not found (set ANDROID_HOME)"; exit 1; fi
BT="${BT%/}"

if [ -z "$JAVA_HOME" ]; then JAVA_HOME="$(ls -d "$HOME"/jdks/jdk-17* 2>/dev/null | head -1)"; fi
if [ -n "$JAVA_HOME" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

APP="${APP:-$ROOT/app}"
OUT="${OUT:-$ROOT/build}"
LIBS="${LIBS:-$HOME/npe}"
M3="${M3:-$HOME/m3/jars}"
JNI="${JNI:-$ROOT/jni}"
KS="${KS:-$HOME/ks.jks}"
KS_PASS="${KS_PASS:-VideoSaver2026}"
VER_CODE="${VER_CODE:-610}"
VER_NAME="${VER_NAME:-6.1}"

rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "--- aapt2 compile"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"

echo "--- aapt2 link"
"$BT/aapt2" link -I "$AJ" --manifest "$APP/AndroidManifest.xml" -R "$OUT/res.zip" \
  --java "$OUT/gen" -o "$OUT/base.apk" --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "$VER_CODE" --version-name "$VER_NAME" --auto-add-overlay

JARS=""
add() { if [ -f "$1" ]; then JARS="$JARS:$1"; fi; }
add "$LIBS/npe.jar"
add "$LIBS/jsoup.jar"
add "$LIBS/jsr305.jar"
add "$LIBS/protobuf.jar"
add "$LIBS/rhino.jar"
add "$LIBS/rhino-engine.jar"
add "$LIBS/nanojson.jar"
add "$LIBS/youtubedl.jar"
add "$LIBS/jackson-core-2.15.4.jar"
add "$LIBS/jackson-databind-2.15.4.jar"
add "$LIBS/jackson-annotations-2.15.4.jar"
add "$LIBS/commons-io-2.16.1.jar"
add "$LIBS/re2j-1.7.jar"
if [ -d "$M3" ]; then
  for j in "$M3"/*.jar; do add "$j"; done
fi
CP="$AJ$JARS"
echo "--- classpath jars: $(echo "$JARS" | tr ':' '\n' | grep -c jar)"

echo "--- javac"
find "$APP/src" "$OUT/gen" -name '*.java' > "$OUT/srcs.txt"
javac -encoding UTF-8 -nowarn -source 11 -target 11 -classpath "$CP" -d "$OUT/classes" @"$OUT/srcs.txt"
if [ ! -f "$OUT/classes/com/yahya/vd/MainActivity.class" ]; then echo "JAVAC FAILED"; exit 1; fi

echo "--- d8"
"$BT/d8" --min-api 26 --lib "$AJ" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') \
  $(echo "$JARS" | tr ':' ' ')

echo "--- package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python3 - "$OUT/unsigned.apk" "$OUT/dex" "$JNI" <<'PY'
import sys, zipfile, shutil, os
apk, dexdir, jni = sys.argv[1], sys.argv[2], sys.argv[3]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    for d in sorted(os.listdir(dexdir)):
        if d.startswith("classes") and d.endswith(".dex"):
            zout.write(os.path.join(dexdir, d), d)
    for abi in ("arm64-v8a",):
        p = os.path.join(jni, abi)
        if not os.path.isdir(p):
            continue
        for f in sorted(os.listdir(p)):
            if f.endswith(".so"):
                zout.write(os.path.join(p, f), "lib/%s/%s" % (abi, f))
shutil.move(tmp, apk)
print("packaged")
PY

echo "--- zipalign"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
  echo "--- generating a CI-only throwaway key"
  keytool -genkeypair -keystore "$KS" -alias vs -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=VideoSaverCI" >/dev/null 2>&1
fi

echo "--- sign"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --ks-key-alias vs --min-sdk-version 26 --out "$OUT/VideoSaver.apk" "$OUT/aligned.apk"

echo "--- dependency check"
"$BT/dexdump" "$OUT/VideoSaver.apk" > "$OUT/dex.txt" 2>/dev/null || true
for c in Lorg/apache/commons/io/FileUtils Lcom/fasterxml/jackson/databind/ObjectMapper Lcom/google/re2j/Pattern Lorg/schabi/newpipe/extractor/NewPipe Lcom/yausername/youtubedl_android/YoutubeDL Landroidx/media3/transformer/Transformer ; do
  if ! grep -q "$c" "$OUT/dex.txt"; then echo "MISSING $c"; exit 1; fi
done
echo "dex OK"

"$BT/apksigner" verify --print-certs "$OUT/VideoSaver.apk" | head -3
ls -la "$OUT/VideoSaver.apk"
sha256sum "$OUT/VideoSaver.apk"
