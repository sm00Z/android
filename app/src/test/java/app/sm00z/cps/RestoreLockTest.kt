// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The data memory's lock against whole restores of simulated radios, in order and with the radio's answers (restore.txt,
// sm00z/cps sm00z/qa/requests.mjs), and against what a restore must never do.
package app.sm00z.cps

import app.sm00z.cps.RestoreLock.Allowed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CAL = 0x7C000L
private const val COPY = 0x710000L

class RestoreLockTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun sum(p: ByteArray) = p.sumOf { it.toInt() and 0xFF } and 0xFF
    private fun loader(op: Int, p: ByteArray) = bytes(2, op, p.size shr 8, p.size and 255, sum(p), 3) + p
    private fun sector(at: Long, data: ByteArray = ByteArray(0)) =
        loader(0x0E, bytes(0x14, 0x0A, 0, 0, 3, 18, (at shr 24).toInt(), (at shr 16).toInt(), (at shr 8).toInt(), at.toInt()) + data)
    private fun read(at: Long, n: Int) = loader(5, bytes(0x14, 0x0A, 0, 0, 3, 18, 0, 4, 0, n, 3, (at shr 16).toInt(), (at shr 8).toInt(), at.toInt()))
    private fun answer(vararg b: Int) = bytes(2, 0, 0, b.size, sum(bytes(*b)), 3, *b)
    private fun isData(b: ByteArray) = b.size > 11 && b[0].toInt() == 2 && b[1].toInt() == 0x0E && b[6].toInt() == 0x14

    private val runs = javaClass.getResource("/restore.txt")!!.readText().trim().lines()
        .fold(LinkedHashMap<String, MutableList<String>>()) { m, l -> if (l == "# normal" || l == "# repair") m[l.drop(2)] = mutableListOf() else m.values.last().add(l); m }

    // Sends a whole run through the lock; the data memory's sectors it refused
    private fun play(run: String, allowed: Allowed?): Pair<Int, List<Long>> {
        val lock = RestoreLock()
        val refused = mutableListOf<Long>()
        var data = 0
        for (l in runs.getValue(run)) when {
            l == "# confirmed" -> lock.allow(allowed)
            l.startsWith("< ") -> hex(l.drop(2)).let { b -> for (i in b.indices) lock.received(byteArrayOf(b[i])) }	// in pieces, as a cable gives them
            else -> {
                val b = hex(l.drop(2))
                val why = RadioGuard.refused(b, lock)
                if (isData(b)) {
                    data++
                    if (why != null) refused += (0..3).fold(0L) { v, i -> (v shl 8) or (b[12 + i].toLong() and 0xFF) }
                } else assertNull(why)
                if (why == null) lock.sent(b)
            }
        }
        return data to refused
    }

    @Test fun aConfirmedRestorePasses() {
        val (data, refused) = play("normal", Allowed.RESTORE)
        assertTrue(data >= 2)
        assertEquals(emptyList<Long>(), refused)
    }

    @Test fun nothingWithoutAndroidsQuestion() {
        for (run in listOf("normal", "repair")) play(run, null).let { (data, refused) -> assertEquals(data, refused.size) }
    }

    @Test fun onlyARepairWritesTheCalibration() {
        assertEquals(listOf(CAL), play("repair", Allowed.RESTORE).second)
        assertEquals(emptyList<Long>(), play("repair", Allowed.REPAIR).second)
    }

    // A radio whose channel area answers with these tags
    private fun radio(cal: List<Long> = listOf(CAL), skip: Long = -1, copy: IntArray? = IntArray(8)) = RestoreLock().also { lock ->
        for (at in 0x1000L until 0xC9000L step 4096) if (at != skip) {
            lock.sent(read(at + 4095, 1))
            lock.received(answer(if (at in cal) 2 else 7))
        }
        if (copy != null) {
            lock.sent(read(COPY, 8))
            lock.received(answer(*copy))
        }
        lock.allow(Allowed.RESTORE)
    }
    private fun RestoreLock.no(at: Long, data: ByteArray = ByteArray(0)) = RadioGuard.refused(sector(at, data), this)

    @Test fun theCalibrationStays() {
        val lock = radio()
        for (at in 0L until 0x1000000L step 4096) assertEquals("%x".format(at), at == CAL, lock.no(at) != null)
        assertNotNull("another page made the calibration", lock.no(0x5000, ByteArray(4096) { 2 }))
        assertNull(lock.no(0x5000, ByteArray(4096) { 7 }))
        for (at in listOf(-4096L, 0x1000000L, 0x1001L, 0x5800L)) assertNotNull(lock.no(at))
        assertNotNull("a sector cut short", lock.no(0x5000, ByteArray(4095)))
    }

    @Test fun whereItIsNotCertainTheWholeAreaStays() {
        for (lock in listOf(radio(cal = emptyList()), radio(cal = listOf(CAL, 0x9000)), radio(skip = 0x3000), RestoreLock().apply { allow(Allowed.RESTORE) })) {
            for (at in 0x1000L until 0xC9000L step 4096) assertNotNull("%x".format(at), lock.no(at))
            assertNull(lock.no(0x800000)); assertNull(lock.no(0xC9000)); assertNull(lock.no(0))
        }
    }

    @Test fun aCopyOfTheCalibrationStays() {
        val magic = intArrayOf(0x00, 0x40, 0x00, 0x47, 0xFF, 0xFF, 0xFF, 0xFF)
        assertNotNull(radio(copy = magic).no(COPY))
        assertNotNull("not known", radio(copy = null).no(COPY))
        assertNotNull("one from the backup", radio().no(COPY, bytes(*magic) + ByteArray(4088)))
        assertNull(radio().no(COPY, ByteArray(4096) { 1 }))
    }

    @Test fun aDamagedAnswerDoesNotCount() {
        val lock = radio(skip = 0x3000)
        lock.sent(read(0x3FFF, 1)); lock.received(bytes(2, 0, 0, 1, 9, 3, 7))	// a wrong sum
        assertNotNull(lock.no(0x5000))
        lock.sent(read(0x3FFF, 1)); lock.received(answer(7) + bytes(1))	// more than was asked for
        assertNotNull(lock.no(0x5000))
        lock.received(answer(7))	// asked for by nothing
        assertNotNull(lock.no(0x5000))
        lock.sent(read(0x3FFF, 1)); lock.received(answer(7))
        assertNull(lock.no(0x5000))
    }

    @Test fun itClosesAgain() {
        val over = radio().apply { allow(null) }
        assertNotNull(over.no(0x800000))
        val rom = bytes(2, 0x14, 0, 3)	// another radio may be on the cable
        val restart = loader(3, bytes(0x11, 0, 0, 0, 0, 0, 0, 0))
        val running = bytes(0xA5, 0x5A, 1, 0, 0, 0, 0, 0)
        for (b in listOf(rom, restart, running)) {
            val lock = radio()
            lock.sent(b)
            assertNotNull(lock.no(0x800000))
            lock.allow(Allowed.RESTORE)
            assertNotNull("it knows nothing of this radio", lock.no(0x5000))
        }
        val lock = radio()
        lock.sent(loader(1, ByteArray(0))); lock.sent(sector(0x800000))
        assertNull("the loader's other requests don't close it", lock.no(0x801000))
    }

    @Test fun neverTheBootloader() {
        val lock = radio().apply { allow(Allowed.REPAIR) }
        for (at in 0L until 0xC000L step 4096) {
            val p = bytes(4, 0, 0, 0, 1, 0, 0, 0, (at shr 8).toInt(), at.toInt())
            assertNotNull(RadioGuard.refused(loader(0x0E, p), lock))
        }
        for (flags in 0..255) for (cs in listOf(0, 17, 18, 19)) if (flags != 3 || cs != 18)
            assertNotNull(RadioGuard.refused(loader(0x0E, bytes(0x14, 0x0A, 0, 0, flags, cs, 0, 0x80, 0, 0)), lock))
    }
}
