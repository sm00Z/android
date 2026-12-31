// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The lock on what this version of the app may do to the radio. Every byte for the cable passes through refused()
// (SerialBridge.kt), below the pages, so a mistake in a page can't get past it. It knows the requests that only read the
// radio, those that write a codeplug into the store's copy the radio isn't using, those that lock or delete a recorded call or delete a picture, and those that write a sector of the
// firmware's own part of the program memory. The data memory's sectors pass only during a restore that was confirmed in
// Android's own dialog (RestoreLock.kt). It refuses everything else, also what it doesn't know: the bootloader, the older
// ways to write a codeplug, the ID database:
//
//   the running firmware (sm00z/cps link.js, fastlink.js, calls.js; sm00z/firmware docs/spec/debuglink.md, cps-fast.md)
//     A5 5A cmd seq len(2) payload crc(2)     debug link: reading commands, the loader into RAM for an update (3.18), and a
//                                             codeplug for the store (cps-fast.md 13).
//                                             the recorded calls (calls.js) and the SSTV pictures (sstvpics.js).
//                                             The radio checks all of it before it uses it, and keeps the old one if not
//     52 area addr(4) len(2)                  codeplug read
//     43 05                                   end of a codeplug session
//   the boot ROM (stub.js)
//     02 14 00 03                             the answer to its greeting
//     02 18|1B sum 03 payload                 load the loader into RAM, start it there
//   the loader in the radio's RAM (stub.js)
//     02 op len(2) sum 03 payload             reading operations; flash commands only from READS; a sector
//                                             of the firmware (sector()), or of the data memory in a restore
//
// The boot ROM, the loader and the page's own checks are unchanged by this: a refused request simply never leaves.
package app.sm00z.cps

