#!/usr/bin/env bash
# Streams one scripted answer and counts what happened to its updates: how many chunks arrived,
# how many posts the library made, how many the system shed, and whether the shade ended on the
# last one. The README's streaming numbers come from this.
#
#   tools/count-posts.sh panel          at the recorded pace
#   tools/count-posts.sh panel 4        four times faster
#   tools/count-posts.sh panel 4 50     ... with the library's spacing lowered to 50 ms, to see the system shed
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
pkg=dev.shinyaigeek.openui.notification.sample
replay=${1:-panel}; speed=${2:-1}; interval=${3:-0}
chunks=$(wc -l < "$here/sample/src/main/assets/replays/$replay.jsonl")
ms=$(python3 -c "import json,sys; print(int(sum(json.loads(l)['t'] for l in open(sys.argv[1]))/float(sys.argv[2])))" "$here/sample/src/main/assets/replays/$replay.jsonl" "$speed")
adb shell am force-stop $pkg
adb shell setprop log.tag.OpenUINotification DEBUG
adb logcat -c
adb shell am broadcast -n $pkg/.StreamReceiver --es replay "$replay" --es key count --ez fresh true --ef speed "$speed" --el interval "$interval" >/dev/null
sleep $(( ms / 1000 + 6 ))
log=$(adb logcat -d)
posts=$(grep -c "OpenUINotification: post " <<<"$log" || true)
shed=$(grep -c "Shedding" <<<"$log" || true)
retried=$(grep -c "did not reach the shade" <<<"$log" || true)
last=$(grep "OpenUINotification: post " <<<"$log" | tail -1 | sed 's/.*post \([0-9]*\).*/\1/')
shown=$(adb shell dumpsys notification --noredact | grep -A60 "tag=count" | grep -o "openui.notification.sequence=Long ([0-9]*" | head -1 | grep -o "[0-9]*$")
first=$(grep "OpenUINotification: post " <<<"$log" | head -1 | awk '{print $2}'); end=$(grep "OpenUINotification: post " <<<"$log" | tail -1 | awk '{print $2}')
echo "API $(adb shell getprop ro.build.version.sdk): $replay at speed $speed, spacing $([ "$interval" = 0 ] && echo default || echo "$interval ms"): $chunks chunks over $ms ms -> $posts posts ($first to $end), $shed shed by the system, $retried re-posted, last post $last, shade shows ${shown:-?}"
