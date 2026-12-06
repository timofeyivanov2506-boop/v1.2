#!/usr/bin/env bash
set -euo pipefail
apk=${1:?usage: verify-apk.sh path/to/klipper.apk}
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK not found}}
[[ -s "$apk" ]]
"$sdk/build-tools/35.0.0/aapt" dump badging "$apk" > "$apk.badging"
grep -F "package: name='com.klipper.app' versionCode='10' versionName='1.2.0'" "$apk.badging"
unzip -p "$apk" assets/yamnet.tflite | python3 -c 'import sys; x = sys.stdin.buffer.read(); assert len(x) > 4 and x[4:8] == b"TFL3", "Invalid or missing YAMNet asset"'
rm "$apk.badging"
