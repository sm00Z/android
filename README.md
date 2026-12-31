<!-- SPDX-License-Identifier: MIT -->
<!-- Copyright (c) 2026 The sm00Z Authors -->
# sm00Z Scanner for Android

How to use it: chapter 21 of the sm00Z Manual (`docs/sm00z/manual/` in sm00z/firmware).

The sm00Z codeplug editor, firmware flasher and full backup for the Baofeng DM-32UV on an Android phone or tablet (Android 10 or later),
with the programming cable on a USB adapter.

**What the app may write to a radio is limited.** `RadioGuard.kt` sees every byte before the cable does. It lets through
the requests it knows to be reads, and a codeplug for the store's copy the radio isn't using (firmware sm00Z v2.0 or
later): the radio checks all of it before it switches over. Of the firmware it lets through whole 4 KB sectors at
0x00C000-0x0FFFFF of the program memory. Below that is the bootloader, which brings a radio back after any failed write.
The data memory (codeplug, calibration) can't be written this way. The voice codec's sectors are the last ones in
that range: an update keeps them, a first install on a radio with its original firmware writes them. For recordings it lets through
locking, unlocking and deleting one call and clearing the call log, and for SSTV pictures deleting one, each in its exact form.

**A restore** opens the data memory, and only after someone confirms it in Android's own dialog, which a page can't answer
(`RestoreLock.kt`). The lock closes again when the restore ends, the radio restarts or the cable goes. It finds the factory
calibration itself, from the radio's answers, and refuses to write it; where it can't tell, it refuses the whole area the
calibration can be in. Only the calibration's repair, confirmed in a dialog of its own, may write it.

**The internet** is used for two things: looking for the app's own updates on sm00Z's website, if the user allows it
(`Updates.kt`), and orbit data for the Satellites page from celestrak.org, only when its button is tapped (`OrbitFile.kt`: one fixed
address). The pages can't reach any network. The firmware is packed in the app.

| Works | Not yet |
|---|---|
| Full backup of the radio, checking a backup against it, restoring it; repairing the factory calibration | Callers' names (DMR ID, MDC-1200 units) and the map to the radio |
| Reading and writing the codeplug; opening, editing and saving codeplug files | A codeplug written the older way (firmware before v2.0) |
| Updating or installing the firmware | The radio's keys-held update mode (the computer's flasher has it) |
| Recordings: listening, saving, sharing, locking, deleting; the call log | Putting back only Baofeng's firmware (the flasher's **Restore**) |
| Satellites with their orbit data; SSTV pictures: seeing, saving, deleting (a firmware that has them) | Building a firmware of your own. The app can install the file |
| Updates of the app | |
| Practice with a simulated radio | |

## How it's put together

The pages are the editor's (`../cps`), copied into the app by each build; `app/build.gradle.kts` lists
which. The app gives them what a phone's browser can't:

| File | What it does |
|---|---|
| `MainActivity.kt` | The window; the Back button (the page goes one step back first); files from the phone |
| `SerialBridge.kt` | The programming cable as the page's serial port |
| `RadioGuard.kt`, `RestoreLock.kt` | The lock on what may be written |
| `Updates.kt`, `UpdateFile.kt` | Finding, downloading and installing the app's updates |
| `OrbitFile.kt` | The satellites' orbit data from celestrak.org |
| `AppBridge.kt` | Saves files to Downloads/sm00Z, reads them back and compares; remembers which radios were backed up |
| `Language.kt` | The app's language: the phone's, or the one chosen under More |
| `TransferService.kt` | The notification that keeps a transfer running with the screen off |

## Languages

The pages come in 12 languages from the editor (`<language>/phone/`, `codeplug/`, `flash/`). Android's own dialogs, messages and the
notification are `res/values*/strings.xml`, made from the editor's texts (keys `android.*`): after a change there run
`python3 tools/strings.py`. `lintRelease` stops when a language lacks one.

## Build

Needs JDK 21 and the Android SDK (platform 36), and the repository sm00z/cps in a folder `cps` beside this folder.

```sh
export JAVA_HOME=$HOME/toolchains/jdk-21 ANDROID_HOME=$HOME/toolchains/android-sdk
./gradlew testDebugUnitTest lintRelease assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

**The signing key** is not in the project: `~/.config/sm00z/android/` holds `sm00z-release.p12` and
`signing.properties` (its password). Android installs an update only when it's signed with the same key. If the key is
lost, the app has to be removed and installed again. Keep a copy of the folder somewhere safe, and never publish it.

The version comes from `data/build.json` in sm00z/cps.

## Releases

The app reads one small public file, `updates.json` on sm00Z's website (sm00z/scanner `updates.json` and `build.mjs`): the newest version,
its APK's address, size and SHA-256, and the versions that were withdrawn. sm00Z CPS reads the same file. The app checks the APK's size,
SHA-256, name and signature and hands it to Android. There is no sign-in.

`UPDATES` in `app/build.gradle.kts` is the file's address. When it is empty the app asks nothing anywhere.

## Tests

| Test | What it checks |
|---|---|
| `./gradlew testDebugUnitTest` | The lock: every reading request passes, a codeplug for the store, the firmware's own sectors, a recorded call's lock and delete and a picture's delete pass, everything else that changed a simulated radio is refused. Whole restores with and without the confirmation, and the calibration's protection. Finding updates and orbit data, against made-up answers |
| `node sm00z/qa/phone.mjs` (in sm00z/cps) | The pages at a phone's and a tablet's size, with a simulated phone and radio |
| `node sm00z/qa/phonepages.mjs` (in sm00z/cps) | The codeplug editor's pages in the app: every section fits, and what is edited ends up in the codeplug |
| `node sm00z/qa/phoneflash.mjs` (in sm00z/cps) | Updates and installs on a simulated radio, also stopped by its power, the cable or the app, and finished again |
| `node sm00z/qa/phonerestore.mjs` (in sm00z/cps) | A restore and the calibration's repair on a simulated radio, also stopped in the middle; the updates page |
| `node sm00z/qa/requests.mjs` (in sm00z/cps) | Makes the requests the lock is tested with; run it after a change to the radio code |
| `node tools/check_write_cut.mjs` (in sm00z/cps) | A write stopped at many places: the radio has the old codeplug or the new one, never a mix |
| `node tools/device-test.mjs` | The built app on an emulated phone. The emulator needs `/dev/kvm`: without it Android's WebView crashes on any page |

## Credits and license

The app started from the Android app of [DM32 Web CPS & Flasher](https://github.com/donttellmeimcute/dm32-web-cps-flasher) by lyra XE1POC.
Its pages come from N2UGS CPS, RadioFoundry and RadioWorks (W2WFP), its cable driver is
[usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) by mik3y. [NOTICE](NOTICE) lists everything in it.

The app as a whole is licensed under the **GNU General Public License, version 3 or later** ([LICENSE](LICENSE)). The code in this repository
is also available under the MIT License ([LICENSES/MIT.txt](LICENSES/MIT.txt)).

sm00Z is developed with the help of AI coding tools.