object RadioGuard {
    // Why these bytes may not go to the radio; null when they may
    // restore: the lock of the port they are for, which knows whether a restore was confirmed
    fun refused(b: ByteArray, restore: RestoreLock? = null): String? {
        if (b.isEmpty()) return null
        return when (u8(b, 0)) {
            0xFF -> if (b.all { it == 0xFF.toByte() }) null else "unknown bytes"	// an idle line, to test the cable
            0xA5 -> debugLink(b)
            0x52 -> if (b.size == 8) null else "a malformed read"
            0x43 -> if (b.size == 2 && u8(b, 1) == 5) null else "a control command"
            0x02 -> loader(b, restore)
            0x58 -> "a codeplug write"
            else -> "an unknown command 0x%02X".format(u8(b, 0))
        }
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun be32(b: ByteArray, i: Int) = (be16(b, i).toLong() shl 16) or be16(b, i + 2).toLong()
    private fun sum(b: ByteArray, from: Int) = (from until b.size).sumOf { u8(b, it) } and 0xFF

    // ---- the running firmware

    // One or more whole frames: several reads go out at once
    private fun debugLink(b: ByteArray): String? {
        var i = 0
        while (i < b.size) {
            if (i + 8 > b.size || u8(b, i) != 0xA5 || u8(b, i + 1) != 0x5A) return "a malformed debug link request"
            val n = u8(b, i + 4) or (u8(b, i + 5) shl 8)
            if (i + 8 + n > b.size) return "a malformed debug link request"
            debugCommand(u8(b, i + 2), b.copyOfRange(i + 6, i + 6 + n))?.let { return it }
            i += 8 + n
        }
        return null
    }

    private fun debugCommand(cmd: Int, p: ByteArray): String? = when (cmd) {
        0x01, 0x02, 0x0B, 0x0C -> null	// PING, VERSION, INFO_CHIP, READ_MEM
        0x0F -> if (p.size == 1 && u8(p, 0) == 0) null else "a storage claim"	// STORAGE INFO
        0x21 -> if (p.size == 1 && u8(p, 0) == 0) null else "a hardware option change"	// HWOPT LIST
        0x1A -> handOver(p)
        0x1C -> fast(p, true)
        else -> "debug link command 0x%02X".format(cmd)
    }

    // STUB: the running firmware takes the loader into its free RAM and starts it (0 ask, 1 length, checksum and where it
    // starts, 2 a piece, 3 start). Nothing is written to flash; what the loader may do then is loaderOp()'s
    private const val STUB_MAGIC = 0x42533743L
    private fun handOver(p: ByteArray): String? {
        val good = when (if (p.isEmpty()) -1 else u8(p, 0)) {
            0 -> p.size == 1
            1 -> p.size == 17 && le32(p, 1) == STUB_MAGIC && le32(p, 13) in SRAM_FROM until SRAM_TO && le32(p, 5) <= SRAM_TO - le32(p, 13)
            2 -> p.size in 6..64 && le32(p, 1) < SRAM_TO - SRAM_FROM
            3 -> p.size == 5 && le32(p, 1) == STUB_MAGIC
            else -> false
        }
        return if (good) null else "a start outside the RAM"
    }

    // CPS_FAST: 0 INFO, 1 SUMS, 2 READ, 8 STATUS, 10 one of the first three with the read PIN (6 digits) in front;
    // 32-36 the recorded calls: info, list, read, log, sound; 40-42 the SSTV pictures: list, read, delete
    private fun fast(p: ByteArray, pin: Boolean): String? {
        if (p.isEmpty()) return "an empty codeplug command"
        return when (val op = u8(p, 0)) {
            0, 1, 2 -> null
            37 -> if (pin) recording(p) else "a codeplug command with a PIN"
            in 40..42 -> if (pin) picture(op, p) else "a codeplug command with a PIN"
            8, in 32..36 -> if (pin) null else "a codeplug command with a PIN"
            in 3..7, 9 -> if (pin) store(op, p) else "a codeplug command with a PIN"
            10 -> if (pin && p.size > 7) fast(p.copyOfRange(7, p.size), false) else "a codeplug command with a PIN"
            else -> "codeplug command $op"
        }
    }

    // The recorded calls and the call log, which the radio keeps in areas of their own: unlock 0, lock 1, delete 2 with the
    // call it means (20 bytes, as the radio listed it), or 3, the log cleared. The radio finds the place itself
    private fun recording(p: ByteArray): String? =
        if ((p.size == 22 && u8(p, 1) in 0..2) || (p.size == 2 && u8(p, 1) == 3)) null else "a malformed change to the recordings"

    // The SSTV pictures, which the radio keeps in an area of their own: the list, two rows of one (its number, an even row), one
    // deleted (its number). The radio finds the place itself
    private fun picture(op: Int, p: ByteArray): String? {
        val good = when (op) {
            40 -> p.size == 1
            41 -> p.size == 7 && u8(p, 5) % 2 == 0 && u8(p, 6) == 0
            else -> p.size == 5
        }
        return if (good) null else "a malformed picture command"
    }

    private const val STORE = 0x40000000L	// the store's sectors as blocks, 4 KB each, up to 512 a copy
    private const val STORE_END = STORE + 512 * 4096

    // Writing a codeplug: only a session for the store (BEGIN 2), only blocks of the store. DATA, END and COMMIT name no
    // place: outside such a session the radio refuses them, and no other kind can be opened from here
    private fun store(op: Int, p: ByteArray): String? = when (op) {
        3 -> if (p.size == 2 && u8(p, 1) == 2) null else "a write outside the codeplug store"
        4 -> if (p.size == 12 && le32(p, 1).let { it in STORE until STORE_END && it % 4096 == 0L }) null else "a block outside the codeplug store"
        5 -> if (p.size in 4..64) null else "a malformed codeplug write"
        else -> if (p.size == 1) null else "a malformed codeplug write"
    }

    // ---- the boot ROM and the loader

    private const val SRAM_FROM = 0x10000L
    private const val SRAM_TO = 0x58000L

    // Flash commands that only read: read data, fast read, the status registers, the IDs
    private val READS = setOf(0x03, 0x0B, 0x05, 0x35, 0x15, 0x9F, 0x4B, 0x90, 0xAB, 0x5A)

    // What restarting the radio writes to the chip's own registers (stub.js resetChip), as address to value: no flash
    private val RESTART = setOf(
        0x18007EF4L to 0x54464F53L,	// the restart's cause, for sm00Z's log
        0x14010000L to 0x5ADA7200L, 0x14010010L to 0L, 0x14010000L to 0L,	// the watchdog off
        0x1100005CL to 0L, 0x11000030L to 4L,	// the flash bus as the boot ROM wants it
        0x11000000L to 0L,	// restart
    )

    private fun loader(b: ByteArray, restore: RestoreLock?): String? {
        if (b.size == 4) return if (b.contentEquals(byteArrayOf(2, 0x14, 0, 3))) null else "an unknown boot ROM command"
        val op = u8(b, 1)
        // the loader's frame first: a length and a sum that both fit
        if (b.size >= 6 && u8(b, 5) == 3 && be16(b, 2) == b.size - 6 && sum(b, 6) == u8(b, 4)) return loaderOp(op, b.copyOfRange(6, b.size), restore)
        if (b.size >= 8 && u8(b, 3) == 3 && sum(b, 4) == u8(b, 2)) return romOp(op, b.copyOfRange(4, b.size))
        return "a malformed loader request"
    }

    private fun romOp(op: Int, p: ByteArray): String? {
        val at = be32(p, 0)
        return when (op) {
            0x18 -> if (p.size >= 8 && at >= SRAM_FROM && at + p.size - 8 <= SRAM_TO) null else "a load outside the RAM"
            0x1B -> if (p.size == 4 && at in SRAM_FROM until SRAM_TO) null else "a start outside the RAM"
            else -> "boot ROM command 0x%02X".format(op)
        }
    }

    private fun loaderOp(op: Int, p: ByteArray, restore: RestoreLock?): String? = when (op) {
        // hello, read memory, sectors' checksums, status light, read sectors, light sequence, the board's settings
        0x01, 0x02, 0x07, 0x08, 0x09, 0x0A, 0x0D -> null
        0x03 -> if (p.size == 8 && (be32(p, 0) to le32(p, 4)) in RESTART) null else "a register write"
        0x05 -> spi(p)
        0x0E -> sector(p, restore)
        else -> "loader command 0x%02X".format(op)
    }

    private const val PROGRAM = 0x04000000L	// the program memory's bus (stub.js SSI_PROG); the data memory is on another
    private const val APP_START = 0xC000L	// below it is the bootloader, which brings a radio back after any failure
    private const val APP_END = 0x100000L

    // base(4) flags cs addr(4), then the sector's 4096 bytes, or nothing for a blank one: only the firmware's own sectors
    // of the program memory. An install on a radio with its original firmware also writes the voice codec's sectors, the
    // last of them; an update leaves those as they are (the page's c7000.js target())
    private fun sector(p: ByteArray, restore: RestoreLock?): String? {
        if (p.size != 10 && p.size != 10 + 4096) return "a malformed flash write"
        if (be32(p, 0) == RestoreLock.DATA && u8(p, 4) == 3 && u8(p, 5) == RestoreLock.DATA_CS)
            return if (restore == null) "a write to the data memory" else restore.refused(be32(p, 6), p.copyOfRange(10, p.size))
        if (be32(p, 0) != PROGRAM || u8(p, 4) != 1 || u8(p, 5) != 0) return "a write to an unknown memory"
        val at = be32(p, 6)
        return if (at in APP_START until APP_END && at % 4096 == 0L) null else "a write outside the firmware's part of the program memory"
    }

    private fun le32(b: ByteArray, i: Int) = u8(b, i).toLong() or (u8(b, i + 1).toLong() shl 8) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24)

    // base(4) flags cs txLength(2) rxLength(2) tx
    private fun spi(p: ByteArray): String? {
        if (p.size < 11 || be16(p, 6) != p.size - 10) return "a malformed flash command"
        val cmd = u8(p, 10)
        return if (cmd in READS) null else "flash command 0x%02X".format(cmd)
    }
}
