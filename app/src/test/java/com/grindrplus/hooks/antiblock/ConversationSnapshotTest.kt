package com.grindrplus.hooks.antiblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
}
