package com.grindrplus.hooks.antiblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ConversationSnapshotTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun snapshot_extractsOneToOnePartners() {
        val partners = ConversationSnapshot.partners(listOf("1:2", "3:1", "group-abc", "4:5"), 1L)
        assertEquals(setOf(2L, 3L), partners)
    }

    @Test
    fun snapshot_unknownMyIdYieldsNothing() {
        val partners = ConversationSnapshot.partners(listOf("1:2", "3:1"), null)
        assertTrue(partners.isEmpty())
    }

    @Test
    fun snapshot_vanished() {
        assertEquals(setOf(2L, 4L), ConversationSnapshot.vanished(setOf(2L, 3L, 4L), setOf(3L)))
    }

    @Test
    fun store_roundTrip() {
        val store = SnapshotStore(File(tempFolder.root, "grindrplus_chat_partners.json"))
        val snapshot = Snapshot(setOf(2L), setOf(4L))
        store.write(snapshot)
        assertEquals(snapshot, store.read())
    }

    @Test
    fun store_roundTripWithOwnerAndRetry() {
        val store = SnapshotStore(File(tempFolder.root, "grindrplus_chat_partners.json"))
        val snapshot = Snapshot(setOf(2L, 3L), setOf(4L), mapOf(2L to "Two"), owner = 1L, retry = setOf(3L))
        store.write(snapshot)
        assertEquals(snapshot, store.read())
    }

    @Test
    fun store_oldFileWithoutOwnerReadsAsUnknownOwner() {
        val file = File(tempFolder.root, "grindrplus_chat_partners.json")
        file.writeText("""{"partners":[2],"alerted":[],"names":{}}""")
        val read = SnapshotStore(file).read()!!
        assertNull(read.owner)
        assertTrue(read.retry.isEmpty())
    }

    @Test
    fun forOwner_sameAccountKeepsSavedState() {
        val saved = Snapshot(setOf(2L), setOf(4L), owner = 1L, retry = setOf(5L))
        assertEquals(saved, ConversationSnapshot.forOwner(saved, 1L))
    }

    @Test
    fun forOwner_otherOrUnknownAccountStartsFresh() {
        val fresh = Snapshot(emptySet(), emptySet(), owner = 1L)
        assertEquals(fresh, ConversationSnapshot.forOwner(Snapshot(setOf(2L), setOf(4L), owner = 9L), 1L))
        assertEquals(fresh, ConversationSnapshot.forOwner(Snapshot(setOf(2L), setOf(4L)), 1L))
        assertEquals(fresh, ConversationSnapshot.forOwner(null, 1L))
    }

    @Test
    fun withoutPartners_dropsPartnerNameAndRetryButKeepsAlerted() {
        val saved = Snapshot(setOf(2L, 3L), setOf(2L), mapOf(2L to "Two", 3L to "Three"), owner = 1L, retry = setOf(2L))
        val updated = saved.withoutPartners(setOf(2L))
        assertEquals(Snapshot(setOf(3L), setOf(2L), mapOf(3L to "Three"), owner = 1L, retry = emptySet()), updated)
    }

    @Test
    fun store_damagedFileIsNothingSaved() {
        val file = File(tempFolder.root, "partners.json").apply { writeText("{\"partners\":[1") }
        assertNull(SnapshotStore(file).read())
    }

    @Test(expected = IOException::class)
    fun store_unreadableFileIsNotNothingSaved() {
        // A folder in the file's place can't be read as one.
        SnapshotStore(tempFolder.newFolder("partners.json")).read()
    }

    @Test
    fun recentlyRemoved_forgetsAfterKeepTime() {
        var now = 1_000L
        val removed = RecentlyRemoved(keepMs = 600_000L) { now }
        removed.add(listOf(2L, 3L))
        now += 599_000L
        assertEquals(setOf(2L, 3L), removed.current())
        now += 1_000L
        assertTrue(removed.current().isEmpty())
    }
}
