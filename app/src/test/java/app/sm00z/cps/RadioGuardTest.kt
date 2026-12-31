// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The lock against the requests the pages really send. reads.txt, store.txt, firmware.txt, calls.txt and writes.txt come from simulated radios
// (sm00z/cps sm00z/qa/requests.mjs); the rest is made here.
package app.sm00z.cps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioGuardTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun requests(file: String) = javaClass.getResource("/$file")!!.readText().trim().lines().map { hex(it) }
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun sum(p: ByteArray) = p.sumOf { it.toInt() and 0xFF } and 0xFF
    private fun loader(op: Int, vararg p: Int) = bytes(2, op, p.size shr 8, p.size and 255, sum(bytes(*p)), 3) + bytes(*p)
    private fun rom(op: Int, vararg p: Int) = bytes(2, op, sum(bytes(*p)), 3) + bytes(*p)
    private fun flash(vararg tx: Int) = loader(5, 0x14, 0x0A, 0, 0, 3, 18, 0, tx.size, 0, 4, *tx)
    private fun link(cmd: Int, vararg p: Int) = bytes(0xA5, 0x5A, cmd, 0x41, p.size, 0, *p, 0, 0)

    @Test fun everythingTheReadingPagesSendPasses() {
        val all = requests("reads.txt")
        assertTrue(all.size > 40)
        for (r in all) assertNull(r.joinToString("") { "%02x".format(it) }.take(80), RadioGuard.refused(r))
    }

    @Test fun aCodeplugForTheStorePasses() {
        val all = requests("store.txt")
        for (op in listOf(3, 4, 5, 6, 7)) assertTrue("op $op", all.any { it[0] == 0xA5.toByte() && it[6].toInt() == op })
        for (r in all) assertNull(r.joinToString("") { "%02x".format(it) }.take(80), RadioGuard.refused(r))
    }

    @Test fun nothingOutsideTheStore() {
        for (mode in 0..255) assertEquals("begin $mode", mode == 2, RadioGuard.refused(link(0x1C, 3, mode)) == null)
        assertNotNull(RadioGuard.refused(link(0x1C, 3)))
        assertNotNull(RadioGuard.refused(link(0x1C, 3, 2, 0)))
        fun block(at: Long) = RadioGuard.refused(link(0x1C, 4, *IntArray(4) { (at shr (8 * it)).toInt() and 255 }, 1, 9, 0, 0, 0, 0, 0))
        assertNull(block(0x40000000L)); assertNull(block(0x40000000L + 511 * 4096))
        // past a copy, between sectors, the open-firmware codeplug, the ID database, the calibration, the last address
        for (at in listOf(0x40000000L + 512 * 4096, 0x40000800L, 0L, 0x3000L, 0x20000L, 0x70000L, 0x3FFFF000L, 0x710000L, 0x80000000L, 0xC0000000L, 0xFFFFF000L))
            assertNotNull("%x".format(at), block(at))
        assertNotNull("a block that says too little", RadioGuard.refused(link(0x1C, 4, 0, 0, 0, 0x40)))
        assertNotNull("too much data", RadioGuard.refused(link(0x1C, 5, *IntArray(64))))
        for (op in 3..9) if (op != 8) assertNotNull("$op with a PIN", RadioGuard.refused(link(0x1C, 10, 1, 2, 3, 4, 5, 6, op, 2)))
    }

    @Test fun picturesAreListedReadAndDeleted() {
        val all = requests("pictures.txt")
        assertEquals(setOf(40, 41, 42), all.map { it[6].toInt() }.toSet())
        for (r in all) assertNull(r.joinToString("") { "%02x".format(it) }.take(80), RadioGuard.refused(r))
        // each only in its own length: the number, and the row, an even one of at most 256
        for ((op, size) in listOf(40 to 0, 41 to 6, 42 to 4)) for (n in 0..60) assertEquals("$op with $n bytes", n == size, RadioGuard.refused(link(0x1C, op, *IntArray(n))) == null)
        for (row in 0..0xFFFF) assertEquals("row $row", row < 256 && row % 2 == 0, RadioGuard.refused(link(0x1C, 41, 7, 0, 0, 0, row and 255, row shr 8)) == null)
        assertNull(RadioGuard.refused(link(0x1C, 42, 255, 255, 255, 255)))
        assertNotNull("with a PIN", RadioGuard.refused(link(0x1C, 10, 1, 2, 3, 4, 5, 6, 42, 1, 0, 0, 0)))
        assertNotNull("a write behind one", RadioGuard.refused(link(0x1C, 42, 1, 0, 0, 0) + link(0x1C, 3, 1)))
        for (op in listOf(38, 39, 43, 44, 45)) for (n in 0..40) assertNotNull("$op", RadioGuard.refused(link(0x1C, op, *IntArray(n))))
    }

    @Test fun recordedCallsAreLockedAndDeleted() {
        val all = requests("calls.txt")
        assertEquals(setOf(0, 1, 2, 3), all.map { it[7].toInt() }.toSet())
        for (r in all) assertNull(r.joinToString("") { "%02x".format(it) }.take(80), RadioGuard.refused(r))
        val call = IntArray(20) { it }
        for (what in 0..255) assertEquals("a call: $what", what in 0..2, RadioGuard.refused(link(0x1C, 37, what, *call)) == null)
        for (what in 0..255) assertEquals("no call: $what", what == 3, RadioGuard.refused(link(0x1C, 37, what)) == null)
        for (size in 0..40) if (size != 20) assertNotNull("$size bytes", RadioGuard.refused(link(0x1C, 37, 2, *IntArray(size))))
        assertNotNull(RadioGuard.refused(link(0x1C, 37)))
        assertNotNull("with a PIN", RadioGuard.refused(link(0x1C, 10, 1, 2, 3, 4, 5, 6, 37, 2, *call)))
    }

    @Test fun everyOtherRequestThatChangedARadioIsRefused() {
        val all = requests("writes.txt")
        assertTrue(all.size > 5)
        for (r in all) assertNotNull(r.joinToString("") { "%02x".format(it) }.take(80), RadioGuard.refused(r))
    }

    private fun sector(at: Long, size: Int = 4096, base: Int = 4, flags: Int = 1, cs: Int = 0) =
        RadioGuard.refused(loader(0x0E, base, 0, 0, 0, flags, cs, *IntArray(4) { (at shr (24 - 8 * it)).toInt() and 255 }, *IntArray(size) { 7 }))

    @Test fun aFirmwarePasses() {
        val all = requests("firmware.txt")
        assertTrue(all.size > 3)
        for (r in all) {
            assertEquals(0x0E, r[1].toInt())
            assertNull(RadioGuard.refused(r))
        }
    }

    @Test fun nothingButTheFirmwaresSectors() {
        // every sector of both chips' addresses: the bootloader below, everything above
        for (n in 0L until 0x1000000L / 4096) {
            val firmware = n in 0xCL..0xFFL
            assertEquals("%x".format(n * 4096), firmware, sector(n * 4096, 0) == null)
            assertNotNull("data memory %x".format(n * 4096), RadioGuard.refused(loader(0x0E, 0x14, 0x0A, 0, 0, 3, 18, 0, (n shr 4).toInt() and 255, (n shl 4).toInt() and 255, 0)))
        }
        assertNull(sector(0xC000)); assertNull(sector(0xFF000))
        for (at in listOf(0xBFFFL, 0xC001L, 0xC100L, 0xC800L, 0x100000L, 0x1000C000L, 0x8000C000L, 0xFFFFF000L)) assertNotNull("%x".format(at), sector(at))
        for (size in listOf(1, 256, 4095, 4097, 8192)) assertNotNull("$size bytes", sector(0xC000, size))
        for (base in 0..255) assertEquals("bus $base", base == 4, sector(0xC000, 0, base = base) == null)
        for (flags in 0..255) assertEquals("flags $flags", flags == 1, sector(0xC000, 0, flags = flags) == null)
        for (cs in 1..255) assertNotNull("chip select $cs", sector(0xC000, 0, cs = cs))
        assertNotNull("too short", RadioGuard.refused(loader(0x0E, 4, 0, 0, 0, 1, 0, 0)))
    }

    @Test fun flashCommands() {
        for (read in listOf(0x03, 0x05, 0x9F, 0x4B)) assertNull(RadioGuard.refused(flash(read, 0, 0, 0)))
        // write enable, status writes, page programs, erases, chip erase, security registers, reset
        for (write in listOf(0x06, 0x50, 0x01, 0x31, 0x11, 0x02, 0x32, 0x20, 0x52, 0xD8, 0x60, 0xC7, 0x42, 0x44, 0x66, 0x99, 0xB9))
            assertNotNull("%02x".format(write), RadioGuard.refused(flash(write, 0, 0, 0)))
        assertNotNull("a sector of the data memory", RadioGuard.refused(loader(0x0E, 0x14, 0x0A, 0, 0, 3, 18, 0, 0, 0, 0)))
        assertNotNull("another register", RadioGuard.refused(loader(3, 0x14, 0x0A, 0, 0, 0, 0, 0, 0)))
        for (op in 0..255) if (op !in setOf(1, 2, 7, 8, 9, 10, 13)) assertNotNull("loader $op", RadioGuard.refused(loader(op, 0, 0, 0, 0, 0, 0, 0, 0)))
    }

    @Test fun bootRom() {
        assertNull(RadioGuard.refused(bytes(2, 0x14, 0, 3)))
        assertNull(RadioGuard.refused(rom(0x18, 0, 1, 0, 0, 0, 0, 0, 0x40, *IntArray(256) { it })))
        assertNotNull("a load at the program flash", RadioGuard.refused(rom(0x18, 3, 0, 0xC0, 0, 0, 0, 0, 0x40, *IntArray(256) { it })))
        assertNotNull("a load past the RAM's end", RadioGuard.refused(rom(0x18, 0, 5, 0x7F, 0x80, 0, 0, 0, 0x40, *IntArray(256) { it })))
        assertNotNull(RadioGuard.refused(rom(0x1B, 3, 0, 0xC0, 0)))
        for (op in 0..255) if (op != 0x18 && op != 0x1B) assertNotNull("ROM $op", RadioGuard.refused(rom(op, 0, 1, 0, 0)))
    }

    @Test fun runningFirmware() {
        assertNull(RadioGuard.refused(link(0x1C, 10, 1, 2, 3, 4, 5, 6, 2, 0, 0, 0, 0)))	// a read with the PIN
        assertNotNull("a write behind a PIN", RadioGuard.refused(link(0x1C, 10, 1, 2, 3, 4, 5, 6, 3, 0)))
        assertNotNull("a write behind a read", RadioGuard.refused(link(2) + link(0x1C, 3, 0)))
        assertNotNull("another write behind the store's", RadioGuard.refused(link(0x1C, 3, 2) + link(0x1C, 3, 1)))
        for (op in 0..255) if (op !in setOf(0, 1, 2, 8) && op !in 32..36) assertNotNull("fast $op", RadioGuard.refused(link(0x1C, op, 0)))	// (3 to 9 with a wrong length)
        for (cmd in 0..255) if (cmd !in setOf(1, 2, 0x0B, 0x0C, 0x1C)) assertNotNull("command $cmd", RadioGuard.refused(link(cmd, 1, 0, 0)))
        for (control in 0..255) assertEquals(control == 5, RadioGuard.refused(bytes(0x43, control)) == null)
        for (step in 1..3) assertNotNull(RadioGuard.refused(bytes(0x58, step, 0, 7, 0)))
    }

    @Test fun theLoaderFromTheRunningFirmware() {
        val magic = intArrayOf(0x43, 0x37, 0x53, 0x42)
        fun begin(size: Int, at: Int) = RadioGuard.refused(link(0x1A, 1, *magic, size and 255, size shr 8 and 255, size shr 16, 0, 1, 2, 3, 4, at and 255, at shr 8 and 255, at shr 16 and 255, at shr 24 and 255))
        assertNull(RadioGuard.refused(link(0x1A, 0)))
        assertNull(begin(3000, 0x17000))
        for (at in listOf(0, 0xFFFF, 0x58000, 0x0300C000, 0x04000000)) assertNotNull("%x".format(at), begin(3000, at))
        assertNotNull("past the RAM's end", begin(0x50000, 0x17000))
        assertNull(RadioGuard.refused(link(0x1A, 2, 0, 0, 0, 0, 1, 2, 3)))
        assertNull(RadioGuard.refused(link(0x1A, 3, *magic)))
        assertNotNull(RadioGuard.refused(link(0x1A, 3, 1, 2, 3, 4)))
        for (op in 4..255) assertNotNull("$op", RadioGuard.refused(link(0x1A, op, *magic)))
    }

    @Test fun whatItDoesNotKnow() {
        for (first in 0..0xFE) assertNotNull("$first", RadioGuard.refused(bytes(first, 1, 2)))
        assertNotNull("a request cut short", RadioGuard.refused(link(2).copyOf(7)))
        assertNotNull("bytes behind a request", RadioGuard.refused(link(2) + bytes(0x58, 1, 0, 0, 0)))
        assertNotNull("bytes behind a read", RadioGuard.refused(bytes(0x52, 1, 0, 0, 0, 0, 0, 16) + bytes(0x58, 1, 0, 0, 0)))
    }
}
