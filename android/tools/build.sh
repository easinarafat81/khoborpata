#!/usr/bin/env bash
# খবরপাতা manual build — এই VM-এ Gradle daemon client-এর সঙ্গে যোগাযোগ ভাঙে
# ("Could not dispatch a message to the daemon"), তাই প্রমাণিত পথ:
# unit test -> dependency AAR extract -> aapt2 (res + R + manifest merge)
# -> kotlinc -> d8 -> zipalign -> apksigner (স্থায়ী debug key)
# Google login-এর dependency (play-services-auth) tools/fetch-deps.py আনে।
set -euo pipefail
PROJ="$(cd "$(dirname "$0")/.." && pwd)"
TOOLS="$HOME/workspace/tools"
export JAVA_HOME="$TOOLS/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
JAVA="$JAVA_HOME/bin/java"
BT="$TOOLS/android-sdk/build-tools/35.0.0"
ANDROID_JAR="$TOOLS/android-sdk/platforms/android-35/android.jar"
KOTLIN_DIR="$TOOLS/kotlin"
BUILD="$PROJ/app/build/manual"
OUT_APK="$PROJ/app/build/outputs/apk/debug/app-debug.apk"
SRC="$PROJ/app/src/main/java/com/khoborpata/app"
VERSION_CODE=4
VERSION_NAME="1.2.1"

rm -rf "$BUILD"; mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/res" "$BUILD/gen" "$BUILD/aar" "$(dirname "$OUT_APK")"

echo "== 0. unit test =="
bash "$PROJ/tools/test.sh"

echo "== 1. dependency (Google login) =="
python3 "$PROJ/tools/fetch-deps.py"
# AAR খুলে classes.jar / res / manifest আলাদা করো; JAR সরাসরি তালিকায়
LIB_JARS=()
AAR_DIRS=()
EXTRA_PACKAGES=()
for aar in "$PROJ"/libs/*.aar; do
  name="$(basename "$aar" .aar)"
  mkdir -p "$BUILD/aar/$name"
  (cd "$BUILD/aar/$name" && jar xf "$aar")
  AAR_DIRS+=("$BUILD/aar/$name")
  [ -f "$BUILD/aar/$name/classes.jar" ] && LIB_JARS+=("$BUILD/aar/$name/classes.jar")
  for inner in "$BUILD/aar/$name"/libs/*.jar; do
    [ -f "$inner" ] && LIB_JARS+=("$inner")
  done
  pkg="$(sed -n 's/.*package="\([^"]*\)".*/\1/p' "$BUILD/aar/$name/AndroidManifest.xml" | head -1)"
  [ -n "$pkg" ] && EXTRA_PACKAGES+=("$pkg")
