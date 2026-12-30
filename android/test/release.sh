#!/bin/bash
# Exercise release packaging without using production credentials or installing the APK.
set -eu
cd "$(dirname "$0")/../.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
export PATH="$JAVA_HOME/bin:$PATH"
bt="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/${BUILD_TOOLS:-35.0.1}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp -R android "$tmp/android"
ln -s "$PWD/target" "$tmp/target"
ln -s "$PWD/prototype" "$tmp/prototype"
cd "$tmp/android"
unset OPENFYT_APK_KEY_PASS
export OPENFYT_RELEASE_KEY="$tmp/public.pem" OPENFYT_APK_KEYSTORE="$tmp/test.p12"
export OPENFYT_APK_KEYSTORE_PASS="$(openssl rand -hex 16)"
openssl genrsa -out "$tmp/test.pem" 2048
openssl rsa -in "$tmp/test.pem" -pubout -out "$OPENFYT_RELEASE_KEY"
for alias in debugcopy rehearsal; do
  export OPENFYT_APK_KEY_ALIAS="$alias"
  name=Rehearsal
  if [ "$alias" = debugcopy ]; then name="Android Debug"; fi
  keytool -genkeypair -keystore "$OPENFYT_APK_KEYSTORE" -storepass:env OPENFYT_APK_KEYSTORE_PASS \
    -alias "$alias" -keyalg RSA -validity 2 -dname "CN=$name"
done
if OPENFYT_APK_KEY_ALIAS=debugcopy bash build.sh --release > "$tmp/debug.log" 2>&1; then
  echo "Debug certificate accepted" >&2
  exit 1
fi
grep -F 'Refusing Android debug' "$tmp/debug.log"
bash build.sh --release
"$bt/apksigner" verify --print-certs OpenFYT-Companion.apk > "$tmp/cert"
grep -F 'Signer #1 certificate DN: CN=Rehearsal' "$tmp/cert"
pub=$(openssl rsa -pubin -in "$OPENFYT_RELEASE_KEY" -pubout -outform DER | openssl base64 -A)
test -n "$pub"
unzip -p OpenFYT-Companion.apk classes.dex > "$tmp/classes.dex"
LC_ALL=C grep -aFq "$pub" "$tmp/classes.dex"
echo "Verified temporary signing identity and embedded update key"
