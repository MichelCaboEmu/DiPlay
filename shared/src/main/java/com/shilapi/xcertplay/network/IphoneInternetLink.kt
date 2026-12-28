// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.transport.EthernetPort
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Carries the head unit's IPv4 traffic between the CarPlay tunnel and the iPhone's hotspot over USB.
 *
 * It opens the port only once [mayOpen] says that CarPlay runs, and keeps its failures to itself:
 * CarPlay must work the same with and without internet. The tunnel's packets wait in a short queue,
 * so an iPhone that stops taking them never holds up the thread that also carries CarPlay.
 */
internal class IphoneInternetLink(
    private val openPort: () -> EthernetPort,
    private val tunnel: OutputStream,
    private val mayOpen: () -> Boolean,
    private val onState: (UsbInternet.State) -> Unit,
    private val log: (String) -> Unit,
    private val pollMillis: Long = 1_000,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) : Closeable {
    private class Route(val lease: DhcpLease, val routerMac: ByteArray)

    @Volatile private var running = true
    @Volatile private var port: EthernetPort? = null
    @Volatile private var route: Route? = null
    private var state: UsbInternet.State? = null
    private val outbound = ArrayBlockingQueue<ByteArray>(QUEUED_PACKETS)
    private val lock = Any()
    private lateinit var dhcp: DhcpClient
    private var arpAskedAt = 0L
    private val workers = ArrayList<Thread>()
    private val control = Thread(::runControl, "iphone-net-control").apply { isDaemon = true }

    fun start() = control.start()

    /** Takes one IPv4 packet from the tunnel; drops it when there is no internet or the queue is full. */
    fun fromTunnel(packet: ByteArray, length: Int) {
        if (route != null) outbound.offer(packet.copyOf(length))
    }

    override fun close() {
        if (!running) return
        running = false
        // The workers must be out of USB and the tunnel before either closes.
        val threads = synchronized(workers) { workers.toList() } + control
        threads.forEach { it.interrupt() }
        threads.filter { it !== Thread.currentThread() }.forEach {
            runCatching { it.join(JOIN_MILLIS) }.onFailure { Thread.currentThread().interrupt() }
        }
        port?.close()
        port = null
        route = null
    }

    private fun runControl() {
        try {
            while (running && !mayOpen()) Thread.sleep(pollMillis)
            Thread.sleep(SETTLE_POLLS * pollMillis)
            val opened = open() ?: return
            var carrier: Boolean? = null
            var unanswered = 0
            while (running) {
                val now = opened.carrier()
                if (now == null) {
                    if (++unanswered == UNANSWERED_CHECKS) log("iPhone internet: the iPhone does not answer the hotspot check")
                } else unanswered = 0
                // One lost answer is not a lost hotspot.
                val on = if (now == null && unanswered < UNANSWERED_CHECKS) carrier else now == true
                if (on != null && on != carrier) {
                    carrier = on
                    log("iPhone internet: hotspot ${if (on) "on" else "off"}")
                    synchronized(lock) { dhcp.reset(); route = null }
                    report(if (on) UsbInternet.State.CONNECTING else UsbInternet.State.HOTSPOT_OFF)
                }
                if (carrier == true) keepRoute(opened)
                Thread.sleep(pollMillis)
            }
        } catch (_: InterruptedException) {
            // close() ends the link.
        } catch (error: Exception) {
            stopWith(error)
        }
    }

    private fun open(): EthernetPort? {
        var failure: Exception? = null
        repeat(OPEN_ATTEMPTS) {
            if (!running) return null
            try {
                val opened = openPort()
                dhcp = DhcpClient(opened.hostMac, nowMillis().toInt(), nowMillis) { frame -> opened.send(frame) }
                port = opened
                log("iPhone internet: USB link open")
                synchronized(workers) {
                    if (!running) return null
                    workers += worker("iphone-net-in") { receive(opened) }
                    workers += worker("iphone-net-out") { transmit(opened) }
                }
                return opened
            } catch (error: IOException) {
                failure = error
                Thread.sleep(OPEN_RETRY_POLLS * pollMillis)
            }
        }
        failure?.let(::stopWith)
        return null
    }

    private fun worker(name: String, body: () -> Unit) = Thread({
        try {
            body()
        } catch (_: InterruptedException) {
            // close() ends the link.
        } catch (error: Exception) {
            stopWith(error)
        }
    }, name).apply { isDaemon = true; start() }

    private fun stopWith(error: Exception) {
        if (!running) return
        route = null
        log("iPhone internet: stopped, ${error.javaClass.simpleName}: ${error.message}")
        report(UsbInternet.State.FAILED)
        control.interrupt()
    }

    private fun keepRoute(port: EthernetPort) {
        val lease = synchronized(lock) {
            dhcp.poll()
            dhcp.lease.also { if (it == null) route = null }
        }
        if (lease == null) return report(UsbInternet.State.CONNECTING)
        val now = nowMillis()
        val known = route?.lease == lease
        if (!known || now - arpAskedAt >= ARP_REFRESH_MILLIS) {
            arpAskedAt = now
            port.send(arp(port.hostMac, REQUEST, lease.address, BROADCAST, lease.router))
        }
        if (known) report(UsbInternet.State.CONNECTED)
    }

    private fun receive(port: EthernetPort) {
        while (running) for (frame in port.receive(RECEIVE_MILLIS)) if (frame.size >= ETHERNET + 20) {
            when (Ipv4Rewrite.u16(frame, 12)) {
                IPV4 -> receiveIpv4(frame)
                ARP -> receiveArp(port, frame)
            }
        }
    }

    private fun receiveIpv4(frame: ByteArray) {
        if (synchronized(lock) { dhcp.receive(frame) }) return
        val lease = route?.lease ?: return
        val length = Ipv4Rewrite.length(frame, ETHERNET, frame.size - ETHERNET) ?: return
        if (Ipv4Rewrite.address(frame, ETHERNET + Ipv4Rewrite.DESTINATION) != lease.address) return
        Ipv4Rewrite.replaceQuotedSource(frame, ETHERNET, length, lease.address, TUNNEL_ADDRESS)
        Ipv4Rewrite.replace(frame, ETHERNET, length, Ipv4Rewrite.DESTINATION, TUNNEL_ADDRESS)
        if (Ipv4Rewrite.address(frame, ETHERNET + Ipv4Rewrite.SOURCE) == lease.dns && isDns(frame, ETHERNET, length, 0)) {
            Ipv4Rewrite.replace(frame, ETHERNET, length, Ipv4Rewrite.SOURCE, TUNNEL_DNS)
        }
        if (running) tunnel.write(frame, ETHERNET, length)
    }

    private fun receiveArp(port: EthernetPort, frame: ByteArray) {
        if (frame.size < ETHERNET + 28) return
        val lease = synchronized(lock) { dhcp.lease } ?: return
        val senderMac = frame.copyOfRange(ETHERNET + 8, ETHERNET + 14)
        val sender = Ipv4Rewrite.address(frame, ETHERNET + 14)
        if (sender == lease.router) {
            if (route?.lease != lease) log("iPhone internet: connected")
            route = Route(lease, senderMac)
        }
        if (Ipv4Rewrite.u16(frame, ETHERNET + 6) == REQUEST && Ipv4Rewrite.address(frame, ETHERNET + 24) == lease.address) {
            port.send(arp(port.hostMac, ANSWER, lease.address, senderMac, sender))
        }
    }

    private fun transmit(port: EthernetPort) {
        while (running) {
            val packet = outbound.poll(RECEIVE_MILLIS, TimeUnit.MILLISECONDS) ?: continue
            val to = route ?: continue
            val length = Ipv4Rewrite.length(packet, 0, packet.size) ?: continue
            if (Ipv4Rewrite.address(packet, Ipv4Rewrite.SOURCE) != TUNNEL_ADDRESS) continue
            // Broadcast and multicast stay in the car.
            if ((packet[Ipv4Rewrite.DESTINATION].toInt() and 0xff) >= 224) continue
            Ipv4Rewrite.replace(packet, 0, length, Ipv4Rewrite.SOURCE, to.lease.address)
            if (Ipv4Rewrite.address(packet, Ipv4Rewrite.DESTINATION) == TUNNEL_DNS) {
                if (!isDns(packet, 0, length, 2)) continue
                Ipv4Rewrite.replace(packet, 0, length, Ipv4Rewrite.DESTINATION, to.lease.dns)
            }
            val frame = ByteArray(ETHERNET + length)
            to.routerMac.copyInto(frame)
            port.hostMac.copyInto(frame, 6)
            Ipv4Rewrite.putU16(frame, 12, IPV4)
            packet.copyInto(frame, ETHERNET, 0, length)
            port.send(frame)
        }
    }

    private fun isDns(bytes: ByteArray, offset: Int, length: Int, portAt: Int): Boolean =
        Ipv4Rewrite.protocol(bytes, offset) in intArrayOf(Ipv4Rewrite.UDP, Ipv4Rewrite.TCP) &&
            Ipv4Rewrite.transport(bytes, offset, length, 8)?.let { Ipv4Rewrite.u16(bytes, it + portAt) == 53 } == true

    @Synchronized private fun report(next: UsbInternet.State) {
        if (state == next || state == UsbInternet.State.FAILED || !running) return
        state = next
        runCatching { onState(next) }.onFailure { log("iPhone internet: state $next not applied: ${it.javaClass.simpleName}") }
    }

    companion object {
        /** The tunnel's own IPv4 side: 10.213.77.2, with the DNS server at .1. */
        const val TUNNEL_ADDRESS = 0x0ad54d02
        const val TUNNEL_DNS = 0x0ad54d01
        const val TUNNEL_ADDRESS_TEXT = "10.213.77.2"
        const val TUNNEL_DNS_TEXT = "10.213.77.1"
        const val TUNNEL_PREFIX = 30

        internal const val REQUEST = 1
        internal const val ANSWER = 2
        private const val ETHERNET = 14
        private const val IPV4 = 0x0800
        private const val ARP = 0x0806
        private const val QUEUED_PACKETS = 256
        private const val RECEIVE_MILLIS = 500L
        private const val JOIN_MILLIS = 1_500L
        private const val SETTLE_POLLS = 3
        private const val OPEN_ATTEMPTS = 3
        private const val OPEN_RETRY_POLLS = 5
        private const val UNANSWERED_CHECKS = 5
        private const val ARP_REFRESH_MILLIS = 60_000L
        private val BROADCAST = ByteArray(6) { 0xff.toByte() }

        /**
         * Sends one packet into the tunnel. Android keeps a closed tunnel, and here every app's route to it, for
         * as long as a read on it waits. The packet ends that read. It runs apart because close() may be called
         * on the main thread, where Android forbids network calls.
         */
        internal fun wakeTunnel() {
            Thread({
                runCatching {
                    DatagramSocket().use { it.send(DatagramPacket(ByteArray(1), 1, InetAddress.getByName(TUNNEL_DNS_TEXT), 9)) }
                }
            }, "iphone-net-wake").apply { isDaemon = true; start() }
        }

        internal fun arp(hostMac: ByteArray, operation: Int, from: Int, toMac: ByteArray, to: Int): ByteArray {
            val frame = ByteArray(ETHERNET + 28)
            toMac.copyInto(frame)
            hostMac.copyInto(frame, 6)
            Ipv4Rewrite.putU16(frame, 12, ARP)
            Ipv4Rewrite.putU16(frame, ETHERNET, 1)
            Ipv4Rewrite.putU16(frame, ETHERNET + 2, IPV4)
            frame[ETHERNET + 4] = 6
            frame[ETHERNET + 5] = 4
            Ipv4Rewrite.putU16(frame, ETHERNET + 6, operation)
            hostMac.copyInto(frame, ETHERNET + 8)
            Ipv4Rewrite.putAddress(frame, ETHERNET + 14, from)
            if (operation == ANSWER) toMac.copyInto(frame, ETHERNET + 18)
            Ipv4Rewrite.putAddress(frame, ETHERNET + 24, to)
            return frame
        }
    }
}
