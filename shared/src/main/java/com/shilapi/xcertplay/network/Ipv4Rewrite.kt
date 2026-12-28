// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.network

/**
 * Changes the addresses of IPv4 packets in place and keeps their checksums right (RFC 1624).
 * The tunnel's address is fixed when CarPlay starts, before the iPhone hands out the real one.
 */
internal object Ipv4Rewrite {
    const val SOURCE = 12
    const val DESTINATION = 16
    const val TCP = 6
    const val UDP = 17
    private const val ICMP = 1

    /** The length of the valid packet at the start of [bytes] after [offset], or null. */
    fun length(bytes: ByteArray, offset: Int, available: Int): Int? {
        if (available < 20 || (bytes[offset].toInt() and 0xf0) != 0x40) return null
        val header = headerLength(bytes, offset)
        val total = u16(bytes, offset + 2)
        return total.takeIf { header >= 20 && it in header..available }
    }

    fun headerLength(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0x0f) * 4
    fun protocol(bytes: ByteArray, offset: Int): Int = bytes[offset + 9].toInt() and 0xff
    fun address(bytes: ByteArray, at: Int): Int = (u16(bytes, at) shl 16) or u16(bytes, at + 2)

    /** The transport header's offset, or null for a later fragment, which has none. */
    fun transport(bytes: ByteArray, offset: Int, length: Int, needed: Int): Int? {
        if (u16(bytes, offset + 6) and 0x1fff != 0) return null
        val header = headerLength(bytes, offset)
        return if (header + needed <= length) offset + header else null
    }

    fun replace(bytes: ByteArray, offset: Int, length: Int, field: Int, to: Int) {
        val from = address(bytes, offset + field)
        if (from == to) return
        putAddress(bytes, offset + field, to)
        update(bytes, offset + 10, from, to)
        when (protocol(bytes, offset)) {
            TCP -> transport(bytes, offset, length, 18)?.let { update(bytes, it + 16, from, to) }
            UDP -> transport(bytes, offset, length, 8)?.let {
                // Zero means that the sender left the checksum out.
                if (u16(bytes, it + 6) != 0) {
                    update(bytes, it + 6, from, to)
                    if (u16(bytes, it + 6) == 0) putU16(bytes, it + 6, 0xffff)
                }
            }
        }
    }

    /**
     * An ICMP error quotes the packet it is about. Without its real sender, Android ignores errors such as
     * "packet too big". The quoted header's own checksum absorbs the change, so ICMP's stays right.
     */
    fun replaceQuotedSource(bytes: ByteArray, offset: Int, length: Int, from: Int, to: Int) {
        if (protocol(bytes, offset) != ICMP) return
        val icmp = transport(bytes, offset, length, 8 + 20) ?: return
        if (bytes[icmp].toInt() !in intArrayOf(3, 11, 12)) return
        val quoted = icmp + 8
        if ((bytes[quoted].toInt() and 0xf0) != 0x40 || address(bytes, quoted + SOURCE) != from) return
        putAddress(bytes, quoted + SOURCE, to)
        update(bytes, quoted + 10, from, to)
    }

    fun checksum(bytes: ByteArray, offset: Int, length: Int, initial: Int = 0): Int {
        var sum = initial
        var at = offset
        while (at + 1 < offset + length) {
            sum += u16(bytes, at)
            at += 2
        }
        if (length % 2 == 1) sum += (bytes[at].toInt() and 0xff) shl 8
        return fold(sum).inv() and 0xffff
    }

    fun u16(bytes: ByteArray, at: Int): Int = ((bytes[at].toInt() and 0xff) shl 8) or (bytes[at + 1].toInt() and 0xff)

    fun putU16(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value ushr 8).toByte()
        bytes[at + 1] = value.toByte()
    }

    fun putAddress(bytes: ByteArray, at: Int, value: Int) {
        putU16(bytes, at, value ushr 16)
        putU16(bytes, at + 2, value)
    }

    private fun update(bytes: ByteArray, at: Int, from: Int, to: Int) {
        val sum = (u16(bytes, at).inv() and 0xffff) +
            ((from ushr 16).inv() and 0xffff) + (from.inv() and 0xffff) +
            (to ushr 16) + (to and 0xffff)
        putU16(bytes, at, fold(sum).inv() and 0xffff)
    }

    private fun fold(value: Int): Int {
        var sum = value
        while (sum ushr 16 != 0) sum = (sum and 0xffff) + (sum ushr 16)
        return sum
    }
}
