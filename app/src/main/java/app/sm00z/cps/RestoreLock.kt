// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The data memory's lock for one open cable (RadioGuard.kt sector()). It is closed until a restore is confirmed in
// Android's own dialog, and closes again when the restore ends, the radio restarts or the port closes.
//
// Also when open it keeps the factory calibration, unless the calibration's repair is what was confirmed. It doesn't take
// the page's word for where that is: it watches the radio's answers while the page identifies the radio (sm00z/cps
// rescue/app/rescue.js identify), and works it out by the same rule: the one page tagged 2 in stock's channel area.
// Where that isn't certain, the whole area stays as it is.
package app.sm00z.cps

class RestoreLock {
    enum class Allowed { RESTORE, REPAIR }

    private var allowed: Allowed? = null
    private val tags = HashMap<Long, Int>()		// page of the channel area -> its last byte, as the radio answered
    private var copy: Boolean? = null			// whether the radio holds a decoded copy of the calibration
    private var asked: Pair<Long, Int>? = null	// the read whose answer is awaited: address and length
    private var answer = ByteArray(0)

    @Synchronized fun allow(what: Allowed?) { allowed = what }

    // Why this sector may not be written; null when it may. data: its 4096 bytes, or none for a blank one
    @Synchronized fun refused(at: Long, data: ByteArray): String? {
        val now = allowed ?: return "a write to the data memory"
        if (at !in 0 until SIZE || at % SECTOR != 0L) return "a write outside the data memory"
        if (now == Allowed.REPAIR) return null
        if (at in AREA_FROM until AREA_TO) {
            val pages = tags.filterValues { it == CAL_TAG }.keys
            if (tags.size != PAGES || pages.size != 1) return "a write where the factory calibration may be"
            if (at in pages || (data.isNotEmpty() && data.last().toInt() == CAL_TAG)) return "a write to the factory calibration"
        }
        if (at == COPY_AT && (copy != false || isCopy(data))) return "a write to a copy of the calibration"
        return null
    }

    // A request on its way to the radio
    @Synchronized fun sent(b: ByteArray) {
        asked = null
        answer = ByteArray(0)
        val op = if (b.size > 1 && b[0].toInt() == 2) b[1].toInt() else -1
        // the boot ROM greeted, a loader started, the chip's registers written for a restart: maybe another radio next
        if (op == 0x14 || op == 0x1B || op == 0x03 || (b.isNotEmpty() && b[0].toInt() != 2)) {
            allowed = null
            tags.clear()
            copy = null
        } else if (op == 0x05 && b.size == 20 && be32(b, 6) == DATA && u8(b, 11) == DATA_CS && u8(b, 16) == 0x03) {
            val at = (u8(b, 17).toLong() shl 16) or (u8(b, 18).toLong() shl 8) or u8(b, 19).toLong()
            val n = (u8(b, 14) shl 8) or u8(b, 15)
            if ((n == 1 && at in AREA_FROM until AREA_TO && at % SECTOR == SECTOR - 1) || (n == COPY_MAGIC.size && at == COPY_AT)) asked = at to n
        }
    }

    // What the radio sends: only a whole, right answer to the one read asked for counts (02 00 len(2) sum 03, the bytes)
    @Synchronized fun received(data: ByteArray) {
        val (at, n) = asked ?: return
        answer += data
        if (answer.size < 6 + n) return
        val body = answer.copyOfRange(6, answer.size)
        val good = body.size == n && u8(answer, 0) == 2 && u8(answer, 1) == 0 && u8(answer, 2) == 0 && u8(answer, 3) == n &&
            u8(answer, 4) == (body.sumOf { it.toInt() and 0xFF } and 0xFF) && u8(answer, 5) == 3
        asked = null
        if (!good) return
        if (n == 1) tags[at - (SECTOR - 1)] = u8(body, 0) else copy = isCopy(body)
    }

    companion object {
        const val DATA = 0x140A0000L	// the data memory's bus and chip select (stub.js SSI_DATA)
        const val DATA_CS = 18
        private const val SECTOR = 4096L
        private const val SIZE = 0x1000000L
        private const val AREA_FROM = 0x1000L	// stock's channel area (rescue.js AREA)
        private const val AREA_TO = 0xC9000L
        private const val PAGES = ((AREA_TO - AREA_FROM) / SECTOR).toInt()
        private const val CAL_TAG = 2
        private const val COPY_AT = 0x710000L
        private val COPY_MAGIC = intArrayOf(0x00, 0x40, 0x00, 0x47, 0xFF, 0xFF, 0xFF, 0xFF)

        private fun isCopy(b: ByteArray) = b.size >= COPY_MAGIC.size && COPY_MAGIC.indices.all { u8(b, it) == COPY_MAGIC[it] }
        private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
        private fun be32(b: ByteArray, i: Int) = (0..3).fold(0L) { v, k -> (v shl 8) or u8(b, i + k).toLong() }
    }
}
