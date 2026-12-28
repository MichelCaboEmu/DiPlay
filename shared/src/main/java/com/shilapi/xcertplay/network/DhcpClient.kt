// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.network

/** The network settings the iPhone's hotspot hands out. */
internal data class DhcpLease(val address: Int, val router: Int, val dns: Int, val server: Int, val seconds: Long)

/**
 * The part of DHCP (RFC 2131) a single Ethernet link needs: ask, accept, renew. The caller delivers
 * frames and calls [poll] regularly; both must be serialized.
 */
internal class DhcpClient(
    private val mac: ByteArray,
    private var transaction: Int,
    private val nowMillis: () -> Long,
    private val send: (ByteArray) -> Unit,
) {
    var lease: DhcpLease? = null
        private set
    private var offer: DhcpLease? = null
    private var asked = 0
    private var nextAsk = 0L
    private var renewAt = 0L
    private var endsAt = 0L

    fun reset() {
        lease = null
        offer = null
        asked = 0
        nextAsk = 0
        transaction++
    }

    fun poll() {
        val now = nowMillis()
        val held = lease
        if (held != null) {
            if (now >= endsAt) return reset()
            if (now >= renewAt) {
                renewAt = now + RENEW_RETRY_MILLIS
                send(message(REQUEST, held, renewing = true))
            }
            return
        }
        if (now < nextAsk) return
        nextAsk = now + ASK_AGAIN_MILLIS
        val offered = offer
        // An offer the iPhone stops answering for starts over.
        if (offered != null && asked++ < REQUESTS_PER_OFFER) send(message(REQUEST, offered, renewing = false))
        else {
            offer = null
            asked = 0
            send(message(DISCOVER, null, renewing = false))
        }
    }

    /** Whether [frame] was a DHCP answer for this client. */
    fun receive(frame: ByteArray): Boolean {
        val length = Ipv4Rewrite.length(frame, ETHERNET, frame.size - ETHERNET) ?: return false
        if (Ipv4Rewrite.protocol(frame, ETHERNET) != Ipv4Rewrite.UDP) return false
        val udp = Ipv4Rewrite.transport(frame, ETHERNET, length, 8 + OPTIONS) ?: return false
        if (Ipv4Rewrite.u16(frame, udp) != SERVER_PORT || Ipv4Rewrite.u16(frame, udp + 2) != CLIENT_PORT) return false
        val bootp = udp + 8
        if (frame[bootp].toInt() != REPLY || Ipv4Rewrite.address(frame, bootp + 4) != transaction) return true
        if (!frame.copyOfRange(bootp + 28, bootp + 34).contentEquals(mac)) return true
        val options = options(frame, bootp + OPTIONS, ETHERNET + length)
        fun address(code: Int) = options[code]?.takeIf { it.size >= 4 }?.let { Ipv4Rewrite.address(it, 0) }
        val address = Ipv4Rewrite.address(frame, bootp + 16)
        val server = address(54) ?: Ipv4Rewrite.address(frame, ETHERNET + Ipv4Rewrite.SOURCE)
        val router = address(3) ?: server
        val seconds = address(51)?.let { it.toLong() and 0xffffffffL } ?: DEFAULT_LEASE_SECONDS
        when (options[53]?.firstOrNull()?.toInt()) {
            OFFER -> if (lease == null && offer == null && address != 0) {
                offer = DhcpLease(address, router, address(6) ?: router, server, seconds)
                asked = 1
                nextAsk = nowMillis() + ASK_AGAIN_MILLIS
                send(message(REQUEST, offer, renewing = false))
            }
            ACK -> if ((lease != null || offer != null) && address != 0) {
                val time = maxOf(seconds, MIN_LEASE_SECONDS) * 1000
                lease = DhcpLease(address, router, address(6) ?: router, server, seconds)
                offer = null
                renewAt = nowMillis() + time / 2
                endsAt = nowMillis() + time
            }
            NAK -> reset()
        }
        return true
    }

    private fun message(type: Int, about: DhcpLease?, renewing: Boolean): ByteArray {
        val options = ArrayList<Byte>()
        fun option(code: Int, vararg value: Int) {
            options += code.toByte()
            options += value.size.toByte()
            value.forEach { options += it.toByte() }
        }
        fun address(code: Int, value: Int) = option(code, value ushr 24, value ushr 16, value ushr 8, value)
        option(53, type)
        if (about != null && !renewing) {
            address(50, about.address)
            address(54, about.server)
        }
        option(55, 1, 3, 6, 51)
        options += 0xff.toByte()
        val bootpLength = maxOf(OPTIONS + options.size, 300)
        val frame = ByteArray(ETHERNET + 20 + 8 + bootpLength)
        frame.fill(0xff.toByte(), 0, 6)
        mac.copyInto(frame, 6)
        Ipv4Rewrite.putU16(frame, 12, 0x0800)
        frame[ETHERNET] = 0x45
        Ipv4Rewrite.putU16(frame, ETHERNET + 2, frame.size - ETHERNET)
        frame[ETHERNET + 8] = 64
        frame[ETHERNET + 9] = Ipv4Rewrite.UDP.toByte()
        if (renewing) Ipv4Rewrite.putAddress(frame, ETHERNET + Ipv4Rewrite.SOURCE, about!!.address)
        Ipv4Rewrite.putAddress(frame, ETHERNET + Ipv4Rewrite.DESTINATION, -1)
        Ipv4Rewrite.putU16(frame, ETHERNET + 10, Ipv4Rewrite.checksum(frame, ETHERNET, 20))
        val udp = ETHERNET + 20
        Ipv4Rewrite.putU16(frame, udp, CLIENT_PORT)
        Ipv4Rewrite.putU16(frame, udp + 2, SERVER_PORT)
        Ipv4Rewrite.putU16(frame, udp + 4, 8 + bootpLength)
        val bootp = udp + 8
        frame[bootp] = 1
        frame[bootp + 1] = 1
        frame[bootp + 2] = 6
        Ipv4Rewrite.putAddress(frame, bootp + 4, transaction)
        Ipv4Rewrite.putU16(frame, bootp + 10, 0x8000) // Answer by broadcast: there is no address yet.
        if (renewing) Ipv4Rewrite.putAddress(frame, bootp + 12, about!!.address)
        mac.copyInto(frame, bootp + 28)
        Ipv4Rewrite.putAddress(frame, bootp + 236, MAGIC)
        options.toByteArray().copyInto(frame, bootp + OPTIONS)
        return frame
    }

    private fun options(bytes: ByteArray, start: Int, end: Int): Map<Int, ByteArray> {
        val result = HashMap<Int, ByteArray>()
        var at = start
        while (at < end) {
            val code = bytes[at].toInt() and 0xff
            if (code == 0) { at++; continue }
            if (code == 0xff || at + 1 >= end) break
            val next = at + 2 + (bytes[at + 1].toInt() and 0xff)
            if (next > end) break
            result[code] = bytes.copyOfRange(at + 2, next)
            at = next
        }
        return result
    }

    companion object {
        const val DISCOVER = 1
        const val OFFER = 2
        const val REQUEST = 3
        const val ACK = 5
        const val NAK = 6
        private const val ETHERNET = 14
        private const val REPLY = 2
        private const val OPTIONS = 240
        private const val MAGIC = 0x63825363
        private const val CLIENT_PORT = 68
        private const val SERVER_PORT = 67
        private const val REQUESTS_PER_OFFER = 3
        private const val ASK_AGAIN_MILLIS = 2_000L
        private const val RENEW_RETRY_MILLIS = 30_000L
        private const val MIN_LEASE_SECONDS = 60L
        private const val DEFAULT_LEASE_SECONDS = 3_600L
    }
}
