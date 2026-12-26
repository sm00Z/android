// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// Finding updates, against made-up answers of the website. Nothing is sent anywhere.
package app.sm00z.cps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFileTest {
    private val at = "https://scanner.sm00z.org/updates.json"
    private val sent = mutableListOf<String>()
    private fun reply(status: Int, body: String, location: String? = null) = Reply(status, location, body.toByteArray().inputStream())
    private fun file(vararg answers: Reply): UpdateFile {
        val next = answers.iterator()
        sent.clear()
        return UpdateFile(at) { url -> sent += url; next.next() }
    }
    private fun why(fn: () -> Unit) = assertThrows(UpdateError::class.java) { fn() }.why
    private fun text(version: String = "2.10", url: String = "https://github.com/sm00z/scanner/releases/download/v2.10/sm00Z.apk", sha: String = "a".repeat(64), format: String = "sm00z-updates/1") =
        """{"format":"$format","cps":{},"android":{"version":"$version","url":"$url","size":99,"sha256":"$sha","notes":"What's new","withdrawn":["2.9"]}}"""

    @Test fun theNewestVersion() {
        val r = file(reply(200, text())).newest()
        assertEquals("2.10", r.version); assertEquals(99, r.size); assertEquals(listOf("2.9"), r.withdrawn); assertEquals("What's new", r.notes)
        assertEquals(listOf(at), sent)
    }

    @Test fun aWrongFileIsRefused() {
        for (bad in listOf("", "<html>", "[]", "{}", text(version = "new"), text(sha = "x"), text(format = "other"), text(url = "http://github.com/x.apk"), text(url = "https://example.com/x.apk"),
            text(url = "https://sm00z.org.example.com/x"), text(url = "https://evilsm00z.org/x"), text(url = "https://user@sm00z.org/x"), text(url = "https://sm00z.org:444/x"), text() + " ".repeat(70000)))
            assertEquals(bad.take(200), "answer", why { file(reply(200, bad)).newest() })
        for (status in listOf(403, 404, 500)) assertEquals("answer", why { file(reply(status, "")).newest() })
    }

    @Test fun sentOnOnlyToKnownAddresses() {
        val r = file(reply(200, text())).newest()
        assertEquals("APK", file(reply(302, "", "https://release-assets.githubusercontent.com/x?sig=1"), reply(200, "APK")).open(r).use { it.readBytes() }.toString(Charsets.UTF_8))
        assertEquals("2.10", file(reply(301, "", "/new/updates.json"), reply(200, text())).newest().version)
        assertEquals("https://scanner.sm00z.org/new/updates.json", sent[1])
        for (to in listOf("http://release-assets.githubusercontent.com/x", "https://example.com/x", "https://evilgithubusercontent.com/x", "https://github.com.example.com/", "file:///x"))
            assertEquals(to, "answer", why { file(reply(302, "", to)).open(r) })
        assertEquals("answer", why { file(*Array(9) { reply(302, "", at) }).newest() })
    }

    @Test fun versions() {
        for ((a, b) in listOf("0.10" to "0.9", "1.0" to "0.99", "0.5.1" to "0.5", "2.1" to "0.6.5")) { assertTrue(compareVersions(a, b) > 0); assertTrue(compareVersions(b, a) < 0) }
        assertEquals(0, compareVersions("0.5", "0.5.0"))
        assertTrue(isNewer("2.1", "2.1", true)); assertFalse(isNewer("2.1", "2.1", false)); assertFalse(isNewer("2.0.3", "2.1", true)); assertTrue(isNewer("2.2", "2.1", false))
    }
}
