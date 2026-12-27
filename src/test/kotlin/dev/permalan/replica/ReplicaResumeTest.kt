// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import net.minecraft.nbt.CompoundTag
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** What a successor sees: whole messages from [HostReplica], blobs decoded with the static dictionary. */
class ResumeTestSuccessor {
    val files = HashMap<String, ByteArray>()
    val order = ArrayList<String>()
    var received = 0
    private val receiver = BlobReceiver(HostReplica.DICTIONARY)

    fun receive(message: ByteArray) {
        received++
        val m = unzipMessage(message)
        when (m[0].toInt()) {
            Msg.BLOB -> when (val r = receiver.decode(m.copyOfRange(1, m.size))) {
                is BlobResult.Ok -> {
                    files[r.key] = r.value
                    order.add(r.key)
                }
                is BlobResult.NeedFull -> fail("unexpected NeedFull for ${r.key}")
            }
            Msg.DELETED -> files.remove(ByteIn(m.copyOfRange(1, m.size)).utf())
            Msg.MARK -> {}
        }
    }
}

class ReplicaResumeTest {

    /** Nothing to look up in a test: the replica never needs the world for plain blobs. */
    private val emptyWorld = object : HostWorld {
        override fun readColumn(key: ColumnKey, then: (CompoundTag) -> Unit) = Unit
        override fun section(chunk: CompoundTag, y: Int): SectionOps? = null
    }

    private fun bytes(seed: Int, n: Int = 64): ByteArray = ByteArray(n) { (it * 31 + seed).toByte() }

    @Test
    fun `changes before and after the mark reach a successor starting from the committed copy`() {
        val log = ReplicaLog()
        val succ = ResumeTestSuccessor()
        val replica = HostReplica(log, emptyWorld) { m -> succ.receive(m) }

        log.start(null)
        log.blob("f|old", bytes(1)) // in the base copy, not on the wire
        log.mark(1)
        log.blob("f|a", bytes(2))
        log.committed(1, "head1")

        replica.begin("head1")
        log.blob("f|b", bytes(3))
        replica.blob("f|b", bytes(3)) // live change before the base is ready: only logged

        assertTrue(replica.baseReady("head1"))
        assertContentEquals(bytes(2), succ.files["f|a"])
        assertContentEquals(bytes(3), succ.files["f|b"])
        assertFalse(succ.files.containsKey("f|old"), "f|old belongs to the base copy, not to the log")
    }

    @Test
    fun `changes during the base download survive a newer committed copy`() {
        val log = ReplicaLog()
        val succ = ResumeTestSuccessor()
        val replica = HostReplica(log, emptyWorld) { m -> succ.receive(m) }

        log.start(null)
        log.mark(1)
        log.committed(1, "head1")

        replica.begin("head1")
        log.blob("f|a", bytes(2))
        log.mark(2)
        log.committed(2, "head2") // the host uploads again while the successor is still downloading
        log.blob("f|b", bytes(3))

        assertTrue(replica.baseReady("head1"))
        assertContentEquals(bytes(2), succ.files["f|a"])
        assertContentEquals(bytes(3), succ.files["f|b"])
    }

    @Test
    fun `baseReady with an unknown head returns false and sends nothing`() {
        val log = ReplicaLog()
        val succ = ResumeTestSuccessor()
        val replica = HostReplica(log, emptyWorld) { m -> succ.receive(m) }

        log.start(null)
        log.mark(1)
        log.committed(1, "head1")

        replica.begin("head1")
        assertFalse(replica.baseReady("head0"))
        assertEquals(0, succ.received)
    }

    @Test
    fun `successor disconnecting halfway leaves complete messages only and the next successor recovers`() {
        val log = ReplicaLog()
        val old = bytes(1, 4096)
        val v1 = bytes(2, 4096)
        val v2 = bytes(3, 4096)
        val v3 = bytes(4, 4096)
        val sentValues = listOf(old, v1, v2, v3)

        log.start(null)
        log.blob("f|old", old)
        log.mark(1)
        log.blob("f|a", v1)
        log.committed(1, "head1")

        // The base copy at head1 is {f|old}; f|b is logged before mark(2), so the cloud copy
        // at head2 is {f|old, f|a, f|b} and everything after it (f|c) has to travel again.
        val base = mapOf("f|old" to old, "f|a" to v1, "f|b" to v2)

        val fakeA = ResumeTestSuccessor()
        var firstBlobDelivered = false
        var extraFragments = 0
        var deliverFragment: ((ByteArray) -> Unit)? = null
        val pipe = MessagePipe(
            transmit = { fragment ->
                if (!firstBlobDelivered) {
                    deliverFragment?.invoke(fragment)
                    true
                } else if (extraFragments < 1) { // one more fragment of the next message, then the link dies
                    extraFragments++
                    deliverFragment?.invoke(fragment)
                    true
                } else false
            },
            window = 32,
            fragment = 32,
        )
        val assembler = MessageAssembler(
            onMessage = { m ->
                if (unzipMessage(m)[0].toInt() == Msg.BLOB) firstBlobDelivered = true
                fakeA.receive(m)
            },
            ack = { total -> pipe.onAck(total) },
            ackEvery = 1,
        )
        deliverFragment = { f -> assembler.onFragment(f) }

        val replica1 = HostReplica(log, emptyWorld) { m -> pipe.send(zipMessage(m)) }
        replica1.begin("head1")
        log.blob("f|b", v2)
        replica1.blob("f|b", v2)
        log.mark(2)
        log.committed(2, "head2")
        log.blob("f|c", v3)
        replica1.blob("f|c", v3)
        assertTrue(replica1.baseReady("head1"))

        // The dead successor only ever stored whole values, and it never saw f|b.
        assertTrue(fakeA.files.isNotEmpty(), "the first successor should have got the first blob at least")
        for ((k, got) in fakeA.files) {
            assertTrue(sentValues.any { it.contentEquals(got) }, "$k was delivered as a partial value")
        }
        assertFalse(fakeA.files.containsKey("f|b"), "the message cut mid-fragment must not be delivered")

        // A new successor starts from the latest committed copy and ends up complete.
        val fakeB = ResumeTestSuccessor()
        val replica2 = HostReplica(log, emptyWorld) { m -> fakeB.receive(m) }
        replica2.begin("head2")
        assertTrue(replica2.baseReady("head2"))

        // Over the wire the new replica only sends what is after head2; the rest comes from the copy.
        assertEquals(setOf("f|c"), fakeB.files.keys)
        assertContentEquals(v3, fakeB.files["f|c"])
        val final = base + fakeB.files
        for ((k, v) in final) assertContentEquals(v, final[k], "final $k")
        assertEquals(base.keys + "f|c", final.keys)
    }

