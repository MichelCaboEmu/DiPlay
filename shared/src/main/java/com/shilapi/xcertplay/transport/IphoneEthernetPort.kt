// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import android.os.Build
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/** An Ethernet link whose other end shares internet. Calls block and run away from the main thread. */
interface EthernetPort : Closeable {
    val hostMac: ByteArray

    /** Whether the other end shares internet now; null when it does not answer. */
    @Throws(IOException::class)
    fun carrier(): Boolean?

    /** The frames of the next transfer; empty when none arrived before [timeoutMillis]. */
    @Throws(IOException::class)
    fun receive(timeoutMillis: Long): List<ByteArray>

    /** False when the other end did not take the frame. */
    fun send(frame: ByteArray): Boolean
}

/**
 * The iPhone's Personal Hotspot over USB: the "Apple Ethernet" interface that CarPlay's USB
 * configuration carries beside the NCM function of the CarPlay session.
 *
 * The protocol is the one of Linux's ipheth driver. Frames to the iPhone are bare. Frames from it
 * have two bytes of padding, or come several at a time in an NTB16 block once that mode is on; the
 * iPhone keeps that mode after a computer asked for it, so [parse] accepts both at any time.
 */
class IphoneEthernetPort private constructor(
    private val connection: UsbDeviceConnection,
    private val function: Function,
    override val hostMac: ByteArray,
) : EthernetPort {
    class Function(val data: UsbInterface, val bulkIn: UsbEndpoint, val bulkOut: UsbEndpoint)

    private val lock = Any()
    private var closed = false
    private val readBuffer = ByteBuffer.allocateDirect(READ_BYTES)
    private val readPolicy = UsbReadQueuePolicy.forCurrentPlatform()
    private val requests = UsbRequestQueue(connection, "iphone-net-reaper")
    private var request: UsbRequest? = null
    private var queued = false

    // ART never moves an array this large, so a pending bulkTransfer() does not hold up the garbage
    // collector and with it CarPlay's own transfers (see NcmUsbBridge.drainStatus).
    private val writeBuffer = ByteArray(16 * 1024)

    override fun carrier(): Boolean? {
        val reply = ByteArray(CONTROL_BYTES)
        val read = connection.controlTransfer(VENDOR_DEVICE_IN, CARRIER_CHECK, 0, function.data.id, reply, reply.size, CONTROL_TIMEOUT_MILLIS)
        return if (read <= 0) null else carrierOn(reply, read)
    }

    override fun receive(timeoutMillis: Long): List<ByteArray> {
        val current = synchronized(lock) {
            if (closed) throw IOException("iPhone internet link is closed")
            val active = request ?: UsbRequest().also {
                if (!it.initialize(connection, function.bulkIn)) throw IOException("Android could not prepare the read")
                request = it
            }
            if (!queued) {
                readBuffer.clear()
                queued = readPolicy.queue(readBuffer, {}) { requests.queue(active, it) }.queued
                if (!queued) throw IOException("Android could not queue the read")
            }
            active
        }
        val completed = try {
            requests.await(timeoutMillis)
        } catch (_: TimeoutException) {
            return emptyList()
        }
        if (completed !== current) throw IOException("The iPhone internet link ended")
        queued = false
        val bytes = ByteArray(readBuffer.position())
        // A failed transfer also completes, with nothing in it: do not spin on those.
        if (bytes.isEmpty()) Thread.sleep(EMPTY_READ_PAUSE_MILLIS)
        readBuffer.flip()
        readBuffer.get(bytes)
        return parse(bytes)
    }

    override fun send(frame: ByteArray): Boolean {
        val length = paddedLength(frame.size, function.bulkOut.maxPacketSize)
        if (length > writeBuffer.size) return false
        writeBuffer.fill(0, frame.size, length)
        frame.copyInto(writeBuffer)
        return connection.bulkTransfer(function.bulkOut, writeBuffer, length, WRITE_TIMEOUT_MILLIS) == length
    }

    override fun close() {
        val pending = synchronized(lock) {
            if (closed) return
            closed = true
            request
        }
        runCatching { pending?.cancel() }
        requests.close()
        runCatching { connection.releaseInterface(function.data) }
        connection.close()
        runCatching { pending?.close() }
    }

    companion object {
        private const val READ_BYTES = 64 * 1024
        private const val CONTROL_BYTES = 64
        private const val CONTROL_TIMEOUT_MILLIS = 1_000
        private const val WRITE_TIMEOUT_MILLIS = 500
        private const val EMPTY_READ_PAUSE_MILLIS = 5L
        private const val VENDOR_DEVICE_IN = 0xc0
        private const val VENDOR_INTERFACE_OUT = 0x41
        private const val GET_MAC_ADDRESS = 0x00
        private const val ENABLE_NCM = 0x04
        private const val CARRIER_CHECK = 0x45
        private const val CARRIER_ON = 0x04
        private const val LEGACY_PADDING = 2
        private const val ETHERNET_HEADER = 14

        /** The interface setting that carries the bulk endpoints, or null when the iPhone has none. */
        fun find(configuration: UsbConfiguration): Function? =
            (0 until configuration.interfaceCount).map(configuration::getInterface).filter {
                it.interfaceClass == NcmFunctionDiscovery.APPLE_ETHERNET_CLASS &&
                    it.interfaceSubclass == NcmFunctionDiscovery.APPLE_ETHERNET_SUBCLASS &&
                    it.interfaceProtocol == NcmFunctionDiscovery.APPLE_ETHERNET_PROTOCOL
            }.firstNotNullOfOrNull { usbInterface ->
                val bulk = (0 until usbInterface.endpointCount).map(usbInterface::getEndpoint)
                    .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
                val input = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
                val output = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
                if (input != null && output != null) Function(usbInterface, input, output) else null
            }

        /** Claims the interface in the order Linux does; owns [connection], also when it fails. */
        @Throws(IOException::class)
        fun open(connection: UsbDeviceConnection, function: Function): IphoneEthernetPort {
            try {
                NcmUsbBridge.retryUsbSetup { connection.claimInterface(function.data, true) }
                    ?: throw IOException("Android could not claim the iPhone's internet interface ${function.data.id}")
                val mac = ByteArray(CONTROL_BYTES)
                val read = connection.controlTransfer(VENDOR_DEVICE_IN, GET_MAC_ADDRESS, 0, function.data.id, mac, mac.size, CONTROL_TIMEOUT_MILLIS)
                if (read < 6) throw IOException("The iPhone gave no network address ($read)")
                // Blocks need a read larger than Android before 9 can queue; bare frames always fit.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    connection.controlTransfer(VENDOR_INTERFACE_OUT, ENABLE_NCM, 0, function.data.id, null, 0, CONTROL_TIMEOUT_MILLIS)
                }
                NcmUsbBridge.retryUsbSetup { connection.setInterface(function.data) }
                    ?: throw IOException("Android could not start the iPhone's internet interface ${function.data.id}")
                return IphoneEthernetPort(connection, function, mac.copyOf(6))
            } catch (error: Throwable) {
                runCatching { connection.releaseInterface(function.data) }
                connection.close()
                throw error as? IOException ?: IOException("Could not open the iPhone's internet interface", error)
            }
        }

        internal fun carrierOn(reply: ByteArray, read: Int): Boolean =
            reply[if (read == 1) 0 else 1].toInt() == CARRIER_ON

        internal fun parse(transfer: ByteArray): List<ByteArray> {
            val block = transfer.size >= 4 && transfer[0] == 'N'.code.toByte() && transfer[1] == 'C'.code.toByte() &&
                transfer[2] == 'M'.code.toByte() && transfer[3] == 'H'.code.toByte()
            if (block) return Ntb16Codec.parse(transfer)
            // Shorter transfers are the iPhone's own control messages.
            if (transfer.size < LEGACY_PADDING + ETHERNET_HEADER) return emptyList()
            return listOf(transfer.copyOfRange(LEGACY_PADDING, transfer.size))
        }

        /** One more byte ends a frame that fills its last USB packet; the IP header says it is not data. */
        internal fun paddedLength(size: Int, packet: Int): Int = if (packet > 0 && size % packet == 0) size + 1 else size
    }
}
