// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.simulator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayCrypto
import com.shilapi.xcertplay.airplay.AirPlayHid
import com.shilapi.xcertplay.airplay.BplistCodec
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.airplay.ControlCipher
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.airplay.RtspMessage
import com.shilapi.xcertplay.airplay.Tlv8Codec
import com.shilapi.xcertplay.airplay.Tlv8Item
import com.shilapi.xcertplay.iap2.body.Iap2BodyBuilder
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.media.CarPlayPlaybackStatus
import com.shilapi.xcertplay.orchestration.SimulatedPhone
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** Plugs a [FakeIphone] in each time DiPlay starts a CarPlay session. */
object Simulator : SimulatedPhone {
    @Volatile var phone: FakeIphone? = null
        private set

    override fun plugIn(
        port: Int,
        pairings: PairingStore,
        onFrame: (Iap2Frame) -> Unit,
        onArtwork: (Int, ByteArray) -> Unit,
    ): Closeable = FakeIphone(port, pairings, onFrame, onArtwork).also {
        phone?.close()
        phone = it
        it.start()
    }
}

/**
 * The iPhone's side of a CarPlay session, over loopback: pair-verify, /info, SETUP, the encrypted event
 * channel, an H.264 main screen drawn by [FakeCarPlayScreen] and music as LPCM. What comes before it on a
 * real iPhone (USB or Bluetooth and Wi-Fi, iAP2, MFi authentication, pair-setup) is left out.
 */