    @Test
    fun `deleting a file removes it from the successor`() {
        val log = ReplicaLog()
        val succ = ResumeTestSuccessor()
        val replica = HostReplica(log, emptyWorld) { m -> succ.receive(m) }

        log.start(null)
        log.mark(1)
        log.committed(1, "head1")

        replica.begin("head1")
        assertTrue(replica.baseReady("head1"))

        log.blob("f|x", bytes(9))
        replica.blob("f|x", bytes(9))
        assertContentEquals(bytes(9), succ.files["f|x"])

        log.blob("f|x", null)
        replica.blob("f|x", null)
        assertFalse(succ.files.containsKey("f|x"))
    }

    @Test
    fun `what a chunk stored late has replaced comes again after it`() {
        val log = ReplicaLog()
        val live = ResumeTestSuccessor()
        val replica = HostReplica(log, emptyWorld) { m -> live.receive(m) }
        log.start(null)
        log.mark(1)
        log.committed(1, "head1")
        replica.begin("head1")
        assertTrue(replica.baseReady("head1"))
        fun blob(key: String, value: ByteArray) {
            log.blob(key, value)
            replica.blob(key, value)
        }

        blob("e|1|chunk", bytes(1)) // a chest
        log.mark(2)
        blob("e|2|chunk", bytes(2))
        blob("chunk", bytes(3)) // as it was before both
        for ((chest, value) in listOf("e|1|chunk" to bytes(1), "e|2|chunk" to bytes(2))) {
            log.again(chest, value)
            replica.again(chest, value)
        }
        assertEquals(listOf("e|1|chunk", "e|2|chunk", "chunk", "e|1|chunk", "e|2|chunk"), live.order)

        // The same for one that only comes now.
        val late = ResumeTestSuccessor()
        val other = HostReplica(log, emptyWorld) { m -> late.receive(m) }
        other.begin("head1")
        assertTrue(other.baseReady("head1"))
        assertEquals(listOf("chunk", "e|1|chunk", "e|2|chunk"), late.order)
        assertContentEquals(bytes(1), late.files["e|1|chunk"])
        assertContentEquals(bytes(2), late.files["e|2|chunk"])

        // And after an upload, when the log no longer has them.
        log.mark(3)
        log.committed(3, "head3")
        log.again("e|1|chunk", bytes(1))
        val last = ResumeTestSuccessor()
        val third = HostReplica(log, emptyWorld) { m -> last.receive(m) }
        third.begin("head3")
        assertTrue(third.baseReady("head3"))
        assertEquals(listOf("e|1|chunk"), last.order)
        assertFalse(replica.blob("chunk", bytes(3)), "the same again is not sent")
    }

    @Test
    fun `whoever asks for a chunk also gets what is newer than the stored one`() {
        val key = ColumnKey("region", 1, 2)
        val chest = "e|5|$key"
        val world = object : HostWorld {
            override fun readColumn(key: ColumnKey, then: (CompoundTag) -> Unit) = then(CompoundTag().apply {
                putString("Status", "minecraft:full")
                put("sections", net.minecraft.nbt.ListTag())
                put("block_entities", net.minecraft.nbt.ListTag())
            })
            override fun section(chunk: CompoundTag, y: Int): SectionOps? = null
            override fun newer(key: ColumnKey) = mapOf(chest to bytes(4))
        }
        val log = ReplicaLog()
        val succ = ResumeTestSuccessor()
        val replica = HostReplica(log, world) { m -> succ.receive(m) }
        log.start(null)
        log.mark(1)
        log.committed(1, "head1")
        replica.begin("head1")
        assertTrue(replica.baseReady("head1"))
        log.blob(chest, bytes(4))
        replica.blob(chest, bytes(4))
        val question = ByteOut().utf(key.toString()).long8(0).varInt(0).varInt(0).toByteArray()
        assertTrue(replica.onMessage(Msg.NEED_CHUNK, ByteIn(question)))
        assertEquals(listOf(chest, key.toString(), chest), succ.order)
        assertContentEquals(bytes(4), succ.files[chest])
    }
}
