package dev.permalan.replica

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MessagePipeTest {

    /** Full loop: pipe transmits, assembler feeds cumulative acks back into the pipe. */
    private class Loop(
        window: Int = 128 * 1024,
        fragment: Int = 24 * 1024,
        ackEvery: Int = 32 * 1024,
        maxMessage: Int = 64 * 1024 * 1024,
    ) {
        val received = ArrayList<ByteArray>()
        var frames = 0
        private var acked = 0L
        private var assembler: MessageAssembler? = null
        val pipe = MessagePipe(
            transmit = { frame ->
                frames++
                assembler!!.onFragment(frame)
                true
            },
            window = window,
            fragment = fragment,
        )

        init {
            assembler = MessageAssembler(
                onMessage = { received.add(it) },
                ack = { n ->
                    acked += n
                    pipe.onAck(acked)
                },
                ackEvery = ackEvery,
                maxMessage = maxMessage,
            )
        }
    }

    private fun big(size: Int, seed: Int = 1): ByteArray {
        val out = ByteArray(size)
        var x = seed
        for (i in out.indices) {
            x = x * 1103515245 + 12345
            out[i] = (x ushr 16).toByte()
        }
        return out
    }

    private fun frame(seq: Int, last: Boolean, payload: ByteArray): ByteArray =
        ByteOut().varInt(seq).u8(if (last) 1 else 0).raw(payload).toByteArray()

    @Test
    fun `single message round trips`() {
        val loop = Loop()
        loop.pipe.send("hello world".toByteArray())
        assertTrue(loop.pipe.idle)
        assertEquals(0, loop.pipe.inFlight)
        assertEquals(1, loop.frames)
        assertContentEquals("hello world".toByteArray(), loop.received[0])
    }

    @Test
    fun `empty message is one fragment with no payload`() {
        val loop = Loop()
        loop.pipe.send(ByteArray(0))
        assertTrue(loop.pipe.idle)
        assertEquals(1, loop.frames)
        assertEquals(1, loop.received.size)
        assertEquals(0, loop.received[0].size)
    }

    @Test
    fun `message of exactly fragment size is one fragment`() {
        val size = 24 * 1024
        val loop = Loop()
        loop.pipe.send(big(size))
        assertTrue(loop.pipe.idle)
        assertEquals(1, loop.frames)
        assertContentEquals(big(size), loop.received[0])
    }

    @Test
    fun `message of fragment size plus one is two fragments in order`() {
        val loop = Loop()
        val message = big(24 * 1024 + 1)
        loop.pipe.send(message)
        assertEquals(2, loop.frames)
        assertContentEquals(message, loop.received[0])
    }

    @Test
    fun `several megabytes arrive intact and in order`() {
        val loop = Loop()
        val messages = listOf(big(3 * 1024 * 1024, 7), ByteArray(0), big(1, 9), big(500_000, 11))
        messages.forEach { loop.pipe.send(it) }
        assertTrue(loop.pipe.idle)
        assertEquals(messages.size, loop.received.size)
        assertTrue(loop.frames > 130, "expected many fragments, got ${loop.frames}")
        messages.forEachIndexed { i, m -> assertContentEquals(m, loop.received[i]) }
        assertTrue(loop.pipe.sentBytes > messages.sumOf { it.size }, "headers must be counted")
    }

    @Test
    fun `window is never exceeded with delayed acks`() {
        var violations = 0
        var maxInFlight = 0L
        val frames = ArrayList<ByteArray>()
        var pipeRef: MessagePipe? = null
        val pipe = MessagePipe(
            transmit = { frame ->
                val inFlight = pipeRef!!.inFlight // includes the frame being sent
                val prior = inFlight - frame.size
                if (prior != 0L && inFlight > 64 * 1024) violations++
                if (inFlight > maxInFlight) maxInFlight = inFlight
                frames.add(frame)
                true
            },
            window = 64 * 1024,
            fragment = 16 * 1024,
        )
        pipeRef = pipe
        repeat(5) { pipe.send(big(30 * 1024, it + 1)) }
        var acked = 0L
        var guard = 0
        while (!pipe.idle && guard++ < 10_000) {
            pipe.pump()
            val received = frames.sumOf { it.size }.toLong()
            if (received > acked) {
                acked = received
                pipe.onAck(acked)
            }
        }
        assertTrue(pipe.idle)
        assertEquals(0, violations, "window exceeded")
        assertTrue(maxInFlight in 1L..(64 * 1024).toLong(), "max in flight was $maxInFlight")
        assertEquals(pipe.sentBytes, frames.sumOf { it.size }.toLong())
    }

    @Test
    fun `transmit refusing then accepting loses nothing and keeps order`() {
        var refuse = true
        val received = ArrayList<ByteArray>()
        var acked = 0L
        var pipeRef: MessagePipe? = null
        val assembler = MessageAssembler(
            onMessage = { received.add(it) },
            ack = { n ->
                acked += n
                pipeRef!!.onAck(acked)
            },
        )
        val pipe = MessagePipe(
            transmit = { frame -> if (refuse) false else { assembler.onFragment(frame); true } },
            window = 64 * 1024,
            fragment = 8 * 1024,
        )
        pipeRef = pipe
        val messages = listOf(big(40_000, 3), "two".toByteArray(), ByteArray(0), big(200_000, 5))
        messages.forEach { pipe.send(it) }
        assertFalse(pipe.idle)
        assertTrue(pipe.queuedBytes > 0)
        assertEquals(0, pipe.sentBytes)
        refuse = false
        var guard = 0
        while (!pipe.idle && guard++ < 1000) pipe.pump()
        assertTrue(pipe.idle)
        assertEquals(messages.size, received.size)
        messages.forEachIndexed { i, m -> assertContentEquals(m, received[i]) }
    }

    @Test
    fun `pump with refusing transport keeps the fragment for the next pump`() {
        val sent = ArrayList<ByteArray>()
        val pipe = MessagePipe(transmit = { f -> sent.add(f); false }, window = 1024, fragment = 512)
        pipe.send(ByteArray(10_000))
        assertEquals(1, sent.size, "only the first fragment may be attempted while refused")
        assertEquals(10_000, pipe.queuedBytes)
        assertEquals(0, pipe.sentBytes)
        // the retried fragment is the same one: same sequence number
        pipe.onAck(pipe.sentBytes) // nothing to ack
        pipe.pump()
        assertEquals(2, sent.size)
        assertEquals(10_000, pipe.queuedBytes) // nothing was accepted, so everything is still queued
        assertEquals(0, pipe.sentBytes)
    }

    @Test
    fun `ack regressions are ignored and overshoot throws`() {
        val pipe = MessagePipe(transmit = { true }, window = 1024, fragment = 100)
        pipe.send(ByteArray(500))
        val total = pipe.sentBytes
        assertTrue(total > 500, "headers must count towards sentBytes")
        pipe.onAck(10)
        assertEquals(total - 10, pipe.inFlight)
        pipe.onAck(5) // regression: ignored
        assertEquals(total - 10, pipe.inFlight)
        pipe.onAck(total)
        assertTrue(pipe.idle)
        pipe.onAck(1) // regression after a full ack: ignored
        assertTrue(pipe.idle)
        assertFailsWith<WireException> { pipe.onAck(total + 1) }
    }

    @Test
    fun `assembler throws on wrong sequence numbers`() {
        val received = ArrayList<ByteArray>()
        val assembler = MessageAssembler(onMessage = { received.add(it) }, ack = {})
        assembler.onFragment(frame(0, true, byteArrayOf(1)))
        assertContentEquals(byteArrayOf(1), received[0])
        assertFailsWith<WireException> { assembler.onFragment(frame(5, true, byteArrayOf(2))) }
        val fresh = MessageAssembler(onMessage = {}, ack = {})
        fresh.onFragment(frame(0, true, ByteArray(0)))
    }

    @Test
    fun `assembler throws on truncated fragment headers`() {
        val assembler = MessageAssembler(onMessage = {}, ack = {})
        assertFailsWith<WireException> { assembler.onFragment(ByteArray(0)) }
        assertFailsWith<WireException> { assembler.onFragment(byteArrayOf(0)) } // seq but no flags
    }

    @Test
    fun `assembler acknowledges after ackEvery and at message end`() {
        val chunks = ArrayList<Long>()
        val assembler = MessageAssembler(onMessage = {}, ack = { chunks.add(it) }, ackEvery = 10)
        val payload = ByteArray(8)
        // each fragment is 2 header bytes + 8 payload = ackEvery; a message end also acks
        assembler.onFragment(frame(0, false, payload))
        assembler.onFragment(frame(1, false, payload))
        assembler.onFragment(frame(2, true, payload))
        assembler.onFragment(frame(3, false, payload))
        assembler.onFragment(frame(4, false, payload))
        assembler.onFragment(frame(5, true, payload))
        assertEquals(List(6) { 10L }, chunks)
    }

    @Test
    fun `assembler throws when a message passes maxMessage`() {
        val assembler = MessageAssembler(onMessage = {}, ack = {}, maxMessage = 10)
        assembler.onFragment(frame(0, false, ByteArray(8)))
        assertFailsWith<WireException> { assembler.onFragment(frame(1, false, ByteArray(8))) }
    }

    @Test
    fun `pipe keeps queued accounting while refused mid message`() {
        var accept = false
        val frames = ArrayList<ByteArray>()
        val pipe = MessagePipe(transmit = { f -> if (accept) { frames.add(f); true } else false }, window = 128 * 1024, fragment = 100)
        pipe.send(ByteArray(250))
        assertEquals(0, pipe.sentBytes)
        assertEquals(250, pipe.queuedBytes)
        assertFalse(pipe.idle)
        accept = true
        pipe.pump()
        assertEquals(3, frames.size)
        assertEquals(0, pipe.queuedBytes)
        // no acks were delivered, so everything transmitted is still in flight
        assertEquals(pipe.sentBytes, pipe.inFlight)
        pipe.onAck(pipe.sentBytes)
        assertTrue(pipe.idle)
    }
}
