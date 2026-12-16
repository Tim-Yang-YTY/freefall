#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK" ]]; then echo 'Set ANDROID_SDK_ROOT to an Android SDK with platform 35 and build-tools 35.0.0.' >&2; exit 1; fi
TOOLS="$SDK/build-tools/35.0.0"
ANDROID="$SDK/platforms/android-35/android.jar"
mkdir -p build/generated build/classes build/dex
sed 's/<manifest /<manifest package="dev.freefall.android" /' app/src/main/AndroidManifest.xml > build/AndroidManifest.xml
"$TOOLS/aapt2" compile --dir app/src/main/res -o build/resources.zip
"$TOOLS/aapt2" link -o build/base.apk -I "$ANDROID" --manifest build/AndroidManifest.xml --java build/generated -A app/src/main/assets --min-sdk-version 30 --target-sdk-version 35 --version-code 3 --version-name 0.3.0 build/resources.zip
find app/src/main/java build/generated -name '*.java' | sort > build/sources.txt
javac --release 11 -cp "$ANDROID:libs/*" -d build/classes @build/sources.txt
jar --create --file build/classes.jar -C build/classes .
"$TOOLS/d8" --min-api 30 --lib "$ANDROID" --output build/dex build/classes.jar libs/*.jar
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
"$TOOLS/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
if [[ ! -f build/debug.jks ]]; then
 keytool -genkeypair -keystore build/debug.jks -storepass android -keypass android -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi
"$TOOLS/apksigner" sign --ks build/debug.jks --ks-pass pass:android --out build/freefall-android-debug.apk build/aligned.apk
"$TOOLS/apksigner" verify --verbose build/freefall-android-debug.apk
printf '\nAPK: %s/build/freefall-android-debug.apk\n' "$PWD"
