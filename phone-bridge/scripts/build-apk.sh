#!/usr/bin/env bash
# Build the dependency-free Android app directly with the official SDK tools.
set -euo pipefail
umask 077
project_root="$(cd "$(dirname "$0")/.." && pwd)"
sdk_root="${ANDROID_HOME:?Define ANDROID_HOME}"
build_tools="$sdk_root/build-tools/35.0.0"
platform="$sdk_root/platforms/android-35/android.jar"
build_root="$(mktemp -d)"
trap 'rm -rf "$build_root"' EXIT
output_dir="$project_root/dist"
mkdir -p "$build_root/classes" "$build_root/dex" "$output_dir"
export BRIDGE_BUILD_ROOT="$build_root"
export BRIDGE_PROJECT_ROOT="$project_root"
python3 - <<'PY'
from pathlib import Path
import os
source = Path(os.environ["BRIDGE_PROJECT_ROOT"]) / "android/app/src/main/AndroidManifest.xml"
target = Path(os.environ["BRIDGE_BUILD_ROOT"]) / "AndroidManifest.xml"
target.write_text(source.read_text().replace("<manifest ", '<manifest package="com.dots.bridge" ', 1))
PY
"$build_tools/aapt2" compile --dir "$project_root/android/app/src/main/res" -o "$build_root/resources.zip"
"$build_tools/aapt2" link -o "$build_root/base.apk" -I "$platform" \
    --manifest "$build_root/AndroidManifest.xml" \
    --min-sdk-version 30 --target-sdk-version 32 --version-code 2 --version-name 0.2.0 \
    "$build_root/resources.zip"
find "$project_root/android/app/src/main/java" -name '*.java' > "$build_root/sources"
javac --release 17 -encoding UTF-8 -classpath "$platform" -d "$build_root/classes" @"$build_root/sources"
jar cf "$build_root/classes.jar" -C "$build_root/classes" .
"$build_tools/d8" --lib "$platform" --min-api 30 --output "$build_root/dex" "$build_root/classes.jar"
cp "$build_root/base.apk" "$build_root/combined.apk"
(cd "$build_root/dex" && zip -q "$build_root/combined.apk" classes*.dex)
"$build_tools/zipalign" -f 4 "$build_root/combined.apk" "$build_root/aligned.apk"
debug_keystore="${BRIDGE_DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
mkdir -p "$(dirname "$debug_keystore")"
if [ ! -f "$debug_keystore" ]; then
keytool -genkeypair -noprompt -keystore "$debug_keystore" -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 3650 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$build_tools/apksigner" sign --ks "$debug_keystore" --ks-pass pass:android \
    --key-pass pass:android --out "$output_dir/Dots-Phone-Bridge-0.2-debug.apk" "$build_root/aligned.apk"
"$build_tools/apksigner" verify --verbose "$output_dir/Dots-Phone-Bridge-0.2-debug.apk"
