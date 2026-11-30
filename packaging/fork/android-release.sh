#!/usr/bin/env bash
# Builds a release APK signed with this machine's Android debug key, so it
# installs over the personal build already on the phone and keeps its data.
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
export KEYSTORE_PATH=${KEYSTORE_PATH:-$HOME/.android/debug.keystore}
export KEYSTORE_PASSWORD=${KEYSTORE_PASSWORD:-android}
export KEY_ALIAS=${KEY_ALIAS:-androiddebugkey}
export KEY_PASSWORD=${KEY_PASSWORD:-android}
test -f "$KEYSTORE_PATH"

# The commit as build metadata makes the app follow this fork's nightly release for updates.
version=$(sed -n 's/^appVersion=//p' gradle.properties)
./gradlew :androidApp:assembleRelease -PappVersion="${version%%+*}+$(git rev-parse --short=7 HEAD)"
ls -1 "$PWD"/androidApp/build/outputs/apk/release/*.apk
