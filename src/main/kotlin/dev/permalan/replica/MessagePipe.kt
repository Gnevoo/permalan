// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

/**
 * Splits messages into fragments and never has more than [window] unacknowledged bytes in flight,
 * so the game's own packets are not delayed. Not thread-safe: one owner thread.
 */
class MessagePipe(
    private val transmit: (ByteArray) -> Boolean,
    private val window: Int = 128 * 1024,
    private val fragment: Int = 24 * 1024,
) {
    private val queue = ArrayDeque<ByteArray>()
    private var current: ByteArray? = null
    private var currentOff = 0
    private var seq = 0
    private var pumping = false

    private var queued = 0L
    private var sent = 0L
    private var acked = 0L

    /** Message bytes not yet transmitted. */
    val queuedBytes: Long get() = queued

    /** Transmitted bytes, headers included, not yet acknowledged. */
    val inFlight: Long get() = sent - acked

    /** Total bytes of all fragments transmitted, headers included. */
    val sentBytes: Long get() = sent

    val idle: Boolean get() = queued == 0L && sent == acked

    /** Queues a message and pumps. */
    fun send(message: ByteArray) {
        queued += message.size
        queue.addLast(message)
        pump()
    }

    /**
     * Transmits as much as the window allows. When nothing is in flight, at least one fragment is
     * sent even if the window is smaller than a fragment. If [transmit] returns false, stops and
     * keeps the unsent fragment for the next pump.
     */
    fun pump() {
        // An acknowledgement may arrive inside [transmit]; the loop below goes on with it by itself.
        if (pumping) return
        pumping = true
        try {
            sendWhatFits()
        } finally {
            pumping = false
        }
    }

    private fun sendWhatFits() {
        while (true) {
            if (current == null) {
                val next = queue.removeFirstOrNull() ?: return
                current = next
                currentOff = 0
            }
            val message = current ?: return
            val remaining = message.size - currentOff
            val payload = minOf(fragment, remaining)
            val inFlight = sent - acked
            val allowed = if (inFlight == 0L) maxOf(window, payload) else window
            if (inFlight + payload > allowed) return
            val frame = ByteOut(8 + payload)
                .varInt(seq)
                .u8(if (payload == remaining) 1 else 0)
                .raw(message, currentOff, currentOff + payload)
                .toByteArray()
            // Count the frame as sent before transmit so a synchronous ack inside the
            // callback is not "above sent"; roll it back when the transport refused.
            sent += frame.size
            if (!transmit(frame)) {
                sent -= frame.size
                return
            }
            seq++
            queued -= payload
            currentOff += payload
            if (currentOff >= message.size) current = null
        }
    }

    /** Cumulative fragment bytes (headers included) the other side received; ignores regressions. Sends what now fits. */
    fun onAck(totalReceived: Long) {
        if (totalReceived <= acked) return
        if (totalReceived > sent) throw WireException("ack $totalReceived above sent $sent")
        acked = totalReceived
        pump()
    }
}

/**
 * The receiving side of [MessagePipe]. Rebuilds messages in fragment order and acknowledges
 * cumulative received bytes after each [ackEvery] bytes and at the end of each message.
 */
class MessageAssembler(
    private val onMessage: (ByteArray) -> Unit,
    private val ack: (Long) -> Unit,
    private val ackEvery: Int = 32 * 1024,
    private val maxMessage: Int = 64 * 1024 * 1024,
) {
    private var expected = 0
    private var received = 0L
    private var sinceAck = 0
    private var size = 0
    private val parts = ArrayList<ByteArray>()

    fun onFragment(data: ByteArray) {
        val ins = ByteIn(data)
        val seq = ins.varInt()
        if (seq != expected) throw WireException("expected fragment $expected, got $seq")
        val flags = ins.u8()
        val last = flags and 1 != 0
        val payload = ins.rest()
        expected++
        if (size + payload.size > maxMessage) throw WireException("message exceeds $maxMessage bytes")
        parts.add(payload)
        size += payload.size
        received += data.size
        sinceAck += data.size
        if (last) {
            val message = if (parts.size == 1) parts[0] else {
                val out = ByteArray(size)
                var off = 0
                for (p in parts) {
                    p.copyInto(out, off)
                    off += p.size
                }
                out
            }
            parts.clear()
            size = 0
            onMessage(message)
        }
        if (last || sinceAck >= ackEvery) {
            sinceAck = 0
            ack(received)
        }
    }
}
