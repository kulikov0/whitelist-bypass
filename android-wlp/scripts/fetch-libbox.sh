#!/bin/sh
# Build app/libs/libbox-VERSION.aar from a Sing-box for Android APK.
# Needs: curl, unzip, jar, d2j-dex2jar (brew install dex2jar)
set -e
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
VERSION="${LIBBOX_VERSION:-1.14.9}"
OUT="$ROOT/app/libs/libbox-${VERSION}.aar"
APK_URL="${SFA_APK_URL:-https://github.com/SagerNet/sing-box-for-android/releases/download/v${VERSION}/SFA-${VERSION}-universal-release.apk}"
WORK="${TMPDIR:-/tmp}/sfa-libbox-$$"
mkdir -p "$WORK" "$ROOT/app/libs"
trap 'rm -rf "$WORK"' EXIT

echo "fetch $APK_URL"
if ! curl -fsSL -L -o "$WORK/sfa.apk" "$APK_URL"; then
  # Fallback filename used by some releases
  APK_URL="https://github.com/SagerNet/sing-box-for-android/releases/download/${VERSION}/SFA-${VERSION}-universal.apk"
  echo "retry $APK_URL"
  curl -fsSL -L -o "$WORK/sfa.apk" "$APK_URL"
fi
unzip -q -o "$WORK/sfa.apk" -d "$WORK/apk"

if ! command -v d2j-dex2jar >/dev/null 2>&1; then
  echo "need d2j-dex2jar (brew install dex2jar)" >&2
  exit 1
fi

mkdir -p "$WORK/jars" "$WORK/classes"
i=0
for dex in "$WORK/apk"/classes*.dex; do
  i=$((i + 1))
  d2j-dex2jar -f -o "$WORK/jars/c$i.jar" "$dex" >/dev/null
  unzip -qo "$WORK/jars/c$i.jar" -d "$WORK/classes"
done

# Keep gomobile runtime + libbox API only
mkdir -p "$WORK/slim"
cp -R "$WORK/classes/go" "$WORK/slim/"
cp -R "$WORK/classes/io" "$WORK/slim/"
(cd "$WORK/slim" && jar cf "$WORK/classes.jar" .)

AAR="$WORK/aar"
mkdir -p "$AAR/jni/arm64-v8a"
cp "$WORK/classes.jar" "$AAR/classes.jar"
cp "$WORK/apk/lib/arm64-v8a/libbox.so" "$AAR/jni/arm64-v8a/"
if [ -f "$WORK/apk/lib/armeabi-v7a/libbox.so" ]; then
  mkdir -p "$AAR/jni/armeabi-v7a"
  cp "$WORK/apk/lib/armeabi-v7a/libbox.so" "$AAR/jni/armeabi-v7a/"
fi
printf '<?xml version="1.0" encoding="utf-8"?>\n<manifest package="io.nekohasekai.libbox" xmlns:android="http://schemas.android.com/apk/res/android"/>\n' > "$AAR/AndroidManifest.xml"
(cd "$AAR" && jar cf "$OUT" .)
echo "wrote $OUT ($(wc -c < "$OUT") bytes)"
