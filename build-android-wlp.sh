#!/bin/sh
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT/android-wlp"

if [ -z "$JAVA_HOME" ] || ! "$JAVA_HOME/bin/java" -version 2>&1 | grep -Eq 'version "1[17]|version "21"'; then
  if [ -x /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home/bin/java ]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
  fi
fi

[ -f "./gradlew" ] || { echo "gradlew not found"; exit 1; }

if [ ! -f local.properties ]; then
  SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
  printf 'sdk.dir=%s\n' "$SDK" > local.properties
fi

BUILD_TYPE="${1:-debug}"
case "$BUILD_TYPE" in
  debug|release) ;;
  *)
    echo "usage: $0 [debug|release]" >&2
    exit 1
    ;;
esac

if [ "$BUILD_TYPE" = "release" ] || [ "${WLP_BUNDLE:-}" = "1" ]; then
  "$ROOT/android-wlp/scripts/bundle-hub-assets.sh"
elif [ ! -f app/src/main/assets/bundled/client.conf ]; then
  echo "no bundled client.conf; set WLP_BUNDLE=1 or build release after hub client exists" >&2
  exit 1
fi

if [ ! -f app/libs/libbox-1.14.9.aar ]; then
  echo "missing app/libs/libbox-1.14.9.aar — run android-wlp/scripts/fetch-libbox.sh" >&2
  exit 1
fi

echo "Building $BUILD_TYPE APK with JAVA_HOME=$JAVA_HOME..."
if [ "$BUILD_TYPE" = "release" ]; then
  ./gradlew assembleRelease 2>&1 | tail -40
  APK="app/build/outputs/apk/release/app-release.apk"
  OUT_NAME="wlp-car-release.apk"
else
  ./gradlew assembleDebug 2>&1 | tail -40
  APK="app/build/outputs/apk/debug/app-debug.apk"
  OUT_NAME="wlp-car-debug.apk"
fi

if [ -f "$APK" ]; then
    mkdir -p "$ROOT/prebuilts"
    cp "$APK" "$ROOT/prebuilts/$OUT_NAME"
    echo "APK ready: prebuilts/$OUT_NAME ($(du -h "$ROOT/prebuilts/$OUT_NAME" | cut -f1))"
else
    echo "Build failed, APK not found"
    exit 1
fi
