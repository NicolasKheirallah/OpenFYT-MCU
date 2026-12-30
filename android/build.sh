#!/bin/bash
set -eu
cd "$(dirname "$0")"

# --release refuses to build an app that does not check update signatures or uses a debug APK key.
release=0
if [ "${1:-}" = --release ]; then
  release=1
  if [ -z "${OPENFYT_RELEASE_KEY:-}" ]; then
    echo "A release build needs OPENFYT_RELEASE_KEY, the path of the public key in PEM format" >&2
    exit 1
  fi
  if [ -z "${OPENFYT_APK_KEYSTORE:-}" ] || [ -z "${OPENFYT_APK_KEY_ALIAS:-}" ] || [ -z "${OPENFYT_APK_KEYSTORE_PASS:-}" ]; then
    echo "A release build needs OPENFYT_APK_KEYSTORE, OPENFYT_APK_KEY_ALIAS and OPENFYT_APK_KEYSTORE_PASS" >&2
    exit 1
  fi
fi

sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/${BUILD_TOOLS:-35.0.1}"
jar="$sdk/platforms/android-35/android.jar"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
export PATH="$JAVA_HOME/bin:$PATH"

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mkdir -p "$out/test" "$out/classes" "$out/gen"

if [ "$release" = 1 ]; then
  keytool -exportcert -keystore "$OPENFYT_APK_KEYSTORE" -alias "$OPENFYT_APK_KEY_ALIAS" \
    -storepass:env OPENFYT_APK_KEYSTORE_PASS > "$out/signer.der"
  subject=$(openssl x509 -inform DER -in "$out/signer.der" -noout -subject -nameopt RFC2253)
  if [[ "$OPENFYT_APK_KEY_ALIAS" == androiddebugkey ]] ||
     printf '%s\n' "$subject" | grep -Eiq 'CN=Android[[:space:]]*Debug(,|$)'; then
    echo "Refusing Android debug signing key for release" >&2
    exit 1
  fi
fi

# 1. Run pure-JVM unit tests (also validating built OpenFYT Stm32ud.bin if present)
javac --release 8 -d "$out/test" \
  src/org/openfyt/companion/UpdateValidator.java \
  src/org/openfyt/companion/DecoderStream.java \
  src/org/openfyt/companion/MotionCorrelation.java \
  src/org/openfyt/companion/MotionConfidence.java \
  src/org/openfyt/companion/DashboardMotion.java \
  src/org/openfyt/companion/GpsCalibration.java \
  src/org/openfyt/companion/GpsHistory.java \
  src/org/openfyt/companion/SyuDiscovery.java \
  src/org/openfyt/companion/Wk2Climate.java \
  src/org/openfyt/companion/Wk2Motion.java \
  src/org/openfyt/companion/Wk2Vehicle.java \
  src/org/openfyt/companion/Wk2Media.java \
  src/org/openfyt/companion/VendorFields.java \
  src/org/openfyt/companion/Wk2Telemetry.java \
  src/org/openfyt/companion/Wk2Settings.java \
  src/org/openfyt/companion/Wk2Reports.java \
  src/org/openfyt/companion/Wk2Layouts.java \
  src/org/openfyt/companion/Wk2Observations.java \
  src/org/openfyt/companion/Decoder33.java \
  src/org/openfyt/companion/DecoderAnalysis.java \
  src/org/openfyt/companion/DecoderComparison.java \
  src/org/openfyt/companion/TrialPlan.java \
  src/org/openfyt/companion/TrialArchive.java \
  src/org/openfyt/companion/ConfidenceTrends.java \
  src/org/openfyt/companion/SessionHistory.java \
  src/org/openfyt/companion/TrialSummary.java \
  src/org/openfyt/companion/TrialSequence.java \
  src/org/openfyt/companion/TrialQueue.java \
  src/org/openfyt/companion/GuidedEvidence.java \
  src/org/openfyt/companion/DecoderCapture.java \
  src/org/openfyt/companion/NativeUart.java \
  src/org/openfyt/companion/OpenFytProtocol.java \
  src/org/openfyt/companion/UsbCanBridge.java \
  src/org/openfyt/companion/GitHubReleaseChecker.java \
  src/org/openfyt/companion/AudioData.java \
  src/org/openfyt/companion/AudioControl.java \
  src/org/openfyt/companion/PollLoop.java \
  src/org/openfyt/companion/Power.java \
  src/org/openfyt/companion/PowerSession.java \
  src/org/openfyt/companion/AdbTelemetry.java \
  src/org/openfyt/companion/StockMcu.java \
  src/org/openfyt/companion/CompanionHelpers.java \
  test/PowerTests.java test/CompanionTests.java
