#!/usr/bin/env bash
# Builds the Android app without Gradle: aapt2 → javac → d8 → zipalign → apksigner.
#
#   ./build.sh                → build/agentnexus-<version>.apk
#   UNSIGNED=1 ./build.sh     → build/agentnexus-<version>-unsigned.apk (aligned,
#                               for signing elsewhere)
#
# VERSION holds x.y.z; VERSION_NAME may extend it for a development build or
# a release candidate (1.2.0-dev1, 1.2.0-rc1: the same versionCode, so the
# next one and the release install over it).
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

KS="${ANDROID_KEYSTORE:-$HOME/.config/agentnexus/android-release.jks}"
PASSFILE="$HOME/.config/agentnexus/android-release.pass"
signing_key() {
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
}
# sign IN OUT
sign() {
  [ -x "$BT/apksigner" ] || { echo "missing $BT/apksigner (see README.md)" >&2; exit 1; }
  signing_key
  "$BT/apksigner" sign --ks "$KS" --ks-pass env:ANDROID_KEYSTORE_PASS --ks-key-alias agentnexus --out "$2" "$1"
  "$BT/apksigner" verify "$2"
  rm -f "$2.idsig"
}

for f in "$BT/aapt2" "$BT/d8" "$JAR"; do [ -e "$f" ] || { echo "missing $f (see README.md)" >&2; exit 1; }; done

VERSION=$(tr -d ' \n' < VERSION)
[[ "$VERSION" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "VERSION must be x.y.z" >&2; exit 1; }
CODE=$(( BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3] ))
NAME="${VERSION_NAME:-$VERSION}"
[[ "$NAME" == "$VERSION" || "$NAME" =~ ^"$VERSION"-[0-9A-Za-z.]+$ ]] || { echo "VERSION_NAME $NAME must be $VERSION or $VERSION-<suffix>" >&2; exit 1; }

OUT=build
PKG=io/github/wenlin_w/agentnexus
rm -rf "$OUT"; mkdir -p "$OUT/gen/$PKG" "$OUT/classes" "$OUT/dex"
cat > "$OUT/gen/$PKG/BuildInfo.java" <<JAVA
package ${PKG//\//.};
final class BuildInfo { static final String VERSION = "$NAME"; private BuildInfo() {} }
JAVA

echo "resources"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest AndroidManifest.xml -R "$OUT/res.zip" --java "$OUT/gen" \
  --version-code "$CODE" --version-name "$NAME" --min-sdk-version 26 --target-sdk-version 35 --auto-add-overlay

echo "java"
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -classpath "$BT/core-lambda-stubs.jar" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

echo "dex"
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && "$BT/aapt" add -0 dex ../unsigned.apk classes.dex >/dev/null 2>&1 || "$BT/aapt" add ../unsigned.apk classes.dex >/dev/null)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [ "${UNSIGNED:-}" = 1 ]; then
  APK="$OUT/agentnexus-$NAME-unsigned.apk"
  mv "$OUT/aligned.apk" "$APK"
else
  APK="$OUT/agentnexus-$NAME.apk"
  sign "$OUT/aligned.apk" "$APK"
fi
rm -f "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk"
echo "✓ $APK ($(du -h "$APK" | cut -f1), versionName $NAME, versionCode $CODE)"
