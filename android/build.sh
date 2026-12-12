#!/bin/bash
set -euo pipefail
cd /src
B=/sdk/build-tools/35.0.0
A=/sdk/platforms/android-35/android.jar
mkdir -p /out /out/classes /out/dex
rm -rf /out/classes /out/dex
mkdir -p /out/classes /out/dex
"$B/aapt2" compile --dir res -o /out/res.zip
"$B/aapt2" link -I "$A" --manifest AndroidManifest.xml -o /out/resources.apk /out/res.zip
ZX=/deps/zxing-core-3.5.3.jar
if [ ! -f "$ZX" ]; then
  ZX=/out/zxing-core-3.5.3.jar
  if [ ! -f "$ZX" ]; then
    curl -fsSL --retry 3 https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar -o "$ZX"
  fi
fi
echo "8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82  $ZX" | sha256sum -c -
javac -source 8 -target 8 -encoding UTF-8 -cp "$A:$ZX" -d /out/classes src/*.java
"$B/d8" --lib "$A" --min-api 30 --output /out/dex $(find /out/classes -name '*.class') "$ZX"
cp /out/resources.apk /out/unsigned.apk
(cd /out/dex && jar uf /out/unsigned.apk classes*.dex)
"$B/zipalign" -f 4 /out/unsigned.apk /out/aligned.apk
umask 077
if [ ! -f /keys/release.p12 ]; then
  head -c 48 /dev/urandom | base64 -w0 > /keys/password
  keytool -genkeypair -alias asc-android -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=ASC Remote Hub' -storetype PKCS12 -keystore /keys/release.p12 -storepass:file /keys/password
fi
"$B/apksigner" sign --ks /keys/release.p12 --ks-pass file:/keys/password --out /out/asc-remote-hub-android.apk /out/aligned.apk
"$B/apksigner" verify --verbose /out/asc-remote-hub-android.apk
"$B/aapt2" dump badging /out/asc-remote-hub-android.apk | head -15
BADGING=$("$B/aapt2" dump badging /out/asc-remote-hub-android.apk | sed -n '1p')
VERSION_CODE=$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p")
VERSION_NAME=$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([0-9.]*\)'.*/\1/p")
test -n "$VERSION_CODE" && test -n "$VERSION_NAME"
HASH=$(sha256sum /out/asc-remote-hub-android.apk | cut -d' ' -f1)
SIZE=$(wc -c < /out/asc-remote-hub-android.apk)
printf '{"package":"ru.ascdev.remotehub","version":"%s","version_code":%s,"size":%s,"sha256":"%s"}\n' "$VERSION_NAME" "$VERSION_CODE" "$SIZE" "$HASH" > /out/asc-remote-hub-android.json