class FakeIphone(
    private val port: Int,
    private val pairings: PairingStore,
    private val onFrame: (Iap2Frame) -> Unit,
    private val onArtwork: (Int, ByteArray) -> Unit,
) : Closeable, FakeCarPlayScreen.Phone {
    private val closed = AtomicBoolean(false)
    private val loopback = InetAddress.getByName("127.0.0.1")
    /** Control requests and their answers; the user interface and the event reader never wait for them. */
    private val control = HandlerThread("fake-iphone").apply { start() }
    private val handler = Handler(control.looper)
    private lateinit var socket: Socket
    private var cipher: ControlCipher? = null
    private var pendingEncrypted = ByteArray(0)
    private var pendingPlain = ByteArray(0)
    private var cseq = 0
    private lateinit var shared: ByteArray
    private var event: Socket? = null
    private var video: Video? = null
    private var music: Music? = null
    private var nextConnectionId = 4_200_000_001L

    @Volatile var screen: FakeCarPlayScreen? = null
        private set
    val running: Boolean get() = !closed.get()

    fun start() = post {
        socket = Socket(loopback, port).apply { tcpNoDelay = true; soTimeout = 15_000 }
        pairVerify()
        val info = plist(request("GET", "/info", emptyMap<String, Any?>()))
        val display = (info["displays"] as List<*>).first() as Map<*, *>
        val ui = FakeCarPlayScreen(info, display, this)
        val ports = plist(request("SETUP", SESSION_URL, mapOf(
            "deviceID" to "02:00:00:00:00:01", "macAddress" to "02:00:00:00:00:02", "name" to "iPhone simulé",
            "model" to "iPhone17,1", "osVersion" to "26.2", "sourceVersion" to "950.7.1", "timingPort" to 0L,
            "keepAliveLowPower" to true,
            "features" to listOf("viewAreas", "uiContext", "cornerMasks"),
        )))
        openEvents((ports["eventPort"] as Number).toInt(), ui)
        request("RECORD", SESSION_URL)
        val id = nextConnectionId++
        val screenPort = streamPort(mapOf("type" to 110L, "streamConnectionID" to id, "latencyMs" to 75L))
        screen = ui
        video = Video(Socket(loopback, screenPort).apply { tcpNoDelay = true }, streamKey(id), ui,
            (display["maxFPS"] as? Number)?.toInt() ?: 30).also { it.start() }
        ui.songChanged()
        Log.i(TAG, "simulated iPhone connected ${ui.width}x${ui.height}")
        feedback()
    }

    private fun feedback() {
        handler.postDelayed({ if (!closed.get()) { guarded { request("POST", "/feedback") }; feedback() } }, 2_000)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        music?.close()
        video?.close()
        runCatching { event?.close() }
        if (::socket.isInitialized) runCatching { socket.close() }
        control.quitSafely()
        Log.i(TAG, "simulated iPhone unplugged")
    }

    private fun post(work: () -> Unit) { if (!closed.get()) handler.post { guarded(work) } }

    private fun guarded(work: () -> Unit) {
        try {
            work()
        } catch (error: Exception) {
            if (!closed.get()) Log.w(TAG, "simulated iPhone stopped", error)
            close()
        }
    }

    // --- What the screen asks for -------------------------------------------------------------------------

    override fun requestCarScreen() = post {
        request("POST", "/command", mapOf("type" to "requestUI", "params" to emptyMap<String, Any?>()))
    }

    override fun playing(song: FakeCarPlayScreen.Song, playing: Boolean, elapsedMillis: Long, newSong: Boolean) = post {
        onFrame(Iap2BodyBuilder.opaque(CarPlayPlaybackStatus.NOW_PLAYING_UPDATE)
            .group(0) {
                string(1, song.title); u32(4, song.durationMillis); string(6, song.album); string(12, song.artist)
                u8(26, song.artworkId)
            }
            .group(1) { u8(0, if (playing) 1 else 2); u32(1, elapsedMillis); string(7, "Musique") }
            .build(CarPlayPlaybackStatus.NOW_PLAYING_UPDATE))
        if (newSong) onArtwork(song.artworkId, song.artworkPng())
        if (playing && (music == null || newSong)) {
            stopMusic()
            val id = nextConnectionId++
            val port = streamPort(mapOf("type" to 102L, "audioType" to "media", "streamConnectionID" to id,
                "audioFormat" to LPCM_48K_STEREO, "audioLatencyMs" to 100L))
            music = Music(port, streamKey(id), song.artworkId, elapsedMillis).also { it.start() }
        } else if (!playing) stopMusic()
    }

    private fun stopMusic() {
        music?.close() ?: return
        music = null
        request("TEARDOWN", SESSION_URL, mapOf("streams" to listOf(mapOf("type" to 102L))))
    }

    // --- Control channel ----------------------------------------------------------------------------------

    private fun pairVerify() {
        val name = "simulated-iphone".toByteArray()
        val longTerm = AirPlayCrypto.ed25519Generate()
        pairings.save(String(name), longTerm.publicKey)
        val own = AirPlayCrypto.x25519Generate()
        val m2 = Tlv8Codec.decode(request("POST", "/pair-verify", raw = Tlv8Codec.encode(listOf(
            Tlv8Item(STATE, byteArrayOf(1)), Tlv8Item(PUBLIC_KEY, own.publicKey)))))
        val car = m2[PUBLIC_KEY] ?: throw IOException("pair-verify refused")
        shared = AirPlayCrypto.x25519Shared(own.privateKey, car)
        val sealKey = key("Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val proof = Tlv8Codec.encode(listOf(Tlv8Item(IDENTIFIER, name),
            Tlv8Item(SIGNATURE, AirPlayCrypto.ed25519Sign(longTerm.privateKey, own.publicKey + name + car))))
        val m4 = Tlv8Codec.decode(request("POST", "/pair-verify", raw = Tlv8Codec.encode(listOf(
            Tlv8Item(STATE, byteArrayOf(3)),
            Tlv8Item(ENCRYPTED, AirPlayCrypto.chachaSeal(sealKey, AirPlayCrypto.nonceLabel("PV-Msg03"), proof))))))
        if (ERROR in m4) throw IOException("pair-verify failed")
        cipher = ControlCipher(key("Control-Salt", "Control-Read-Encryption-Key"),
            key("Control-Salt", "Control-Write-Encryption-Key"))
    }

    private fun key(salt: String, info: String) =
        AirPlayCrypto.hkdfSha512(shared, salt.toByteArray(), info.toByteArray())

    private fun streamKey(connectionId: Long) =
        key("DataStream-Salt$connectionId", "DataStream-Output-Encryption-Key")

    private fun streamPort(stream: Map<String, Any?>): Int {
        val answer = plist(request("SETUP", SESSION_URL, mapOf("streams" to listOf(stream))))
        val accepted = (answer["streams"] as? List<*>)?.firstOrNull() as? Map<*, *>
            ?: throw IOException("stream ${stream["type"]} refused")
        return (accepted["dataPort"] as Number).toInt()
    }

    private fun plist(body: ByteArray): Map<*, *> = BplistCodec.decode(body) as Map<*, *>

    private fun request(method: String, path: String, body: Map<String, Any?>? = null, raw: ByteArray? = null): ByteArray {
        val bytes = raw ?: body?.let { BplistCodec.encode(it) } ?: ByteArray(0)
        val head = "$method $path RTSP/1.0\r\nCSeq: ${++cseq}\r\nContent-Length: ${bytes.size}\r\n\r\n"
        val plain = head.toByteArray() + bytes
        socket.getOutputStream().write(cipher?.encrypt(plain) ?: plain)
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val parsed = RtspMessage.parseMessages(pendingPlain)
            parsed.messages.firstOrNull()?.let { answer ->
                pendingPlain = parsed.rest
                if (answer.path != "200") throw IOException("$method $path answered ${answer.path}")
                return answer.body
            }
            val count = socket.getInputStream().read(buffer)
            if (count < 0) throw EOFException("DiPlay closed the session")
            val active = cipher
            if (active == null) pendingPlain += buffer.copyOf(count) else {
                val opened = active.decrypt(pendingEncrypted + buffer.copyOf(count))
                pendingEncrypted = opened.rest
                pendingPlain += opened.data
            }
        }
    }

    // --- Event channel: touches, buttons and commands from DiPlay -----------------------------------------

    private fun openEvents(port: Int, ui: FakeCarPlayScreen) {
        val connection = Socket(loopback, port).apply { tcpNoDelay = true }
        event = connection
        val eventCipher = ControlCipher(key("Events-Salt", "Events-Write-Encryption-Key"),
            key("Events-Salt", "Events-Read-Encryption-Key"))
        Thread({
            guarded {
                var encrypted = ByteArray(0)
                var plain = ByteArray(0)
                val buffer = ByteArray(16 * 1024)
                while (!closed.get()) {
                    val count = connection.getInputStream().read(buffer)
                    if (count < 0) throw EOFException("DiPlay closed the event channel")
                    val opened = eventCipher.decrypt(encrypted + buffer.copyOf(count))
                    encrypted = opened.rest
                    val parsed = RtspMessage.parseMessages(plain + opened.data)
                    plain = parsed.rest
                    for (message in parsed.messages) {
                        connection.getOutputStream().write(
                            eventCipher.encrypt(RtspMessage.buildResponse(message, RtspMessage.Response(status = 200))))
                        runCatching { command(plist(message.body), ui) }
                            .onFailure { Log.w(TAG, "simulated iPhone ignored a command", it) }
                    }
                }
            }
        }, "fake-iphone-events").apply { isDaemon = true; start() }
    }

    private fun command(body: Map<*, *>, ui: FakeCarPlayScreen) {
        val params = body["params"] as? Map<*, *> ?: emptyMap<Any, Any>()
        when (body["type"]) {
            "hidSendReport" -> {
                val report = body["hidReport"] as ByteArray
                when (body["uuid"]) {
                    AirPlayHid.TOUCH_HID_UID.toString(16) -> ui.touch(report[1].toInt() != 0, u16(report, 2), u16(report, 4))
                    AirPlayHid.KNOB_HID_UID.toString(16) -> if (report[0].toInt() and 0x06 != 0) ui.home()
                    AirPlayHid.MEDIA_HID_UID.toString(16) -> when (report[0].toInt()) {
                        CarPlayMediaButton.PLAY -> ui.play(true)
                        CarPlayMediaButton.PAUSE -> ui.play(false)
                        CarPlayMediaButton.PLAY_PAUSE -> ui.play(null)
                        CarPlayMediaButton.NEXT -> ui.skip(1)
                        CarPlayMediaButton.PREVIOUS -> ui.skip(-1)
                    }
                }
            }
            "setNightMode" -> ui.night(params["nightMode"] == true)
            "updateViewArea" -> ui.viewArea((params["viewAreaIndex"] as Number).toInt())
            "requestSiri" -> ui.siri()
            "forceKeyFrame" -> video?.keyFrame()
            else -> Log.i(TAG, "simulated iPhone does not act on ${body["type"]}")
        }
    }

    private fun u16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

    // --- Streams ------------------------------------------------------------------------------------------

    private inner class Video(
        private val socket: Socket,
        private val key: ByteArray,
        private val ui: FakeCarPlayScreen,
        maxFps: Int,
    ) : Closeable {
        private val fps = maxFps.coerceIn(10, 30)
        private val wantsKeyFrame = AtomicBoolean(false)
        private val stopped = AtomicBoolean(false)
        private var counter = 0L

        fun keyFrame() = wantsKeyFrame.set(true)

        fun start() = Thread({ guarded { run() } }, "fake-iphone-screen").apply { isDaemon = true; start() }

        private fun run() {
            val format = MediaFormat.createVideoFormat("video/avc", ui.width, ui.height).apply {
                // Plain buffers, because the emulator's Android 10 loses pictures given through an input surface.
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val codec = MediaCodec.createEncoderByType("video/avc")
            val bitmap = Bitmap.createBitmap(ui.width, ui.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val pixels = IntArray(ui.width * ui.height)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                val output = socket.getOutputStream()
                val info = MediaCodec.BufferInfo()
                var lastDrawn = 0L
                while (!closed.get() && !stopped.get()) {
                    val now = SystemClock.uptimeMillis()
                    val key = wantsKeyFrame.get()
                    // An idle screen still gets a few frames, so a request for a key frame is answered.
                    if (key || ui.needsFrame() || now - lastDrawn > 250) {
                        val index = codec.dequeueInputBuffer(20_000)
                        if (index >= 0) {
                            if (wantsKeyFrame.getAndSet(false)) {
                                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                            }
                            ui.draw(canvas)
                            bitmap.getPixels(pixels, 0, ui.width, 0, 0, ui.width, ui.height)
                            fill(checkNotNull(codec.getInputImage(index)), pixels)
                            codec.queueInputBuffer(index, 0, ui.width * ui.height * 3 / 2, System.nanoTime() / 1000, 0)
                            lastDrawn = now
                        }
                    }
                    val next = now + 1000 / fps
                    do {
                        val index = codec.dequeueOutputBuffer(info, maxOf(0, next - SystemClock.uptimeMillis()) * 1000)
                        if (index >= 0) {
                            val bytes = ByteArray(info.size)
                            codec.getOutputBuffer(index)!!.apply { position(info.offset) }.get(bytes)
                            codec.releaseOutputBuffer(index, false)
                            if (bytes.isNotEmpty()) send(output, bytes)
                        }
                    } while (SystemClock.uptimeMillis() < next && !closed.get())
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        }

        /** ARGB to limited-range BT.601, one row at a time so any plane layout works. */
        private fun fill(image: Image, pixels: IntArray) {
            val width = ui.width
            for (plane in 0..2) {
                val target = image.planes[plane]
                val buffer = target.buffer
                val step = if (plane == 0) 1 else 2
                val stride = target.pixelStride
                val columns = width / step
                val row = ByteArray((columns - 1) * stride + 1)
                for (y in 0 until ui.height / step) {
                    val start = y * target.rowStride
                    // Interleaved chroma shares its row with the other plane, whose bytes must survive.
                    if (stride > 1) { buffer.position(start); buffer.get(row) }
                    var from = y * step * width
                    var to = 0
                    repeat(columns) {
                        val c = pixels[from]
                        val r = c shr 16 and 0xff
                        val g = c shr 8 and 0xff
                        val b = c and 0xff
                        row[to] = when (plane) {
                            0 -> (66 * r + 129 * g + 25 * b + 4224 shr 8)
                            1 -> (-38 * r - 74 * g + 112 * b + 32896 shr 8)
                            else -> (112 * r - 94 * g - 18 * b + 32896 shr 8)
                        }.toByte()
                        from += step
                        to += stride
                    }
                    buffer.position(start)
                    buffer.put(row)
                }
            }
        }

        /** Parameter sets go in clear as an avcC record, pictures sealed with four-byte NAL lengths. */
        private fun send(output: OutputStream, annexB: ByteArray) {
            val nals = splitNals(annexB)
            val sps = nals.firstOrNull { it[0].toInt() and 0x1f == 7 }
            val pps = nals.firstOrNull { it[0].toInt() and 0x1f == 8 }
            if (sps != null && pps != null) {
                val avcC = byteArrayOf(1, sps[1], sps[2], sps[3], 0xff.toByte(), 0xe1.toByte()) + u16Be(sps.size) + sps +
                    byteArrayOf(1) + u16Be(pps.size) + pps
                output.write(header(avcC.size, 1) + avcC)
            }
            val pictures = nals.filter { (it[0].toInt() and 0x1f) !in 7..9 }
            if (pictures.isEmpty()) return
            val plain = ByteBuffer.allocate(pictures.sumOf { it.size + 4 })
            pictures.forEach { plain.putInt(it.size).put(it) }
            val header = header(plain.capacity() + 16, 0)
            output.write(header + AirPlayCrypto.chachaSeal(key, AirPlayCrypto.nonce64(counter++), plain.array(), header))
        }

        private fun header(bodySize: Int, opcode: Int): ByteArray {
            val nanos = System.nanoTime()
            val ntp = (nanos / 1_000_000_000L shl 32) or ((nanos % 1_000_000_000L shl 32) / 1_000_000_000L)
            return ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN).putInt(bodySize).putInt(opcode).putLong(ntp).array()
        }

        override fun close() {
            stopped.set(true)
            runCatching { socket.close() }
        }
    }

    /** A soft arpeggio as 48 kHz stereo LPCM, sent at the pace it plays. */
    private inner class Music(private val port: Int, private val key: ByteArray, song: Int, startMillis: Long) : Closeable {
        private val stopped = AtomicBoolean(false)
        private val root = doubleArrayOf(220.0, 261.63, 196.0)[song % 3]
        private val firstFrame = startMillis * 48

        fun start() = Thread({ guarded { run() } }, "fake-iphone-music").apply { isDaemon = true; start() }

        private fun run() = DatagramSocket().use { udp ->
            val begun = System.nanoTime()
            var packet = 0L
            while (!stopped.get() && !closed.get()) {
                val pcm = ByteBuffer.allocate(FRAMES * 4)
                for (i in 0 until FRAMES) {
                    val value = sample(firstFrame + packet * FRAMES + i)
                    pcm.putShort(value).putShort(value)
                }
                val head = ByteBuffer.allocate(12).put(0x80.toByte()).put(0x66).putShort(packet.toShort())
                    .putInt((packet * FRAMES).toInt()).putInt(0x51515151).array()
                val nonce = AirPlayCrypto.nonce64(packet)
                val sealed = AirPlayCrypto.chachaSeal(key, nonce, pcm.array(), head.copyOfRange(4, 12))
                val wire = head + sealed + nonce.copyOfRange(4, 12)
                udp.send(DatagramPacket(wire, wire.size, loopback, port))
                packet++
                // About 80 ms ahead, as a cable delivers it.
                val aheadMillis = packet * FRAMES / 48 - (System.nanoTime() - begun) / 1_000_000 - 80
                if (aheadMillis > 0) SystemClock.sleep(aheadMillis)
            }
        }

        private fun sample(frame: Long): Short {
            val beat = 14_400L
            val step = (frame / beat % 8).toInt()
            val within = (frame % beat) / 48_000.0
            val note = root * Math.pow(2.0, intArrayOf(0, 7, 12, 16, 19, 16, 12, 7)[step] / 12.0)
            val envelope = minOf(1.0, within * 200) * Math.exp(-within * 5)
            val wave = Math.sin(2 * Math.PI * note * within) + 0.3 * Math.sin(4 * Math.PI * note * within)
            return (wave * envelope * 7_000).toInt().toShort()
        }

        override fun close() = stopped.set(true)
    }

    internal companion object {
        const val TAG = "DiPlay-Simulator"
        private const val SESSION_URL = "rtsp://127.0.0.1/simulated"
        private const val LPCM_48K_STEREO = 0x8000L
        private const val FRAMES = 320
        private const val IDENTIFIER = 0x01
        private const val PUBLIC_KEY = 0x03
        private const val ENCRYPTED = 0x05
        private const val STATE = 0x06
        private const val ERROR = 0x07
        private const val SIGNATURE = 0x0a

        private fun u16Be(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

        fun splitNals(annexB: ByteArray): List<ByteArray> {
            val starts = ArrayList<Pair<Int, Int>>() // start code, first byte after it
            var i = 0
            while (i + 2 < annexB.size) {
                if (annexB[i].toInt() == 0 && annexB[i + 1].toInt() == 0 && annexB[i + 2].toInt() == 1) {
                    starts.add((if (i > 0 && annexB[i - 1].toInt() == 0) i - 1 else i) to i + 3)
                    i += 3
                } else i++
            }
            return starts.mapIndexed { n, (_, from) ->
                annexB.copyOfRange(from, if (n + 1 < starts.size) starts[n + 1].first else annexB.size)
            }.filter { it.isNotEmpty() }
        }
    }
}
