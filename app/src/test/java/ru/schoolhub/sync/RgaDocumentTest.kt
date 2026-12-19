package ru.schoolhub.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RgaDocumentTest {
    @Test
    fun concurrentInsertionsAtSamePositionConvergeByDeviceId() {
        val seed = RgaDocument("seed")
        val seedInsert = seed.insert(afterId = null, char = "x")

        val deviceA = RgaDocument("device-a")
        val deviceB = RgaDocument("device-b")
        deviceA.apply(seedInsert)
        deviceB.apply(seedInsert)

        val insertA = deviceA.insert(afterId = seedInsert.newId, char = "A")
        val insertB = deviceB.insert(afterId = seedInsert.newId, char = "B")

        deviceA.apply(insertB)
        deviceB.apply(insertA)

        assertEquals(deviceA.text, deviceB.text)
        assertEquals("xAB", deviceA.text)
    }

    @Test
    fun concurrentInsertionAndDeletionPreserveInsertedChildAndTombstone() {
        val seed = RgaDocument("seed")
        val parentInsert = seed.insert(afterId = null, char = "p")

        val deviceA = RgaDocument("device-a")
        val deviceB = RgaDocument("device-b")
        deviceA.apply(parentInsert)
        deviceB.apply(parentInsert)

        val childInsert = deviceA.insert(afterId = parentInsert.newId, char = "c")
        val parentDelete = deviceB.delete(parentInsert.newId)

        deviceA.apply(parentDelete)
        deviceB.apply(childInsert)

        assertEquals(deviceA.text, deviceB.text)
        assertEquals("c", deviceA.text)
        assertFalse(deviceA.visibleIds().contains(parentInsert.newId))
    }

    @Test
    fun offlineClientRestoresSnapshotThenAppliesFollowingOperations() {
        val host = RgaDocument("host")
        val firstInsert = host.insert(afterId = null, char = "A")
        host.insert(afterId = firstInsert.newId, char = "B")
        host.insert(afterId = firstInsert.newId, char = "C")
        val offlineClient = RgaDocument("offline-client")

        val snapshot = host.snapshot()
        offlineClient.loadSnapshot(snapshot)

        val laterInsert = host.insert(afterId = firstInsert.newId, char = "D")
        offlineClient.apply(laterInsert)

        assertEquals(host.text, offlineClient.text)
        assertEquals("ABCD", offlineClient.text)
    }
}
