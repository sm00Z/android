// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// What the app asks of sm00Z's website, without Android in it (UpdateFileTest.kt): one small public file that names the
// newest version, and that version's APK. No sign-in, and nothing is sent but the request itself. sm00Z CPS reads the same
// file (sm00z/cps electron/updates.js), and the website's build.mjs writes it:
//   {"format": "sm00z-updates/1", "cps": {…}, "android": {"version": "2.2", "url": "https://…", "size": 1, "sha256": "…",
//    "notes": "…", "withdrawn": ["2.1"]}}
package app.sm00z.cps

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.net.URL

private const val BIGGEST_FILE = 65536

class Reply(val status: Int, val location: String?, val body: InputStream)
fun interface Http { fun send(url: String): Reply }

// why: for the page to choose its words (sm00z/cps static/js/phone/updates.js)
class UpdateError(val why: String, message: String) : IOException(message)

class Release(val version: String, val url: String, val size: Long, val sha256: String, val notes: String, val withdrawn: List<String>)

class UpdateFile(private val address: String, private val http: Http) {
    // Only sm00Z's own addresses, and GitHub's, which hold the files: a wrong file can't send the app elsewhere
    private fun allowed(to: String): Boolean {
        val u = try { URL(to) } catch (_: MalformedURLException) { return false }
        val h = u.host.lowercase()
        return u.protocol == "https" && u.port == -1 && u.userInfo == null &&
            (h == "sm00z.org" || h.endsWith(".sm00z.org") || h == "github.com" || h.endsWith(".githubusercontent.com"))
    }

    private fun get(first: String): InputStream {
        var url = first
        for (hop in 0..5) {
            if (!allowed(url)) throw UpdateError("answer", "an unknown address")
            val r = http.send(url)
            if (r.status == 200) return r.body
            r.body.close()
            if (r.status !in listOf(301, 302, 303, 307, 308)) throw UpdateError("answer", "the website answered ${r.status}")
            url = try { URL(URL(url), r.location ?: "").toString() } catch (_: MalformedURLException) { "" }
        }
        throw UpdateError("answer", "sent on too often")
    }

    fun newest(): Release {
        val text = get(address).use { from ->
            val b = from.readNBytesUpTo(BIGGEST_FILE + 1)
            if (b.size > BIGGEST_FILE) throw UpdateError("answer", "too long")
            b.toString(Charsets.UTF_8)
        }
        try {
            val j = JSONObject(text)
            val a = j.getJSONObject("android")
            val r = Release(a.getString("version"), a.getString("url"), a.getLong("size"), a.getString("sha256"), a.optString("notes"),
                a.optJSONArray("withdrawn")?.let { w -> (0 until w.length()).map { w.optString(it) } } ?: emptyList())
            if (j.getString("format") != "sm00z-updates/1" || !r.version.matches(Regex("""\d{1,4}(\.\d{1,4}){1,3}""")) || !r.sha256.matches(Regex("[0-9a-f]{64}")) || !allowed(r.url))
                throw UpdateError("answer", "not an update file")
            return r
        } catch (_: JSONException) {
            throw UpdateError("answer", "not an update file")
        }
    }

    fun open(r: Release): InputStream = get(r.url)
}

// InputStream.readNBytes needs Android 13
internal fun InputStream.readNBytesUpTo(most: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < most) {
        val got = read(buf, 0, minOf(buf.size, most - out.size()))
        if (got < 0) break
        out.write(buf, 0, got)
    }
    return out.toByteArray()
}

// Versions as numbers: 0.10 is newer than 0.9
// a test build is older than the release of the same version
fun isNewer(found: String, here: String, test: Boolean) = compareVersions(found, here).let { it > 0 || (it == 0 && test) }

fun compareVersions(a: String, b: String): Int {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it }
    return 0
}