host=""
app=../target/n32g031/app
if command -v cc >/dev/null && [ -f "$app/power_mgr.c" ]; then
  cc -std=c17 -I"$app" -I../prototype/runtime test/power_host.c \
    "$app"/{core,audio,power_mgr}.c ../prototype/runtime/crc.c -o "$out/power-host"
  host="$out/power-host"
fi
java -ea -cp "$out/test" org.openfyt.companion.PowerTests ${host:+"$host"}
stm32="${OPENFYT_TEST_IMAGE:-../build-m0/n32g031/Stm32ud.bin}"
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
else
  echo "Developer build: update signatures are not checked"
fi
printf 'package org.openfyt.companion; final class ReleaseKey { static final String RSA = "%s"; }\n' "$key64" > "$out/ReleaseKey.java"
# Guard against framework resource IDs (package 0x01) in View.setTag/getTag, which throw IllegalArgumentException on Android.
if grep -rnE '(setTag|getTag)\s*\(\s*android\.R\.id\.' src/org/openfyt/companion/; then
  echo "ERROR: View.setTag/getTag must use application-scoped R.id.* keys (package >= 0x02), not android.R.id.*" >&2
  exit 1
fi
javac --release 8 -cp "$jar" -d "$out/classes" "$out/ReleaseKey.java" "$out"/gen/org/openfyt/companion/R.java src/org/openfyt/companion/*.java
"$bt/d8" --min-api 26 --lib "$jar" --output "$out" "$out"/classes/org/openfyt/companion/*.class
(cd "$out" && zip -qr base.apk classes.dex)
"$bt/zipalign" -f 4 "$out/base.apk" "$out/aligned.apk"

if [ "$release" = 1 ] || [ -n "${OPENFYT_APK_KEYSTORE:-}" ]; then
  key="$OPENFYT_APK_KEYSTORE"
  alias="${OPENFYT_APK_KEY_ALIAS:?OPENFYT_APK_KEY_ALIAS must be set}"
  : "${OPENFYT_APK_KEYSTORE_PASS:?OPENFYT_APK_KEYSTORE_PASS must be set}"
  export OPENFYT_APK_KEY_PASS="${OPENFYT_APK_KEY_PASS:-$OPENFYT_APK_KEYSTORE_PASS}"
  "$bt/apksigner" sign --ks "$key" --ks-key-alias "$alias" \
    --ks-pass env:OPENFYT_APK_KEYSTORE_PASS --key-pass env:OPENFYT_APK_KEY_PASS \
    --out OpenFYT-Companion.apk "$out/aligned.apk"
else
  key="$HOME/.android/debug.keystore"
  if [ ! -f "$key" ]; then
    mkdir -p "$HOME/.android"
    keytool -genkeypair -keystore "$key" -storepass android -keypass android \
      -alias androiddebugkey -keyalg RSA -validity 10000 -dname CN=AndroidDebug
  fi
  "$bt/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
    --out OpenFYT-Companion.apk "$out/aligned.apk"
fi
"$bt/apksigner" verify --verbose OpenFYT-Companion.apk
echo "Built $(pwd)/OpenFYT-Companion.apk"
