#!/usr/bin/env bash
# Runs the platform probes of sample/src/debug (BenchReceiver) on the connected device and prints
# what the shade did. The README's limits table was filled in from this output.
#
#   ./gradlew :sample:installDebug && tools/probe.sh
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pkg=dev.shinyaigeek.openui.notification.sample
ui="$here/ui.py"
bench() { timeout 60 adb shell am broadcast -n $pkg/.BenchReceiver "$@" >/dev/null; sleep "${settle:-1.5}"; }
ours() { "$ui" texts | grep -vE "Internet|Bluetooth|Flashlight|Disturb"; }
log() { adb logcat -d -s OpenUIBench:I | sed 's/.*OpenUIBench: //' | cut -c1-240; }
# The y range of the ruler rows on screen, in px, and the device's px per dp.
span() { "$ui" texts | grep -E "'[0-9]+dp " | python3 -c "
import re,sys
rows=[list(map(int,re.findall(r'\d+',l.split(' ')[0]))) for l in sys.stdin]
print(f'{(rows[-1][3]-rows[0][1])/$density:.0f}dp high, {(rows[0][2]-rows[0][0])/$density:.0f}dp wide' if rows else 'no ruler on screen')"; }
# Our notification is collapsed when another one sits above it; this expands it.
expand() { "$ui" texts | grep -B3 -A6 "$1" | grep "Button 'Expand'" | head -1 | python3 -c "
import re,sys
l=sys.stdin.readline()
if l:
    a=list(map(int,re.findall(r'\d+',l.split(' ')[0]))); print((a[0]+a[2])//2,(a[1]+a[3])//2)" | { read -r x y && adb shell input tap "$x" "$y" && sleep 1; } || true; }

adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true
density=$(adb shell wm density | grep -oE '[0-9]+' | tail -1 | awk '{print $1/160}')
echo "API $(adb shell getprop ro.build.version.sdk), $(adb shell wm size | tr -d '\r'), ${density} px per dp"
adb shell am force-stop $pkg
"$ui" open

echo "== custom view height (DecoratedCustomViewStyle)"
bench --es test height --ei n 0; echo "collapsed: $(span)"
expand "0dp "; echo "expanded, no actions: $(span)"
bench --es test height --ei n 3; echo "expanded, 3 actions: $(span)"
bench --es test height --ei n 0 --ez chips true; echo "expanded, a reply action with 3 chips: $(span)"
bench --es test height --ei n 2 --ez chips true; echo "expanded, 2 actions and a reply action with 3 chips: $(span)"

echo "== BigTextStyle: height of the text of 600 words"
tall() { "$ui" texts | grep "'w1 w2 " | python3 -c "
import re,sys
a=list(map(int,re.findall(r'\d+',sys.stdin.readline().split(' ')[0]))); print(f'{(a[3]-a[1])/$density:.0f}dp')"; }
bench --es test bigtext --ei n 600; echo "no actions: $(tall)"
bench --es test bigtext --ei n 600 --ez actions true; echo "3 actions: $(tall)"
bench --es test bigtext --ei n 600 --ez chips true; echo "a reply action with 3 chips: $(tall)"

echo "== actions shown of 5"
bench --es test actions --ei n 5; ours | grep -c "Button 'Act"

echo "== reply chips shown of 6 choices"
bench --es test reply --es kind both --ei n 6; ours | grep -cE "Button '(Good|Fine|Bad|Skip|Later|Never)'"
echo "== a choices-only action, tapped on its own button"
adb logcat -c; bench --es test reply --es kind choices; "$ui" tap "Choose" >/dev/null; sleep 1.5; log | grep fired
echo "== a chip, tapped"
bench --es test reply --es kind choices; adb logcat -c; "$ui" tap "Fine" >/dev/null; sleep 2; log | grep fired
echo "== chips of the second of two reply actions"
bench --es test reply --es kind two; ours | grep -cE "Button '(Good|Fine|Bad)'"

echo "== InboxStyle lines shown of 12"
bench --es test inbox --ei n 12; echo "no actions: $(ours | grep -c "'Line ")"
bench --es test inbox --ei n 12 --ez actions true; echo "3 actions: $(ours | grep -c "'Line ")"

echo "== RemoteViews bytes (logcat of system_server)"
for spec in "707 1" "708 1" "645 3" "646 3"; do
  set -- $spec; adb logcat -c; bench --es test bitmaps --ei n "$1" --ei count "$2"
  echo "$2 x $1 x $1 ARGB = $(( $2 * $1 * $1 * 4 )) bytes: $(adb logcat -d | grep -oE 'RemoteViews too large|Removed too large RemoteViews' | head -1)"
done
echo "== one 3000 x 3000 bitmap in a custom view is kept as"
bench --es test bitmap --ei n 3000; adb shell dumpsys notification --noredact | grep -A40 "NotificationRecord.*$pkg" | grep -E ' bigContentView' | grep -oE '\([0-9]+ bytes\)'
echo "== a 4000 x 2000 BigPicture is kept as"
bench --es test picture --ei n 4000; adb shell dumpsys notification --noredact | grep -A60 "NotificationRecord.*$pkg" | grep -oE "android.picture=Bitmap \([0-9x]+\)"

echo "== notification extras (characters in one string)"
adb logcat -c; for n in 500000 600000; do bench --es test notification-extras --ei n $n; done; log | grep notification-extras | cut -c1-150

echo "== update rate: 40 updates of one notification"
for gap in 20 100 210 250 400; do
  adb logcat -c; bench --es test rate --ei n 40 --el gap $gap
  for _ in $(seq 1 40); do log | grep -q "rate n=" && break; sleep 1; done
  echo "$(log | grep 'rate n=') shedLogged=$(adb logcat -d | grep -c 'Shedding')"; sleep 3
done

echo "== startActivity from the receiver of an action"
adb logcat -c; bench --es test trampoline; expand "Trampoline"; "$ui" tap "Open" >/dev/null; sleep 2
adb logcat -d | grep -oE "Background activity launch blocked|startActivity from the receiver: [A-Za-z(.)]+" | sort -u
adb shell input keyevent KEYCODE_HOME

echo "== PendingIntent extras (characters in one string). 300000 stalls the app's broadcast queue, so it goes last."
adb logcat -c; "$ui" open; for n in 250000 300000; do timeout 20 adb shell am broadcast -n $pkg/.BenchReceiver --es test extras --ei n $n --ez send true >/dev/null; sleep 2; done
log | grep -E "extras|fired" | cut -c1-120; adb logcat -d | grep -oE "TransactionTooLargeException: data parcel size [0-9]+ bytes" | sort -u
adb shell am force-stop $pkg
