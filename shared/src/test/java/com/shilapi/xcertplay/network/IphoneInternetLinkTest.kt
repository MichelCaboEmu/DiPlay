// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.transport.EthernetPort
import com.shilapi.xcertplay.transport.IphoneEthernetPort
import com.shilapi.xcertplay.transport.Ntb16Codec
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IphoneInternetLinkTest {
    private val phone = FakeIphone()
    private val tunnel = LinkedBlockingQueue<ByteArray>()
    private val states = CopyOnWriteArrayList<UsbInternet.State>()
    private val server = ip(93, 184, 216, 34)

    private fun link(mayOpen: () -> Boolean = { true }, open: () -> EthernetPort = { phone }) = IphoneInternetLink(
        openPort = open,
        tunnel = object : OutputStream() {
            override fun write(value: Int) = error("one packet per write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) { tunnel += bytes.copyOfRange(offset, offset + length) }
        },
        mayOpen = mayOpen,
        onState = { states += it },
        log = {},
        pollMillis = 10,
    ).also { it.start() }

    @Test fun trafficOfTheHeadUnitGoesOutAndComesBackWithValidChecksums() = link().use { link ->
        await { UsbInternet.State.CONNECTED in states }
        for (protocol in listOf(Ipv4Rewrite.TCP, Ipv4Rewrite.UDP)) {
            val sent = packet(protocol, IphoneInternetLink.TUNNEL_ADDRESS, server, 40_000, 443, byteArrayOf(1, 2, 3))
            link.fromTunnel(sent.copyOf(1500), sent.size)
            val frame = phone.next()
            assertArrayEquals(phone.mac, frame.copyOf(6))
            val out = frame.copyOfRange(14, frame.size)
            assertArrayEquals("as if the leased address had sent it", packet(protocol, phone.leased, server, 40_000, 443, byteArrayOf(1, 2, 3)), out)
            // Ethernet pads short frames; the padding must not reach Android.
            phone.deliver(packet(protocol, server, phone.leased, 443, 40_000, byteArrayOf(9)) + ByteArray(6))
            assertArrayEquals(packet(protocol, server, IphoneInternetLink.TUNNEL_ADDRESS, 443, 40_000, byteArrayOf(9)), next())
        }
    }

    @Test fun nameLookupsReachTheServerTheIphoneNamed() = link().use { link ->
        await { UsbInternet.State.CONNECTED in states }
        val query = packet(Ipv4Rewrite.UDP, IphoneInternetLink.TUNNEL_ADDRESS, IphoneInternetLink.TUNNEL_DNS, 5_000, 53, byteArrayOf(7))
        link.fromTunnel(query, query.size)
        assertArrayEquals(packet(Ipv4Rewrite.UDP, phone.leased, phone.router, 5_000, 53, byteArrayOf(7)), phone.next().drop(14).toByteArray())
        phone.deliver(packet(Ipv4Rewrite.UDP, phone.router, phone.leased, 53, 5_000, byteArrayOf(8)))
        assertArrayEquals(packet(Ipv4Rewrite.UDP, IphoneInternetLink.TUNNEL_DNS, IphoneInternetLink.TUNNEL_ADDRESS, 53, 5_000, byteArrayOf(8)), next())
    }

    @Test fun anErrorAboutASentPacketNamesTheTunnelAsItsSender() = link().use {
        await { UsbInternet.State.CONNECTED in states }
        fun error(quotedSender: Int, to: Int): ByteArray {
            val quoted = packet(Ipv4Rewrite.TCP, quotedSender, server, 40_000, 443, ByteArray(0))
            val icmp = byteArrayOf(3, 4, 0, 0, 0, 0, 5, 0) + quoted.copyOf(28)
            Ipv4Rewrite.putU16(icmp, 2, Ipv4Rewrite.checksum(icmp, 0, icmp.size))
            return ipv4(1, server, to, icmp)
        }
        phone.deliver(error(phone.leased, phone.leased))
        assertArrayEquals(error(IphoneInternetLink.TUNNEL_ADDRESS, IphoneInternetLink.TUNNEL_ADDRESS), next())
    }

    @Test fun strangersAndMulticastStayOut() = link().use { link ->
        await { UsbInternet.State.CONNECTED in states }
        val multicast = packet(Ipv4Rewrite.UDP, IphoneInternetLink.TUNNEL_ADDRESS, ip(224, 0, 0, 251), 5353, 5353, byteArrayOf(1))
        link.fromTunnel(multicast, multicast.size)
        assertNull(phone.traffic.poll(100, TimeUnit.MILLISECONDS))
        phone.deliver(packet(Ipv4Rewrite.UDP, server, ip(172, 20, 10, 9), 1, 2, byteArrayOf(1)))
        phone.deliver(byteArrayOf(0x45, 0, 0x7f, 0x7f) + ByteArray(30))
        assertNull(tunnel.poll(100, TimeUnit.MILLISECONDS))
    }

    @Test fun theHotspotMayComeOnLaterAndGoAway() {
        phone.hotspot = false
        link().use {
            await { states.lastOrNull() == UsbInternet.State.HOTSPOT_OFF }
            phone.hotspot = true
            await { states.lastOrNull() == UsbInternet.State.CONNECTED }
            phone.hotspot = false
            await { states.lastOrNull() == UsbInternet.State.HOTSPOT_OFF }
            // The iPhone may hand out another address the next time.
            phone.leased = ip(172, 20, 10, 5)
            phone.hotspot = true
            await { states.lastOrNull() == UsbInternet.State.CONNECTED }
            phone.deliver(packet(Ipv4Rewrite.UDP, server, phone.leased, 1, 2, byteArrayOf(1)))
            assertNotNull(next())
        }
        assertTrue(phone.closed)
    }

    @Test fun nothingTouchesTheIphoneBeforeCarPlayRuns() {
        var opened = false
        val link = link(mayOpen = { false }) { opened = true; phone }
        Thread.sleep(150)
        link.close()
        assertFalse(opened)
        assertTrue(states.isEmpty())
    }

    @Test fun aFailureEndsOnlyTheInternet() {
        link { throw IOException("refused") }.use { await { states.toList() == listOf(UsbInternet.State.FAILED) } }
        phone.broken = true
        states.clear()
        link().use { await { states.lastOrNull() == UsbInternet.State.FAILED } }
    }

    @Test fun aLeaseIsRenewedBeforeItEndsAndGivenUpAfter() {
        var now = 0L
        val sent = ArrayList<ByteArray>()
        val dhcp = DhcpClient(phone.hostMac, 77, { now }) { sent += it }
        dhcp.poll()
        dhcp.receive(phone.answer(sent.removeAt(0))!!)
        dhcp.receive(phone.answer(sent.removeAt(0))!!)
        assertEquals(DhcpLease(phone.leased, phone.router, phone.router, phone.router, 3_600), dhcp.lease)
        now = 1_799_000; dhcp.poll()
        assertTrue(sent.isEmpty())
        now = 1_800_000; dhcp.poll()
        dhcp.receive(phone.answer(sent.removeAt(0))!!)
        now = 3_700_000; dhcp.poll()
        assertNotNull("renewed", dhcp.lease)
        now = 1_800_000 + 3_600_000; dhcp.poll()
        assertNull(dhcp.lease)
    }

    @Test fun bothFrameFormatsOfTheIphoneAreRead() {
        val frame = ByteArray(60) { it.toByte() }
        assertArrayEquals(frame, IphoneEthernetPort.parse(byteArrayOf(0, 0) + frame).single())
        assertArrayEquals(frame, IphoneEthernetPort.parse(Ntb16Codec.build(frame, 1)).single())
        assertTrue(IphoneEthernetPort.parse(byteArrayOf(0, 1, 0, 0)).isEmpty())
        assertTrue(IphoneEthernetPort.parse(ByteArray(0)).isEmpty())
        assertTrue(IphoneEthernetPort.carrierOn(byteArrayOf(4), 1))
        assertTrue(IphoneEthernetPort.carrierOn(byteArrayOf(3, 4, 3, 0), 4))
        assertFalse(IphoneEthernetPort.carrierOn(byteArrayOf(4, 3, 3, 0), 4))
        assertEquals(513, IphoneEthernetPort.paddedLength(512, 512))
        assertEquals(511, IphoneEthernetPort.paddedLength(511, 512))
    }

    private fun next(): ByteArray = requireNotNull(tunnel.poll(2, TimeUnit.SECONDS)) { "nothing reached Android" }

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "timed out; states=$states" }
            Thread.sleep(5)
        }
    }

    /** The iPhone's side: hotspot switch, DHCP server, ARP, and the traffic it was given. */
    private class FakeIphone : EthernetPort {
        override val hostMac = byteArrayOf(2, 0, 0, 0, 0, 9)
        val mac = byteArrayOf(2, 0, 0, 0, 0, 1)
        val router = ip(172, 20, 10, 1)
        @Volatile var leased = ip(172, 20, 10, 2)
        @Volatile var hotspot = true
        @Volatile var broken = false
        @Volatile var closed = false
        val traffic = LinkedBlockingQueue<ByteArray>()
        private val toHost = LinkedBlockingQueue<ByteArray>()

        override fun carrier(): Boolean = hotspot
        override fun receive(timeoutMillis: Long): List<ByteArray> {
            if (broken) throw IOException("unplugged")
            return listOfNotNull(toHost.poll(20, TimeUnit.MILLISECONDS))
        }
        override fun close() { closed = true }
        fun next(): ByteArray = requireNotNull(traffic.poll(2, TimeUnit.SECONDS)) { "nothing reached the iPhone" }
        fun deliver(packet: ByteArray) { toHost += hostMac + mac + byteArrayOf(8, 0) + packet }

        override fun send(frame: ByteArray): Boolean {
            if (Ipv4Rewrite.u16(frame, 12) == 0x0806) {
                if (Ipv4Rewrite.address(frame, 14 + 24) == router)
                    toHost += IphoneInternetLink.arp(mac, IphoneInternetLink.ANSWER, router, hostMac, leased)
            } else {
                val answer = answer(frame)
                if (answer != null) toHost += answer else traffic += frame
            }
            return true
        }

        fun answer(frame: ByteArray): ByteArray? {
            if (Ipv4Rewrite.u16(frame, 14 + 20 + 2) != 67) return null
            assertEquals("DHCP header checksum", 0, Ipv4Rewrite.checksum(frame, 14, 20))
            val asked = frame.copyOfRange(14 + 28, frame.size)
            val type = if (asked[242].toInt() == DhcpClient.DISCOVER) DhcpClient.OFFER else DhcpClient.ACK
            val reply = ByteArray(300)
            asked.copyInto(reply, 0, 0, 240)
            reply[0] = 2
            Ipv4Rewrite.putAddress(reply, 16, leased)
            fun bytes(value: Int) = ByteArray(4).also { Ipv4Rewrite.putAddress(it, 0, value) }
            (byteArrayOf(53, 1, type.toByte(), 54, 4) + bytes(router) + byteArrayOf(51, 4) + bytes(3_600) +
                byteArrayOf(3, 4) + bytes(router) + byteArrayOf(6, 4) + bytes(router) + byteArrayOf(-1)).copyInto(reply, 240)
            return hostMac + mac + byteArrayOf(8, 0) + ipv4(Ipv4Rewrite.UDP, router, -1, udp(67, 68, reply))
        }
    }

    private companion object {
        fun ip(a: Int, b: Int, c: Int, d: Int) = (a shl 24) or (b shl 16) or (c shl 8) or d

        fun udp(from: Int, to: Int, data: ByteArray) = ByteArray(8).also {
            Ipv4Rewrite.putU16(it, 0, from); Ipv4Rewrite.putU16(it, 2, to); Ipv4Rewrite.putU16(it, 4, 8 + data.size)
        } + data

        /** A packet whose checksums are computed from scratch, to compare rewritten ones with. */
        fun packet(protocol: Int, from: Int, to: Int, fromPort: Int, toPort: Int, data: ByteArray): ByteArray {
            val body = if (protocol == Ipv4Rewrite.UDP) udp(fromPort, toPort, data) else ByteArray(20).also {
                Ipv4Rewrite.putU16(it, 0, fromPort); Ipv4Rewrite.putU16(it, 2, toPort); it[12] = 0x50
            } + data
            val pseudo = ByteArray(12)
            Ipv4Rewrite.putAddress(pseudo, 0, from); Ipv4Rewrite.putAddress(pseudo, 4, to)
            pseudo[9] = protocol.toByte(); Ipv4Rewrite.putU16(pseudo, 10, body.size)
            val all = pseudo + body
            Ipv4Rewrite.putU16(body, if (protocol == Ipv4Rewrite.UDP) 6 else 16, Ipv4Rewrite.checksum(all, 0, all.size))
            return ipv4(protocol, from, to, body)
        }

        fun ipv4(protocol: Int, from: Int, to: Int, body: ByteArray): ByteArray {
            val header = ByteArray(20)
            header[0] = 0x45; header[8] = 64; header[9] = protocol.toByte()
            Ipv4Rewrite.putU16(header, 2, 20 + body.size)
            Ipv4Rewrite.putAddress(header, 12, from); Ipv4Rewrite.putAddress(header, 16, to)
            Ipv4Rewrite.putU16(header, 10, Ipv4Rewrite.checksum(header, 0, 20))
            return header + body
        }
    }
}
