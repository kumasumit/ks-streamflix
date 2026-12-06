#!/usr/bin/env bash
# The owner's input cases on a phone or TV (owner, 2026-12-06): builds the DEV app and its test, starts from a fresh install, and runs
# shared/android-test's InputCasesTest on the device. The PIN is read by the test from the seeded server's file; no one types it.
#   scripts/android-input-test.sh <adb serial> <phone|tv> <dev-test-server.json>
set -euo pipefail
cd "$(dirname "$0")/.."
SER=$1; KIND=$2; FILE=$3
module=$([ "$KIND" = tv ] && echo ":tv:google-tv" || echo ":mobile:android")
export ANDROID_SERIAL=$SER ANDROID_HOME=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
# A DEV build from CI has a higher version code than a local one: start from nothing.
adb -s "$SER" uninstall com.ks.streamflix.dev >/dev/null 2>&1 || true
adb -s "$SER" uninstall com.ks.streamflix.dev.test >/dev/null 2>&1 || true
./gradlew -PksVariant=dev -Pstreamflix.trains=A,B -Pstreamflix.flags=QR "$module:assembleDebug" "$module:assembleDebugAndroidTest"
dir=$([ "$KIND" = tv ] && echo tv/google-tv || echo mobile/android)
# adb installs directly: Gradle's own installer times out over wireless adb.
adb -s "$SER" install -r -t "$(ls $dir/build/outputs/apk/debug/*.apk | head -1)" >/dev/null
adb -s "$SER" install -r -t "$(ls $dir/build/outputs/apk/androidTest/debug/*.apk | head -1)" >/dev/null
adb -s "$SER" shell pm clear com.ks.streamflix.dev >/dev/null
# Android 17 asks before an app reaches the home network; pm clear takes the grant away, and without it the connect step cannot reach the server.
adb -s "$SER" shell pm grant com.ks.streamflix.dev android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null || true
adb -s "$SER" shell mkdir -p /data/local/tmp/aiDevTest
adb -s "$SER" push "$FILE" /data/local/tmp/aiDevTest/dev-test-server.json >/dev/null
adb -s "$SER" shell chmod 644 /data/local/tmp/aiDevTest/dev-test-server.json
adb -s "$SER" shell am instrument -w com.ks.streamflix.dev.test/androidx.test.runner.AndroidJUnitRunner
