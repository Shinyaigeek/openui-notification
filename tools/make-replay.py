#!/usr/bin/env python3
"""Turns an OpenUI Lang program into a replayable stream: JSON Lines of {"t": ms, "text": chunk}.

The programs in sample/replays were written by hand; no model produced them. This script cuts
them into token-sized chunks with model-like pacing (seeded, so the output is stable). A stream
captured from a real endpoint has the same shape and drops in as is. The script and the format
are the ones openui-glance uses.

    tools/make-replay.py sample/replays/brief.oui > sample/src/main/assets/replays/brief.jsonl
"""
import json
import random
import sys

source = open(sys.argv[1], encoding="utf-8").read()
rng = random.Random(len(source))
at = 0
first = True
while at < len(source):
    size = rng.choice([2, 3, 3, 4, 4, 5, 6, 8])
    delay = 400 if first else rng.choice([18, 22, 25, 30, 30, 35, 45, 60, 110])
    print(json.dumps({"t": delay, "text": source[at:at + size]}))
    at += size
    first = False
