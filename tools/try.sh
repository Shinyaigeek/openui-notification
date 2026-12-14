#!/usr/bin/env bash
# Builds and installs the sample, then starts one scripted answer and waits for it to settle.
#
#   tools/try.sh brief            stream sample/replays/brief.oui into the conversation "dinner"
#   tools/try.sh chart chart      ... into the conversation "chart"
#   NOBUILD=1 tools/try.sh brief  skip the build
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
pkg=dev.shinyaigeek.openui.notification.sample
replay=${1:-brief}; key=${2:-dinner}; shift $(( $# > 2 ? 2 : $# ))
if [ -z "${NOBUILD:-}" ]; then
  (cd "$here" && ./gradlew -q :sample:assembleDebug)
  adb install -r "$here/sample/build/outputs/apk/debug/sample-debug.apk" >/dev/null
  adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS
fi
adb shell am broadcast -n $pkg/.StreamReceiver --es replay "$replay" --es key "$key" --ez fresh true "$@" >/dev/null
