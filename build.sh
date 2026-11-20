#!/usr/bin/env bash
# Builds the Android app without Gradle: aapt2 → javac → d8 → zipalign → apksigner.
#
#   android/build.sh            → android/build/agentnexus-<version>.apk
#
# Needs JDK 17 and an Android SDK with platforms;android-35 and build-tools;35.0.0
# (ANDROID_HOME, default /opt/android-sdk). Signing key (never in the repo):
#   ANDROID_KEYSTORE       default ~/.config/agentnexus/android-release.jks
#   ANDROID_KEYSTORE_PASS  default: contents of ~/.config/agentnexus/android-release.pass
# A missing keystore is created on the first build; keep it, every later
# version must be signed with the same key or phones refuse the upgrade.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
for f in "$BT/aapt2" "$BT/d8" "$JAR"; do [ -e "$f" ] || { echo "missing $f (see android/README.md)" >&2; exit 1; }; done

VERSION=$(tr -d ' \n' < VERSION)
[[ "$VERSION" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "VERSION must be x.y.z" >&2; exit 1; }
CODE=$(( BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3] ))

KS="${ANDROID_KEYSTORE:-$HOME/.config/agentnexus/android-release.jks}"
PASSFILE="$HOME/.config/agentnexus/android-release.pass"
if [ -z "${ANDROID_KEYSTORE_PASS:-}" ]; then
  if [ ! -f "$KS" ]; then
    echo "creating signing key $KS (back it up!)"
    mkdir -p "$(dirname "$KS")"; chmod 700 "$(dirname "$KS")"
    (umask 077; head -c 24 /dev/urandom | base64 | tr -d '/+=' > "$PASSFILE")
    keytool -genkeypair -keystore "$KS" -storepass "$(cat "$PASSFILE")" -alias agentnexus -keyalg RSA -keysize 3072 \
      -validity 36500 -dname "CN=AgentNexus" >/dev/null 2>&1
    chmod 600 "$KS"
  fi
  ANDROID_KEYSTORE_PASS=$(cat "$PASSFILE")
fi
export ANDROID_KEYSTORE_PASS

OUT=build
rm -rf "$OUT"; mkdir -p "$OUT/gen/io/github/wenlin_w/agentnexus" "$OUT/classes" "$OUT/dex"
cat > "$OUT/gen/io/github/wenlin_w/agentnexus/BuildInfo.java" <<JAVA
package io.github.wenlin_w.agentnexus;
final class BuildInfo { static final String VERSION = "$VERSION"; private BuildInfo() {} }
JAVA

echo "resources"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest AndroidManifest.xml -R "$OUT/res.zip" --java "$OUT/gen" \
  --version-code "$CODE" --version-name "$VERSION" --min-sdk-version 26 --target-sdk-version 35 --auto-add-overlay

echo "java"
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -classpath "$BT/core-lambda-stubs.jar" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

echo "dex"
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && "$BT/aapt" add -0 dex ../unsigned.apk classes.dex >/dev/null 2>&1 || "$BT/aapt" add ../unsigned.apk classes.dex >/dev/null)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
APK="$OUT/agentnexus-$VERSION.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass env:ANDROID_KEYSTORE_PASS --ks-key-alias agentnexus --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify "$APK"
rm -f "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk" "$APK.idsig"
echo "✓ $APK ($(du -h "$APK" | cut -f1), versionCode $CODE)"
