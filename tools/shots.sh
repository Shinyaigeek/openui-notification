#!/usr/bin/env bash
# Takes every screenshot the README shows, from the installed sample, and crops each to the
# notification. The exchange runs with the app's process killed before every gesture.
#
#   ./gradlew :sample:installDebug && tools/shots.sh        writes docs/shots/*.png
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-$here/../docs/shots}; mkdir -p "$out"
pkg=dev.shinyaigeek.openui.notification.sample
ui="$here/ui.py"
shot() { adb exec-out screencap -p > "$out/$1.png"; }
play() { adb shell am force-stop $pkg; adb shell am broadcast -n $pkg/.StreamReceiver --es replay "$1" --es key "$1" --ez fresh true --ef speed 4 >/dev/null; "$ui" open; "$ui" wait "$2" 40; sleep 1; }

KILL=1 "$here/exchange.sh" "$out"

play chart "Reply"; shot chart
play steps "Reply"; shot steps
play panel "Target"; shot panel
"$ui" tap "Week"; sleep 1.5; shot panel-week
play tasks "Add"; shot tasks
"$ui" tap "Add"; sleep 1.2; "$ui" type "Buy oat milk"; "$ui" tap "Send"; "$ui" wait "Buy oat milk" 20; sleep 1; shot tasks-added
play times "18:45"; shot times
play name "Book"; "$ui" tap "Book"; sleep 1.2; "$ui" type "M"; "$ui" tap "Send"; "$ui" wait "Must be" 20; sleep 1; shot rejected

adb shell cmd uimode night yes; sleep 2
play panel "Target"; shot dark-panel
play chart "Reply"; shot dark-chart
adb shell cmd uimode night no; sleep 2

adb shell am force-stop $pkg; "$ui" close; adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell am broadcast -n $pkg/.StreamReceiver --es replay brief --es key dinner --ez fresh true >/dev/null
sleep 3.2; shot heads-up; sleep 6
adb shell am force-stop $pkg

python3 - "$out" <<'PY'
import glob, sys
from PIL import Image
for path in sorted(glob.glob(sys.argv[1] + "/*.png")):
    image = Image.open(path).convert("RGB")
    if image.size != (1080, 2400):
        continue  # cropped by an earlier run
    box = (0, 0, 1080, 520) if path.endswith("heads-up.png") else (0, 530, 1080, 1790)
    image.crop(box).quantize(colors=128).save(path, optimize=True)
PY
ls "$out" | wc -l