done
for jarfile in "$PROJ"/libs/*.jar; do
  LIB_JARS+=("$jarfile")
done
LIB_CP="$(IFS=:; echo "${LIB_JARS[*]}")"
EXTRA_PKG_CSV="$(IFS=:; echo "${EXTRA_PACKAGES[*]}")"
echo "library jar: ${#LIB_JARS[@]}, AAR: ${#AAR_DIRS[@]}"

echo "== 2. BuildConfig (manual; Gradle build-এ AGP নিজে বানায়) =="
# Google web client ID ও Firebase API key google-services.json থেকে —
# public client পরিচয়, secret নয়; code-এ হাতে লেখা নয়।
read -r GOOGLE_WEB_CLIENT_ID FIREBASE_API_KEY <<EOF
$(python3 - "$PROJ/app/google-services.json" << 'PYEOF'
import json, sys
d = json.load(open(sys.argv[1]))
web = ""
api_key = ""
for c in d.get("client", []):
    for o in c.get("oauth_client", []):
        if o.get("client_type") == 3:
            web = o.get("client_id", "")
    for k in c.get("api_key", []):
        api_key = k.get("current_key", api_key)
print(web, api_key)
PYEOF
)
EOF
mkdir -p "$BUILD/gen/com/khoborpata/app"
cat > "$BUILD/gen/com/khoborpata/app/BuildConfig.java" <<JAVA
package com.khoborpata.app;
public final class BuildConfig {
    public static final boolean DEBUG = true;
    public static final String APPLICATION_ID = "com.khoborpata.app";
    public static final String BUILD_TYPE = "debug";
    public static final int VERSION_CODE = $VERSION_CODE;
    public static final String VERSION_NAME = "$VERSION_NAME";
    public static final String API_BASE_URL = "https://khoborpata-api.nsdnirob-93.workers.dev";
    public static final String GOOGLE_WEB_CLIENT_ID = "$GOOGLE_WEB_CLIENT_ID";
    public static final String FIREBASE_API_KEY = "$FIREBASE_API_KEY";
}
JAVA

echo "== 3. aapt2 (app + library res, manifest merge, R generate) =="
RES_ZIPS=()
"$BT/aapt2" compile --dir "$PROJ/app/src/main/res" -o "$BUILD/res/app-res.zip"
RES_ZIPS+=("$BUILD/res/app-res.zip")
for dir in "${AAR_DIRS[@]}"; do
  if [ -d "$dir/res" ] && [ -n "$(ls -A "$dir/res")" ]; then
    zip="$BUILD/res/$(basename "$dir")-res.zip"
    "$BT/aapt2" compile --dir "$dir/res" -o "$zip"
    RES_ZIPS+=("$zip")
  fi
done
python3 "$PROJ/tools/merge-manifest.py" \
  "$PROJ/app/src/main/AndroidManifest.xml" "$BUILD/AndroidManifest.xml" "${AAR_DIRS[@]}"
"$BT/aapt2" link -I "$ANDROID_JAR" \
  --manifest "$BUILD/AndroidManifest.xml" \
  -A "$PROJ/app/src/main/assets" \
  --java "$BUILD/gen" --extra-packages "$EXTRA_PKG_CSV" \
  -0 arsc --min-sdk-version 26 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -o "$BUILD/resources.apk" "${RES_ZIPS[@]}"

echo "== 4. kotlinc (+ R.java) =="
find "$BUILD/gen" -name "*.java" > "$BUILD/java-sources.txt"
"$JAVA" -Xmx1536m -cp "$KOTLIN_DIR/kotlin-compiler-embeddable.jar:$KOTLIN_DIR/kotlin-stdlib.jar:$KOTLIN_DIR/coroutines.jar:$KOTLIN_DIR/annotations.jar:$KOTLIN_DIR/trove4j.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 \
  -cp "$ANDROID_JAR:$KOTLIN_DIR/kotlin-stdlib.jar:$LIB_CP" \
  -d "$BUILD/classes" \
  "$SRC"/*.kt @"$BUILD/java-sources.txt"

echo "== 5. d8 =="
(cd "$BUILD/classes" && jar cf "$BUILD/app.jar" .)
"$BT/d8" --debug --min-api 26 --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" "$BUILD/app.jar" "$KOTLIN_DIR/kotlin-stdlib.jar" "${LIB_JARS[@]}"

echo "== 6. package (resources.arsc STORED) =="
python3 - "$BUILD" << 'PYEOF'
import sys, zipfile, pathlib
build = pathlib.Path(sys.argv[1])
src = zipfile.ZipFile(build / "resources.apk")
out = zipfile.ZipFile(build / "unsigned.apk", "w")
for name in src.namelist():
    if name == "resources.arsc":
        out.writestr(zipfile.ZipInfo(name), src.read(name), compress_type=zipfile.ZIP_STORED)
for name in src.namelist():
    if name != "resources.arsc":
        out.writestr(name, src.read(name), compress_type=zipfile.ZIP_DEFLATED)
for dex in sorted((build / "dex").glob("*.dex")):
    out.writestr(dex.name, dex.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
out.close()
PYEOF

echo "== 7. zipalign + sign (স্থায়ী keystore) =="
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
# স্থায়ী debug keystore: প্রতিবার নতুন key হলে আগের APK-র ওপর update install
# signature mismatch-এ আটকে যাবে, তাই keystore manual build ফোল্ডারের বাইরে থাকে।
KEYSTORE="${KHOBORPATA_KEYSTORE:-$PROJ/app/build/persistent-debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT_APK" "$BUILD/aligned.apk"
"$BT/apksigner" verify --verbose "$OUT_APK" | grep -E "v2 scheme|v3 scheme|Number of signers"
"$BT/zipalign" -c -p 4 "$OUT_APK" && echo "zipalign OK"
echo "== done =="; ls -lh "$OUT_APK"
