package com.c0dex.core.merge

import com.c0dex.core.crypto.KeyHierarchy
import com.c0dex.core.format.ContainerCodec
import com.c0dex.core.format.KdfConfig
import com.c0dex.core.format.RecordEnvelope
import com.c0dex.core.format.RecordPayload
import com.c0dex.core.format.VaultContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultMergerTest {

    private val dek = KeyHierarchy.newDek()
    private val kdf = KdfConfig(8192, 1, 1, ByteArray(16))
    private val wrap = KeyHierarchy.Wrap("master", ByteArray(12), ByteArray(48))

    private fun env(id: String, updatedAt: Long, deleted: Boolean = false, desc: String = "d"): RecordEnvelope =
        ContainerCodec.sealPayload(dek, id, RecordPayload(desc, "p", 1L, updatedAt, deleted))

    private fun container(records: List<RecordEnvelope>) = VaultContainer(kdf, listOf(wrap), records)

    private fun ids(c: VaultContainer) = c.records.map { it.id }

    @Test
    fun unionOfDisjointIds() {
        val a = container(listOf(env("a", 10)))
        val b = container(listOf(env("b", 10)))
        assertEquals(listOf("a", "b"), ids(VaultMerger.merge(dek, a, b)))
    }

    @Test
    fun newerUpdatedAtWins() {
        val a = container(listOf(env("x", 10, desc = "old")))
        val b = container(listOf(env("x", 20, desc = "new")))
        val m = VaultMerger.merge(dek, a, b)
        assertEquals("new", ContainerCodec.openPayload(dek, m.records[0])!!.description)
    }

    @Test
    fun newerTombstoneWins() {
        val a = container(listOf(env("x", 10)))
        val b = container(listOf(env("x", 20, deleted = true)))
        val m = VaultMerger.merge(dek, a, b)
        assertTrue(ContainerCodec.openPayload(dek, m.records[0])!!.deleted)
    }

    @Test
    fun newerLiveResurrectsOverOldTombstone() {
        val a = container(listOf(env("x", 20, deleted = true)))
        val b = container(listOf(env("x", 30)))
        val m = VaultMerger.merge(dek, a, b)
        assertTrue(!ContainerCodec.openPayload(dek, m.records[0])!!.deleted)
    }

    @Test
    fun tieUpdatedAtTombstoneWins() {
        val a = container(listOf(env("x", 10)))
        val b = container(listOf(env("x", 10, deleted = true)))
        val m = VaultMerger.merge(dek, a, b)
        assertTrue(ContainerCodec.openPayload(dek, m.records[0])!!.deleted)
    }

    @Test
    fun fullTieIsSymmetric() {
        val a = container(listOf(env("x", 10, desc = "one")))
        val b = container(listOf(env("x", 10, desc = "two")))
        val ab = VaultMerger.merge(dek, a, b)
        val ba = VaultMerger.merge(dek, b, a)
        assertTrue(ab.records[0].ct.contentEquals(ba.records[0].ct))
    }

    @Test
    fun idempotentSelfMerge() {
        val a = container(listOf(env("x", 10), env("y", 5)))
        val m = VaultMerger.merge(dek, a, a)
        assertEquals(ids(a), ids(m))
        assertTrue(a.records[0].ct.contentEquals(m.records[0].ct))
    }

    @Test
    fun mergeThenMergeAgainStable() {
        val a = container(listOf(env("x", 10)))
        val b = container(listOf(env("x", 20), env("z", 1)))
        val ab = VaultMerger.merge(dek, a, b)
        val abb = VaultMerger.merge(dek, ab, b)
        assertEquals(ids(ab), ids(abb))
    }

    @Test
    fun corruptSideYieldsToReadable() {
        val good = env("x", 10)
        val corrupt = good.copy(ct = good.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        val a = container(listOf(corrupt))
        val b = container(listOf(good))
        val m = VaultMerger.merge(dek, a, b)
        assertTrue(m.records[0].ct.contentEquals(good.ct))
    }

    @Test
    fun outputSortedById() {
        val a = container(listOf(env("z", 1), env("a", 1), env("m", 1)))
        assertEquals(listOf("a", "m", "z"), ids(VaultMerger.merge(dek, a, container(emptyList()))))
    }

    @Test
    fun foreignSideDetected() {
        val otherDek = KeyHierarchy.newDek()
        val b = container(listOf(ContainerCodec.sealPayload(otherDek, "f", RecordPayload("x", "p", 1L, 10))))
        assertTrue(VaultMerger.isForeign(dek, b))
    }

    @Test
    fun ownSideNotForeign() {
        assertFalse(VaultMerger.isForeign(dek, container(listOf(env("x", 10)))))
    }

    @Test
    fun emptySideNotForeign() {
        assertFalse(VaultMerger.isForeign(dek, container(emptyList())))
    }

    @Test
    fun partiallyCorruptOwnSideNotForeign() {
        val good = env("x", 10)
        val corrupt = good.copy(ct = good.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        assertFalse(VaultMerger.isForeign(dek, container(listOf(corrupt, env("y", 5)))))
    }

    // ===== D-036 =====
    private val now = 200_000_000_000L
    private val ancient = now - VaultMerger.TOMBSTONE_HORIZON_MS - 1

    @Test fun compactRemovesOldTombstone() {
        val c = container(listOf(env("x", ancient, deleted = true), env("y", now)))
        assertEquals(listOf("y"), ids(VaultMerger.compact(dek, c, now)))
    }
    @Test fun compactKeepsFreshTombstone() {
        val c = container(listOf(env("x", now - 1000, deleted = true)))
        assertEquals(listOf("x"), ids(VaultMerger.compact(dek, c, now)))
    }
    @Test fun compactKeepsOldLiveRecord() {
        val c = container(listOf(env("x", ancient)))
        assertEquals(listOf("x"), ids(VaultMerger.compact(dek, c, now)))
    }
    @Test fun compactKeepsUnreadableRecord() {
        val good = env("x", ancient, deleted = true)
        val bad = good.copy(ct = good.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        assertEquals(listOf("x"), ids(VaultMerger.compact(dek, container(listOf(bad)), now)))
    }
    @Test fun compactIsIdempotent() {
        val c = container(listOf(env("x", ancient, deleted = true), env("y", now)))
        val once = VaultMerger.compact(dek, c, now)
        assertEquals(ids(once), ids(VaultMerger.compact(dek, once, now)))
        assertEquals(0, VaultMerger.countCompactable(dek, once, now))
    }
    @Test fun compactKeepsHeaderAndCount() {
        val c = container(listOf(env("x", ancient, deleted = true)))
        assertEquals(1, VaultMerger.countCompactable(dek, c, now))
        val r = VaultMerger.compact(dek, c, now)
        assertTrue(c.kdf.salt.contentEquals(r.kdf.salt))
        assertEquals(c.wraps.size, r.wraps.size)
    }
    /** Принятый риск: слияние со СТАРОЙ копией, где запись ещё жива, воскрешает её. */
    @Test fun mergeWithStaleLiveCopyResurrectsAfterCompact() {
        val compacted = VaultMerger.compact(dek, container(listOf(env("x", ancient, deleted = true))), now)
        val stale = container(listOf(env("x", ancient)))
        val m = VaultMerger.merge(dek, compacted, stale)
        assertTrue(!ContainerCodec.openPayload(dek, m.records[0])!!.deleted)
    }

    // ===== D-037 =====
    @Test fun previewDisjointCountsAdded() {
        val p = VaultMerger.preview(dek, container(listOf(env("a", 10))), container(listOf(env("b", 10))))
        assertEquals(1, p.added); assertEquals(1, p.unchanged); assertEquals(0, p.rows.size)
    }
    @Test fun previewCountsUpdateAndRemove() {
        val a = container(listOf(env("x", 10), env("y", 10)))
        val b = container(listOf(env("x", 20), env("y", 20, deleted = true)))
        val p = VaultMerger.preview(dek, a, b)
        assertEquals(1, p.updated); assertEquals(1, p.removed); assertEquals(2, p.changed)
        assertEquals(2, p.rows.size)
    }
    @Test fun previewLocalWins() {
        val p = VaultMerger.preview(dek, container(listOf(env("x", 30))), container(listOf(env("x", 20))))
        assertEquals(1, p.localWins); assertEquals(0, p.changed)
        assertEquals(VaultMerger.Side.LOCAL, p.rows[0].winner)
    }
    @Test fun previewIdenticalIsUnchanged() {
        val c = container(listOf(env("x", 10)))
        val p = VaultMerger.preview(dek, c, c)
        assertEquals(1, p.unchanged); assertEquals(0, p.rows.size)
    }
    @Test fun previewTombstoneOnlyFromOtherIsInvisible() {
        val p = VaultMerger.preview(dek, container(emptyList()), container(listOf(env("x", 10, deleted = true))))
        assertEquals(0, p.added); assertEquals(1, p.unchanged)
    }
    @Test fun previewUnreadableCounted() {
        val good = env("x", 10)
        val bad = good.copy(ct = good.ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        val p = VaultMerger.preview(dek, container(listOf(good)), container(listOf(bad)))
        assertEquals(1, p.unreadable)
        assertEquals(VaultMerger.Side.LOCAL, p.rows[0].winner)
    }
    /** Зеркальность: что у нас «применится», с той стороны — «наша новее». */
    @Test fun previewMirrorInvariant() {
        val a = container(listOf(env("x", 10), env("y", 40)))
        val b = container(listOf(env("x", 20), env("y", 30)))
        val ab = VaultMerger.preview(dek, a, b)
        val ba = VaultMerger.preview(dek, b, a)
        assertEquals(ab.updated + ab.removed, ba.localWins)
        assertEquals(ab.localWins, ba.updated + ba.removed)
    }
    @Test fun previewDoesNotMutate() {
        val a = container(listOf(env("x", 10)))
        val b = container(listOf(env("x", 20)))
        val before = ids(a) to ids(b)
        VaultMerger.preview(dek, a, b)
        assertEquals(before.first, ids(a)); assertEquals(before.second, ids(b))
    }
}