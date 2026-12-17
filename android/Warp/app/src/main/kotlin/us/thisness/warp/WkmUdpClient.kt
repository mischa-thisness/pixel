package us.thisness.warp

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class UhidReceiverStatus(
    val deviceNodePresent: Boolean,
    val readable: Boolean,
    val detail: String,
)

/**
 * Low-latency 26-byte WKM1 binary UDP (:48890) input client for WARP peers.
 *
 * Wire layout (26 bytes, little-endian):
 *   [0..3]   Magic ASCII "WKM1"
 *   [4]      Protocol version (1)
 *   [5]      Message type (HELLO=1, HELLO_ACK=2, PING=3, PONG=4, MOVE=0x10, BUTTON=0x11, SCROLL=0x12, KEY=0x13, RELEASE_ALL=0x22)
 *   [6..7]   Session ID (u16 LE)
 *   [8..11]  Sequence number (u32 LE)
 *   [12..19] Monotonic timestamp in microseconds (u64 LE)
 *   [20..21] Arg0: dx / button / keycode (i16 LE)
 *   [22..23] Arg1: dy / scroll_y / pressed (i16 LE)
 *   [24..25] Arg2: scroll_x / modifiers (u16 LE)
 */
object WkmUdpClient {
    const val PACKET_BYTES = 26
    const val DEFAULT_PORT = 48890

    const val VERSION: Byte = 1
    const val MSG_HELLO: Byte = 0x01
    const val MSG_HELLO_ACK: Byte = 0x02
    const val MSG_PING: Byte = 0x03
    const val MSG_PONG: Byte = 0x04
    const val MSG_MOUSE_MOVE: Byte = 0x10
    const val MSG_MOUSE_BUTTON: Byte = 0x11
    const val MSG_MOUSE_SCROLL: Byte = 0x12
    const val MSG_KEY_EVENT: Byte = 0x13
    const val MSG_RELEASE_ALL: Byte = 0x22

    const val BUTTON_LEFT = 1
    const val BUTTON_RIGHT = 2
    const val BUTTON_MIDDLE = 3

    private val seq = AtomicInteger(1)
    private val sessionId: Short = ((System.nanoTime() and 0x7FFFL).toInt().coerceAtLeast(1)).toShort()

    @Volatile
    private var sharedSocket: DatagramSocket? = null

    @Volatile
    private var cachedHost: String = ""

    @Volatile
    private var cachedAddr: InetAddress? = null

    private fun getSocket(): DatagramSocket {
        val existing = sharedSocket
        if (existing != null && !existing.isClosed) return existing
        return synchronized(this) {
            val s = sharedSocket
            if (s != null && !s.isClosed) s
            else DatagramSocket().also { sharedSocket = it }
        }
    }

    private fun resolveAddress(host: String): InetAddress? {
        if (host.isBlank()) return null
        if (host == cachedHost && cachedAddr != null) return cachedAddr
        return runCatching {
            InetAddress.getByName(host).also {
                cachedHost = host
                cachedAddr = it
            }
        }.getOrNull()
    }

