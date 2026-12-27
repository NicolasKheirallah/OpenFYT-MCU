#!/bin/bash
set -eu
cd "$(dirname "$0")"

sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/${BUILD_TOOLS:-35.0.1}"
jar="$sdk/platforms/android-35/android.jar"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
export PATH="$JAVA_HOME/bin:$PATH"

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mkdir -p "$out/test" "$out/classes" "$out/gen"

# 1. Run pure-JVM unit tests (also validating built OpenFYT Stm32ud.bin if present)
javac --release 8 -d "$out/test" \
  src/org/openfyt/companion/UpdateValidator.java \
  src/org/openfyt/companion/OpenFytProtocol.java \
  src/org/openfyt/companion/UsbCanBridge.java \
  src/org/openfyt/companion/GitHubReleaseChecker.java \
  src/org/openfyt/companion/AudioData.java \
  src/org/openfyt/companion/AudioControl.java \
  test/CompanionTests.java
stm32="../build-m0/n32g031/Stm32ud.bin"
if [ -f "$stm32" ]; then
  java -ea -cp "$out/test" org.openfyt.companion.CompanionTests "$stm32"
else
  java -ea -cp "$out/test" org.openfyt.companion.CompanionTests
fi

# 2. Package resources, compile Android sources, dex, zipalign, and sign APK
"$bt/aapt2" compile --dir res -o "$out/res.zip"
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml --java "$out/gen" -o "$out/base.apk" "$out/res.zip"
key64=""
if [ -n "${OPENFYT_RELEASE_KEY:-}" ]; then
  openssl rsa -pubin -in "$OPENFYT_RELEASE_KEY" -outform DER -pubout -out "$out/release.der"
  key64=$(openssl base64 -A -in "$out/release.der")
  test -n "$key64"
fi
printf 'package org.openfyt.companion; final class ReleaseKey { static final String RSA = "%s"; }\n' "$key64" > "$out/ReleaseKey.java"
javac --release 8 -cp "$jar" -d "$out/classes" "$out/ReleaseKey.java" "$out"/gen/org/openfyt/companion/R.java src/org/openfyt/companion/*.java
"$bt/d8" --min-api 26 --lib "$jar" --output "$out" "$out"/classes/org/openfyt/companion/*.class
(cd "$out" && zip -qr base.apk classes.dex)
"$bt/zipalign" -f 4 "$out/base.apk" "$out/aligned.apk"

key="$HOME/.android/debug.keystore"
if [ ! -f "$key" ]; then
  mkdir -p "$HOME/.android"
  keytool -genkeypair -keystore "$key" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -validity 10000 -dname CN=AndroidDebug
fi
"$bt/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --out OpenFYT-Companion.apk "$out/aligned.apk"
"$bt/apksigner" verify --verbose OpenFYT-Companion.apk
echo "Built $(pwd)/OpenFYT-Companion.apk"
