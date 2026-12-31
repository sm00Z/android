// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 The sm00Z Authors
// The satellites' orbit data from celestrak.org, a free public source, for the Satellites page (sm00z/cps
// static/js/codeplug/satellites.js), which can't reach the internet itself: only when its button is tapped. The page says which
// satellites, never an address: only this one can be asked. Nothing is sent but the request. Without Android in it (OrbitFileTest.kt)
package app.sm00z.cps

import java.io.IOException

private const val PLACE = "https://celestrak.org/NORAD/elements/gp.php"
private const val BIGGEST_ORBITS = 1_000_000

class OrbitFile(private val http: Http) {
    // status: the website's, 0 when it couldn't be reached
    class Answer(val status: Int, val text: String)

    // what: "amateur" for the file with the amateur radio satellites, or one satellite's catalog number
    fun get(what: String): Answer {
        val which = when {
            what == "amateur" -> "GROUP=amateur"
            what.matches(Regex("[1-9][0-9]{0,9}")) -> "CATNR=$what"
            else -> return Answer(400, "")
        }
        return try {
            val r = http.send("$PLACE?$which&FORMAT=csv")
            r.body.use { from ->
                if (r.status != 200) return Answer(r.status, "")	// also when it sends on to another address: that one isn't asked
                val b = from.readNBytesUpTo(BIGGEST_ORBITS + 1)
                if (b.size > BIGGEST_ORBITS) Answer(413, "") else Answer(200, b.toString(Charsets.UTF_8))
            }
        } catch (_: IOException) {
            Answer(0, "")
        }
    }
}
