// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The app itself on an emulated phone (never a real one: it only takes a device named emulator-…): installs the debug
// build, opens every page, practices a backup, saves a codeplug and compares the file, and tries the Back button.
//   node tools/device-test.mjs [folder for the pictures]
import { createRequire } from "node:module";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import assert from "node:assert/strict";
const { _android } = createRequire(new URL("../../cps/", import.meta.url))("playwright");
const out = process.argv[2], APK = new URL("../app/build/outputs/apk/debug/app-debug.apk", import.meta.url).pathname, ID = "org.sm00z.scanner";
const dev = (await _android.devices()).find((d) => d.serial().startsWith("emulator-"));
if (!dev) throw new Error("no emulated phone is running");
dev.setDefaultTimeout(180000);	// without hardware acceleration everything takes long
const sh = async (c) => (await dev.shell(c)).toString();
const step = (t) => console.log(`${new Date().toISOString().slice(11, 19)} ${t}`);
step(await sh("getprop ro.build.version.release"));
await sh("settings put global hide_error_dialogs 1");	// a slow phone's "not responding" boxes would cover the app
execFileSync("adb", ["-s", dev.serial(), "install", "-r", "-g", APK]);
await sh("logcat -c");
await sh(`am force-stop ${ID}`);
await sh(`am start -W -n ${ID}/app.sm00z.cps.MainActivity`);
const web = await dev.webView({ pkg: ID }), page = await web.page();
page.setDefaultTimeout(180000);
const issues = [];
page.on("pageerror", (e) => issues.push(e.message));
page.on("console", (m) => { if (m.type() === "error") issues.push(m.text()); });
const sees = (x) => page.getByText(x).first().waitFor();
// a click by the page: WebView takes no input from the test tool
const tap = (role, name) => page.getByRole(role, { name }).first().evaluate((e) => e.click());
let n = 0;
const shot = async (name) => { if (out) await dev.screenshot({ path: `${out}/device-${++n}-${name}.png` }); };
await sees("No cable"); await shot("start"); step(`start page, WebView ${await page.evaluate(() => navigator.userAgent.match(/Chrome\/(\S+)/)[1])}`);
assert.equal(await page.evaluate(() => fetch("https://example.com").then(() => "reached", () => "blocked")), "blocked", "no network");
await tap("link", "More"); await sees("Practice a backup"); step(await page.locator("#version").innerText());
await tap("link", /Practice a backup/); await tap("button", "Connect the radio"); await tap("button", "The radio is off and plugged in");
await sees("Radio connected"); await tap("button", "Back up"); await page.locator(".is-busy .bar-percent").waitFor();
await sh("input keyevent 4"); await shot("back-held");
assert.match(page.url(), /rescue/, "Back is held during a transfer");
await sees("practice, not saved"); await shot("practice-backup"); step("practice backup");
await sh("input keyevent 4"); await sees("Back up radio"); step("Back goes to the start page");
await tap("link", "Codeplug"); await sees("Read from Radio"); await shot("codeplug");
// a file through the app: into Downloads/sm00Z, the same bytes, and again under another name instead of over it
const sum = await page.evaluate(async () => {
	const { appSave } = await import("/static/js/flasher/phoneapp.js");
	const b = crypto.getRandomValues(new Uint8Array(65536)), big = new Uint8Array(17 << 20);
	for (let i = 0; i < big.length; i += b.length) { b[0] = i >> 16; big.set(b, i); }
	const t = performance.now(), one = await appSave("test-backup.zip", big), ms = performance.now() - t, two = await appSave("test-backup.zip", big);
	const back = new Uint8Array(await (await fetch(`/saved/${encodeURIComponent(one.name)}`)).arrayBuffer());
	const hex = async (x) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", x))].map((v) => v.toString(16).padStart(2, "0")).join("");
	return { one: one.name, two: two.name, ms, sent: await hex(big), back: await hex(back) };
});
assert.equal(sum.sent, sum.back);
assert.notEqual(sum.one, sum.two);
const files = (await sh("sha256sum /sdcard/Download/sm00Z/test-backup*")).trim();
assert.equal(files.split("\n").filter((l) => l.startsWith(sum.sent)).length, 2, files);
step(`17 MB saved and compared in ${Math.round(sum.ms)} ms: ${sum.one}, ${sum.two}`);
await sh("rm /sdcard/Download/sm00Z/test-backup.zip '/sdcard/Download/sm00Z/test-backup (1).zip'");
await page.evaluate(() => AndroidApp.saveRadios(JSON.stringify({ ab: { cal: ["1"], backups: [] } })));
// the cable's side: none plugged in
await tap("button", "Read from Radio"); await sees("No programming cable was found"); await shot("no-cable"); step("no cable is said so");
await sh("input keyevent 4"); await sees("Back up radio");
await sh("input keyevent 4");
await sh(`am start -W -n ${ID}/app.sm00z.cps.MainActivity`); await sees("Back up radio");
assert.deepEqual(JSON.parse(await page.evaluate(() => AndroidApp.radios())), { ab: { cal: ["1"], backups: [] } });
await page.evaluate(() => AndroidApp.saveRadios("{}"));
const bad = (await sh("logcat -d")).split("\n").filter((l) => /FATAL EXCEPTION|ANR in org\.sm00z|AndroidRuntime.*sm00z/.test(l));
assert.deepEqual(bad, []);
assert.deepEqual(issues.filter((x) => !/example\.com|ERR_|Failed to fetch/.test(x)), []);
step("device test: ok");
await dev.close();
process.exit(0);
