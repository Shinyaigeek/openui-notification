#!/usr/bin/env bash
# Runs the sample's whole exchange from the shade on the connected device and saves a screenshot
# of every step: a push, a button, an inline reply, the answer streaming back, a choice, a toggle.
# With KILL=1 the app's process is killed (kill -9, as root) before each gesture, so every tap and
# reply lands in a process that did not exist a moment before.
#
#   ./gradlew :sample:installDebug && tools/exchange.sh docs
#   KILL=1 tools/exchange.sh docs/killed
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-docs}; mkdir -p "$out"
pkg=dev.shinyaigeek.openui.notification.sample
ui="$here/ui.py"
shot() { adb exec-out screencap -p > "$out/$1.png"; }
log() { adb logcat -d -s OpenUISample:I OpenUINotification:* AndroidRuntime:E | grep -v beginning | sed 's/^.*\(OpenUISample\|OpenUINotification\|AndroidRuntime\)/\1/' | cut -c1-260; adb logcat -c; }
kill_app() {
  [ -n "${KILL:-}" ] || return 0
  adb root >/dev/null 2>&1 || true; sleep 1
  local pid; pid=$(adb shell pidof $pkg || true)
  if [ -n "$pid" ]; then adb shell kill -9 "$pid"; sleep 1; fi
  echo "killed pid ${pid:-none}; pidof now: '$(adb shell pidof $pkg || true)'"
}

# Stopping the app also removes what earlier runs left in the shade.
adb shell am force-stop $pkg
adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS
adb logcat -c
"$ui" open; sleep 1

echo "== 1. a push arrives and streams"
adb shell am broadcast -n $pkg/.StreamReceiver --es replay brief --es key dinner --ez fresh true --ef speed 0.25 >/dev/null
"$ui" wait "Trattoria" 40; shot 01-streaming
"$ui" wait "Hold it" 60; shot 02-push; "$ui" texts | grep -E "Friday dinner|Hold it|Other times|Menu"

echo "== 2. tap an action button"
kill_app
"$ui" tap "Hold it"; sleep 0.9; shot 03-thinking
"$ui" wait "Book" 40; shot 04-question; log; "$ui" texts | grep -E "Whose name|Book|Cancel"

echo "== 3. reply inline"
kill_app
"$ui" tap "Book"; sleep 1.2; "$ui" type "Mika"; sleep 0.5; shot 05-typing
"$ui" tap "Send"; sleep 0.9; shot 06-replied
"$ui" wait "Terrace" 40; shot 07-choices; log; "$ui" texts | grep -E "Mika|Window|Terrace|Counter|Choose"

echo "== 4. pick a choice"
kill_app
"$ui" tap "Terrace"; sleep 0.9; shot 08-chosen
"$ui" wait "Directions" 40; shot 09-done; log; "$ui" texts | grep -E "All set|Trattoria|Mika|terrace|Remind|guests|Directions|Reply"

echo "== 5. flip a switch drawn in the body"
kill_app
"$ui" tap "Tell the guests"; "$ui" wait "Tell the guests, on" 20; shot 10-toggled; log
adb shell am broadcast -n $pkg/.BenchReceiver --es test plan --es key dinner >/dev/null 2>&1 || true
sleep 1; adb logcat -d -s OpenUIBench:I | grep -o "Toggle([^)]*guests[^)]*on=[a-z]*" || true
