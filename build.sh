#!/bin/bash
set -e
export JAVA_HOME=$(ls -d ~/jdks/jdk-17*)
export PATH="$JAVA_HOME/bin:$PATH"
BT=~/sdk/build-tools/35.0.0
AJ=~/sdk/platforms/android-34/android.jar
APP=~/app
OUT=~/build
LIBS=~/npe
KS=~/ks.jks
KS_PASS=VideoSaver2026
rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

python3 ~/mkicon.py

if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias vs -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=VideoSaver, O=Yahya, C=EG" >/dev/null 2>&1
fi

echo "--- aapt2 compile"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"

echo "--- aapt2 link"
"$BT/aapt2" link -I "$AJ" --manifest "$APP/AndroidManifest.xml" -R "$OUT/res.zip" \
  --java "$OUT/gen" -o "$OUT/base.apk" --min-sdk-version 26 --target-sdk-version 34 --version-code 610 --version-name 6.1 --auto-add-overlay

Y=~/ytdl
CP="$AJ:$LIBS/npe.jar:$LIBS/jsoup.jar:$LIBS/jsr305.jar:$LIBS/protobuf.jar:$LIBS/rhino.jar:$LIBS/rhino-engine.jar:$LIBS/nanojson.jar:$Y/youtubedl.jar:$Y/jackson-core-2.15.4.jar:$Y/jackson-databind-2.15.4.jar:$Y/jackson-annotations-2.15.4.jar:$Y/commons-io-2.16.1.jar:$Y/re2j-1.7.jar:$(ls ~/m3/jars/*.jar | tr "\n" ":")"

echo "--- javac"
find "$APP/src" "$OUT/gen" -name '*.java' > "$OUT/srcs.txt"
javac -encoding UTF-8 -nowarn -source 11 -target 11 -classpath "$CP" -d "$OUT/classes" @"$OUT/srcs.txt" 2>&1 | grep -v 'bootstrap class path' || true
if [ ! -f "$OUT/classes/com/yahya/vd/MainActivity.class" ]; then echo "JAVAC FAILED"; exit 1; fi

echo "--- d8"
"$BT/d8" --min-api 26 --lib "$AJ" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') \
  "$LIBS/npe.jar" "$LIBS/jsoup.jar" "$LIBS/jsr305.jar" "$LIBS/protobuf.jar" \
  "$LIBS/rhino.jar" "$LIBS/rhino-engine.jar" "$LIBS/nanojson.jar" \
  "$Y/youtubedl.jar" "$Y/jackson-core-2.15.4.jar" "$Y/jackson-databind-2.15.4.jar" "$Y/jackson-annotations-2.15.4.jar" "$Y/commons-io-2.16.1.jar" "$Y/re2j-1.7.jar" $(ls ~/m3/jars/*.jar)

echo "--- package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" "$HOME/ytdl/x/jni" <<'PY'
import sys, zipfile, shutil, os
apk, dex, jni = sys.argv[1], sys.argv[2], sys.argv[3]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    dexdir = os.path.dirname(dex)
    for d in sorted(os.listdir(dexdir)):
        if d.startswith("classes") and d.endswith(".dex"):
            zout.write(os.path.join(dexdir, d), d)
            print("dex:", d)
    for abi in ("arm64-v8a",):
        d = os.path.join(jni, abi)
        if not os.path.isdir(d):
            continue
        for f in sorted(os.listdir(d)):
            if f.endswith(".so"):
                zout.write(os.path.join(d, f), "lib/%s/%s" % (abi, f))
                print("so:", abi, f)
shutil.move(tmp, apk)
print("dex+libs added")
PY

echo "--- zipalign"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "--- sign"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --ks-key-alias vs --min-sdk-version 26 --out "$OUT/VideoSaver-v6.1.apk" "$OUT/aligned.apk"

echo "--- dependency check"
"$BT/dexdump" "$OUT/VideoSaver-v6.1.apk" 2>/dev/null | grep -q 'Lorg/apache/commons/io/FileUtils;' && echo "commons-io OK" || { echo "MISSING commons-io"; exit 1; }
"$BT/dexdump" "$OUT/VideoSaver-v6.1.apk" 2>/dev/null | grep -q 'Lcom/fasterxml/jackson/databind/ObjectMapper;' && echo "jackson OK" || { echo "MISSING jackson"; exit 1; }
"$BT/apksigner" verify --print-certs "$OUT/VideoSaver-v6.1.apk" | head -4
ls -la "$OUT/VideoSaver-v6.1.apk"
sha256sum "$OUT/VideoSaver-v6.1.apk"