    fun encodePacket(
        msgType: Byte,
        arg0: Int = 0,
        arg1: Int = 0,
        arg2: Int = 0,
    ): ByteArray {
        val buf = ByteBuffer.allocate(PACKET_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('W'.code.toByte())
        buf.put('K'.code.toByte())
        buf.put('M'.code.toByte())
        buf.put('1'.code.toByte())
        buf.put(VERSION)
        buf.put(msgType)
        buf.putShort(sessionId)
        buf.putInt(seq.getAndIncrement())
        buf.putLong(SystemClock.elapsedRealtimeNanos() / 1000L)
        buf.putShort(arg0.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        buf.putShort(arg1.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        buf.putShort((arg2 and 0xFFFF).toShort())
        return buf.array()
    }

    suspend fun sendPacket(peer: WarpPeer, packet: ByteArray): Boolean = withContext(Dispatchers.IO) {
        if (peer.host.isBlank()) return@withContext false
        runCatching {
            val addr = resolveAddress(peer.host) ?: return@withContext false
            val dp = DatagramPacket(packet, packet.size, addr, peer.udpPort)
            getSocket().send(dp)
            true
        }.getOrDefault(false)
    }

    suspend fun sendMouseMove(peer: WarpPeer, dx: Int, dy: Int): Boolean {
        if (dx == 0 && dy == 0) return true
        return sendPacket(peer, encodePacket(MSG_MOUSE_MOVE, dx, dy, 0))
    }

    suspend fun sendMouseButton(peer: WarpPeer, button: Int, down: Boolean): Boolean =
        sendPacket(peer, encodePacket(MSG_MOUSE_BUTTON, button, if (down) 1 else 0, 0))

    suspend fun sendMouseClick(peer: WarpPeer, button: Int): Boolean {
        val d = sendMouseButton(peer, button, true)
        val u = sendMouseButton(peer, button, false)
        return d && u
    }

    suspend fun sendScroll(peer: WarpPeer, dy: Int, dx: Int = 0): Boolean {
        if (dx == 0 && dy == 0) return true
        return sendPacket(peer, encodePacket(MSG_MOUSE_SCROLL, 0, dy, dx))
    }

    suspend fun sendKeyEvent(peer: WarpPeer, hidKeycode: Int, down: Boolean, modifiers: Int = 0): Boolean =
        sendPacket(peer, encodePacket(MSG_KEY_EVENT, hidKeycode, if (down) 1 else 0, modifiers))

    suspend fun sendText(peer: WarpPeer, text: String): Int = withContext(Dispatchers.IO) {
        var sent = 0
        for (ch in text) {
            val mapping = asciiToHid(ch) ?: continue
            val (code, mod) = mapping
            if (sendKeyEvent(peer, code, true, mod) && sendKeyEvent(peer, code, false, mod)) {
                sent++
            }
        }
        sent
    }

    suspend fun sendReleaseAll(peer: WarpPeer): Boolean =
        sendPacket(peer, encodePacket(MSG_RELEASE_ALL, 0, 0, 0))

    /**
     * Sends a 26-byte WKM1 PING and waits briefly for a PONG/HELLO_ACK reply to measure bidirectional RTT.
     */
    suspend fun pingPeer(peer: WarpPeer, timeoutMs: Int = 600): Int = withContext(Dispatchers.IO) {
        if (peer.host.isBlank()) return@withContext -1
        runCatching {
            val addr = InetAddress.getByName(peer.host)
            DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                val req = encodePacket(MSG_PING, 0, 0, 0)
                val t0 = SystemClock.elapsedRealtimeNanos()
                sock.send(DatagramPacket(req, req.size, addr, peer.udpPort))
                val respBuf = ByteArray(64)
                val resp = DatagramPacket(respBuf, respBuf.size)
                sock.receive(resp)
                val rttMs = ((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                if (resp.length >= 6 &&
                    respBuf[0] == 'W'.code.toByte() &&
                    respBuf[1] == 'K'.code.toByte() &&
                    respBuf[2] == 'M'.code.toByte() &&
                    respBuf[3] == '1'.code.toByte()
                ) {
                    rttMs
                } else {
                    -1
                }
            }
        }.getOrDefault(-1)
    }

    fun probeUhidReceiverStatus(): UhidReceiverStatus {
        val node = File("/dev/uhid")
        val exists = runCatching { node.exists() }.getOrDefault(false)
        val readable = runCatching { node.canRead() || node.canWrite() }.getOrDefault(false)
        val detail = when {
            exists && readable -> "/dev/uhid ready (virtual HID receiver active)"
            exists -> "/dev/uhid present (requires privileged ADB/UID 2000 daemon to receive)"
            else -> "/dev/uhid unavailable on this kernel"
        }
        return UhidReceiverStatus(exists, readable, detail)
    }

    /** USB HID Usage Page 0x07 mapping for printable ASCII + Enter/Backspace/Tab. */
    private fun asciiToHid(ch: Char): Pair<Int, Int>? {
        val shift = 0x02
        return when (ch) {
            in 'a'..'z' -> (0x04 + (ch - 'a')) to 0
            in 'A'..'Z' -> (0x04 + (ch - 'A')) to shift
            in '1'..'9' -> (0x1E + (ch - '1')) to 0
            '0' -> 0x27 to 0
            '\n', '\r' -> 0x28 to 0
            '\u001B' -> 0x29 to 0
            '\b' -> 0x2A to 0
            '\t' -> 0x2B to 0
            ' ' -> 0x2C to 0
            '-' -> 0x2D to 0
            '_' -> 0x2D to shift
            '=' -> 0x2E to 0
            '+' -> 0x2E to shift
            '[' -> 0x2F to 0
            '{' -> 0x2F to shift
            ']' -> 0x30 to 0
            '}' -> 0x30 to shift
            '\\' -> 0x31 to 0
            '|' -> 0x31 to shift
            ';' -> 0x33 to 0
            ':' -> 0x33 to shift
            '\'' -> 0x34 to 0
            '"' -> 0x34 to shift
            '`' -> 0x35 to 0
            '~' -> 0x35 to shift
            ',' -> 0x36 to 0
            '<' -> 0x36 to shift
            '.' -> 0x37 to 0
            '>' -> 0x37 to shift
            '/' -> 0x38 to 0
            '?' -> 0x38 to shift
            '!' -> 0x1E to shift
            '@' -> 0x1F to shift
            '#' -> 0x20 to shift
            '$' -> 0x21 to shift
            '%' -> 0x22 to shift
            '^' -> 0x23 to shift
            '&' -> 0x24 to shift
            '*' -> 0x25 to shift
            '(' -> 0x26 to shift
            ')' -> 0x27 to shift
            else -> null
        }
    }
}
