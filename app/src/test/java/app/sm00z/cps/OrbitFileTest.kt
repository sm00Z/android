// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 The sm00Z Authors
// The orbit data's download, against made-up answers. Nothing is sent anywhere.
package app.sm00z.cps

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class OrbitFileTest {
    private val sent = mutableListOf<String>()
    private fun ask(what: String, status: Int = 200, body: String = "OBJECT_NAME\n", location: String? = null): OrbitFile.Answer =
        OrbitFile { url -> sent += url; Reply(status, location, body.toByteArray().inputStream()) }.get(what)

    @Test fun onlyTheOneAddress() {
        assertEquals("OBJECT_NAME\n", ask("amateur").text)
        assertEquals(200, ask("25544").status)
        assertEquals(listOf("https://celestrak.org/NORAD/elements/gp.php?GROUP=amateur&FORMAT=csv", "https://celestrak.org/NORAD/elements/gp.php?CATNR=25544&FORMAT=csv"), sent)
    }

    @Test fun nothingElseIsAsked() {
        for (what in listOf("", "0", "active", "AMATEUR", "amateur ", " 25544", "25544&GROUP=active", "25544\n", "12345678901", "-1", "1.5", "https://example.com/", "../x", "\u0661")) assertEquals(what, 400, ask(what).status)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun whatCanGoWrong() {
        for (status in listOf(301, 302, 307, 403, 404, 500)) {
            val a = ask("amateur", status, "somewhere else", "https://example.com/")
            assertEquals(status, a.status)
            assertEquals("", a.text)
        }
        assertEquals("sent on nowhere", 6, sent.size)
        assertEquals("too long", 413, ask("amateur", body = "x".repeat(1_000_001)).status)
        assertEquals(1_000_000, ask("amateur", body = "x".repeat(1_000_000)).text.length)
        val offline = OrbitFile { throw IOException("no network") }.get("amateur")
        assertEquals(0, offline.status)
    }
}
