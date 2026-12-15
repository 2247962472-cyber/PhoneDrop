package com.phonedrop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class TransferBadgeStoreTest {

    @Before
    fun setUp() {
        TransferBadgeStore.clearAll()
    }

    @Test
    fun distinguishesSentAndReceivedAndClearsOnViewOrReset() {
        TransferBadgeStore.markSent("content://media/external/downloads/1", "notes.pdf", 1024L, "h1")
        TransferBadgeStore.markReceived("content://media/external/downloads/2", "report.pdf", 2048L, "h2")

        assertEquals(TransferBadge.SENT, TransferBadgeStore.getByHistoryId("h1"))
        assertEquals(TransferBadge.RECEIVED, TransferBadgeStore.getByHistoryId("h2"))
        assertEquals(
            TransferBadge.SENT,
            TransferBadgeStore.get("content://media/external/downloads/1", "notes.pdf", 1024L)
        )
        // Fallback match by name+size when picker URI differs from MediaStore URI
        assertEquals(
            TransferBadge.SENT,
            TransferBadgeStore.get("content://com.android.providers.downloads.documents/document/1", "notes.pdf", 1024L)
        )
        assertEquals(
            TransferBadge.RECEIVED,
            TransferBadgeStore.get("content://media/external/downloads/2", "report.pdf", 2048L)
        )

        TransferBadgeStore.clear("content://media/external/downloads/1", "notes.pdf", 1024L)
        assertNull(TransferBadgeStore.getByHistoryId("h1"))
        assertNull(TransferBadgeStore.get("content://media/external/downloads/1", "notes.pdf", 1024L))
        assertEquals(
            TransferBadge.RECEIVED,
            TransferBadgeStore.get("content://media/external/downloads/2", "report.pdf", 2048L)
        )

        TransferBadgeStore.clearAll()
        assertNull(TransferBadgeStore.get("content://media/external/downloads/2", "report.pdf", 2048L))
    }
}
