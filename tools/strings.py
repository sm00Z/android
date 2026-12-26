#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
# Copyright (c) 2026 The sm00Z Authors
"""The app's own texts (Android's dialogs, messages and the notification) in every language: res/values*/strings.xml, made from
the keys android.* in ../cps/sm00z/texts/. Run it after changing those; lintRelease stops when a language lacks one (lint).
python3 tools/strings.py          write them
python3 tools/strings.py --check  only say whether they are up to date"""
import json
import os
import sys
from xml.sax.saxutils import escape

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEXTS = os.path.join(os.path.dirname(HERE), "cps", "sm00z", "texts")
RES = os.path.join(HERE, "app", "src", "main", "res")
FOLDER = {"en": "values", "sr": "values-b+sr+Latn", "fil": "values-b+fil"}	# else values-<language>
NAMES = {"app_name": "sm00Z CPS - Scanner Version", "icon_name": "sm00Z Scanner"}	# the same in every language


def quoted(s):
	return escape(s).replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")


old = 0
for f in sorted(os.listdir(TEXTS)):
	lang = f[:-5]
	with open(os.path.join(TEXTS, f), encoding="utf-8") as g:
		d = {k[8:]: v for k, v in json.load(g).items() if k.startswith("android.")}
	out = ['<?xml version="1.0" encoding="utf-8"?>', "<!-- SPDX-License-Identifier: MIT -->", "<!-- Made by tools/strings.py from sm00z/cps's sm00z/texts/: change those -->", "<resources>"]
	if lang == "en":
		out += [f'    <string name="{k}" translatable="false">{quoted(v)}</string>' for k, v in NAMES.items()]
	out += [f'    <string name="{k}">{quoted(v)}</string>' for k, v in sorted(d.items())]
	out = "\n".join(out + ["</resources>", ""])
	path = os.path.join(RES, FOLDER.get(lang, f"values-{lang}"), "strings.xml")
	now = open(path, encoding="utf-8").read() if os.path.exists(path) else ""
	if now == out:
		continue
	old += 1
	print(os.path.relpath(path, HERE))
	if "--check" not in sys.argv:
		os.makedirs(os.path.dirname(path), exist_ok=True)
		with open(path, "w", encoding="utf-8", newline="\n") as g:
			g.write(out)
print(f"strings: {old} {'out of date' if '--check' in sys.argv else 'written'}")
sys.exit(1 if old and "--check" in sys.argv else 0)
