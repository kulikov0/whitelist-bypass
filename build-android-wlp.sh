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

echo "Building debug APK with JAVA_HOME=$JAVA_HOME..."
./gradlew assembleDebug 2>&1 | tail -40

APK="app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK" ]; then
    mkdir -p "$ROOT/prebuilts"
    cp "$APK" "$ROOT/prebuilts/wlp-car-debug.apk"
    echo "APK ready: prebuilts/wlp-car-debug.apk ($(du -h "$ROOT/prebuilts/wlp-car-debug.apk" | cut -f1))"
else
    echo "Build failed, APK not found"
    exit 1
fi
