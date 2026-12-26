<!-- SPDX-License-Identifier: MIT -->
<!-- Copyright (c) 2026 The sm00Z Authors -->

# Notes for coding agents

The Android app shows the pages of sm00Z CPS and gives them the programming cable. Read [README.md](README.md) first. The pages are in the repository sm00z/cps, in a folder `cps` beside this one: change
them there, and check them at computer size too.

## Rules

1. **sm00Z only listens.** Never add or turn on a way to transmit.
2. **No hardware.** Don't write to a radio, a USB port or a phone unless the person you work for asks for exactly that.
3. **Never commit** a voice codec, Baofeng's firmware, keys, backups, memory dumps, codeplugs of real areas or recordings.
4. **Made-up data only** in tests, documents and pictures: the names of the example codeplug.
5. **Licenses.** GPL-3.0-compatible code only, with its source named. Keep every existing license and copyright line. New files get the header of their neighbors.
6. **Say what you didn't test.**
7. US English. Short sentences for people who are new to radios.

## This repository

- **`RadioGuard.kt` is the lock** between a page's mistake and the radio. It lists what may pass. Adding to it needs a maintainer's agreement first, and a test.
- **The internet** is used only to look for the app's own updates (`Updates.kt`), if the user allows it. The pages reach no network.
- **The signing key** is never in the project.
- **The app's ID** `org.sm00z.scanner` never changes. Its version comes from `data/build.json` in sm00z/cps.
