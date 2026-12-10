#!/usr/bin/env bash
set -euo pipefail

src="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
out="${1:-$src/app/build/local}"
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"

if [[ ! -f "$platform" || ! -x "$tools/aapt2" ]]; then
  echo "Install Android platform 35 and build tools 35.0.0, and set ANDROID_HOME." >&2
  exit 1
fi

mkdir -p "$out"
out="$(cd "$out" && pwd)"
tmp="$(mktemp -d "$out/compile.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

"$tools/aapt2" compile --dir "$src/app/src/main/res" -o "$tmp/resources.zip"
sed 's/<manifest /<manifest package="com.seasonalwallpapers.manager" /' \
  "$src/app/src/main/AndroidManifest.xml" > "$tmp/AndroidManifest.xml"
"$tools/aapt2" link --manifest "$tmp/AndroidManifest.xml" \
  --rename-manifest-package com.seasonalwallpapers.manager -I "$platform" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 2 --version-name 1.1 \
  -o "$tmp/unsigned.apk" "$tmp/resources.zip"

mkdir "$tmp/classes" "$tmp/dex"
find "$src/app/src/main/java" -type f -name '*.java' | sort > "$tmp/sources"
javac --release 17 -classpath "$platform" -d "$tmp/classes" @"$tmp/sources"
jar --create --file "$tmp/classes.jar" -C "$tmp/classes" .
"$tools/d8" --lib "$platform" --min-api 26 --output "$tmp/dex" "$tmp/classes.jar"
zip -qj "$tmp/unsigned.apk" "$tmp/dex"/classes*.dex
"$tools/zipalign" -f -p 4 "$tmp/unsigned.apk" "$tmp/aligned.apk"

key="${WALLPAPER_DEBUG_KEYSTORE:-$out/debug.keystore}"
if [[ ! -f "$key" ]]; then
  keytool -genkeypair -keystore "$key" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug'
fi
"$tools/apksigner" sign --ks "$key" --ks-pass pass:android --key-pass pass:android \
  --out "$out/seasonal-wallpapers-debug.apk" "$tmp/aligned.apk"
"$tools/apksigner" verify "$out/seasonal-wallpapers-debug.apk"
printf '%s\n' "$out/seasonal-wallpapers-debug.apk"
