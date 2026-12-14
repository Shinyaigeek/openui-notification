#!/usr/bin/env python3
"""Drives the notification shade over adb for the on-device checks.

    tools/ui.py open                 expand the shade
    tools/ui.py close                collapse it
    tools/ui.py tap "Reply"          tap the first view whose text or description contains "Reply"
    tools/ui.py find "Reply"         print its bounds
    tools/ui.py wait "Reply" 30      wait until such a view is on screen, at most 30 seconds
    tools/ui.py type "some words"    type into the focused field (spaces are handled)
    tools/ui.py shot docs/x.png      save a screenshot
    tools/ui.py texts                print every visible text with its bounds

ANDROID_SERIAL picks the device.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args, binary=False):
    out = subprocess.run(["adb", *args], check=True, capture_output=True).stdout
    return out if binary else out.decode()


def nodes():
    # The dump fails while the shade animates ("could not get idle state"); a second try is enough.
    for attempt in range(3):
        try:
            adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
            return list(ET.fromstring(adb("shell", "cat", "/sdcard/ui.xml")).iter("node"))
        except (subprocess.CalledProcessError, ET.ParseError):
            time.sleep(1)
    sys.exit("uiautomator could not dump the screen")


def label(node):
    return node.get("text") or (node.get("content-desc") or "")[:200]


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def find(text):
    found = nodes()
    exact = [n for n in found if label(n) == text]
    partial = exact or [n for n in found if text in label(n)]
    if not partial:
        sys.exit(f"no view with text {text!r}")
    x1, y1, x2, y2 = bounds(partial[0])
    return (x1 + x2) // 2, (y1 + y2) // 2, partial[0]


command, *rest = sys.argv[1:]
if command == "open":
    adb("shell", "cmd", "statusbar", "expand-notifications")
    time.sleep(1)
elif command == "close":
    adb("shell", "cmd", "statusbar", "collapse")
elif command == "tap":
    x, y, _ = find(rest[0])
    adb("shell", "input", "tap", str(x), str(y))
    print(f"tapped {rest[0]!r} at {x},{y}")
elif command == "find":
    x, y, node = find(rest[0])
    print(x, y, node.get("class"), node.get("bounds"))
elif command == "wait":
    deadline = time.time() + float(rest[1] if len(rest) > 1 else 20)
    while not any(rest[0] in label(n) for n in nodes()):
        if time.time() > deadline:
            sys.exit(f"no view with text {rest[0]!r} after waiting")
        time.sleep(0.5)
elif command == "type":
    adb("shell", "input", "text", rest[0].replace(" ", "%s"))
elif command == "shot":
    open(rest[0], "wb").write(adb("exec-out", "screencap", "-p", binary=True))
elif command == "texts":
    for n in nodes():
        if label(n):
            print(n.get("bounds"), n.get("class").split(".")[-1], repr(label(n)))
