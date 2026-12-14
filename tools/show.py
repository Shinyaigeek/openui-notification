#!/usr/bin/env python3
"""Shows an OpenUI Lang program of your own as a notification of the installed sample.

    tools/show.py my.oui            the conversation is named after the file
    tools/show.py my.oui thread-1   ... or as you say
"""
import pathlib
import shlex
import subprocess
import sys

path = pathlib.Path(sys.argv[1])
key = sys.argv[2] if len(sys.argv) > 2 else path.stem
program = path.read_text(encoding="utf-8").replace("\n", "\\n")
package = "dev.shinyaigeek.openui.notification.sample"
subprocess.run(["adb", "shell", f"am broadcast -n {package}/.StreamReceiver --es key {shlex.quote(key)} --ez fresh true --es program {shlex.quote(program)}"], check=True, capture_output=True)
