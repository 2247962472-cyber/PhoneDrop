package com.phonedrop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class OpenDocsManagerTest {
    @Before
    fun setup() {
        OpenDocsManager.closeAll()
    }

    @Test
    fun openSwitchAndCloseTabs() {
        val idx0 = OpenDocsManager.openOrActivate("content://a.pdf", "a.pdf", DocKind.PDF)
        val idx1 = OpenDocsManager.openOrActivate("content://b.png", "b.png", DocKind.IMAGE)
        val idx2 = OpenDocsManager.openOrActivate("content://c.pdf", "c.pdf", DocKind.PDF)
        assertEquals(0, idx0)
        assertEquals(1, idx1)
        assertEquals(2, idx2)
        assertEquals(3, OpenDocsManager.count())
        assertEquals("c.pdf", OpenDocsManager.activeDoc()?.name)

        // Opening an already open doc activates its existing tab instead of duplicating
        val dup = OpenDocsManager.openOrActivate("content://a.pdf", "a.pdf", DocKind.PDF)
        assertEquals(0, dup)
        assertEquals(3, OpenDocsManager.count())
        assertEquals("a.pdf", OpenDocsManager.activeDoc()?.name)

        // Closing a tab before active shifts activeIndex properly
        OpenDocsManager.select(2)
        val afterClose0 = OpenDocsManager.close(0)
        assertEquals("c.pdf", afterClose0?.name)
        assertEquals(1, OpenDocsManager.activeIdx())

        // Closing the active last tab moves active to previous
        val afterCloseLast = OpenDocsManager.close(1)
        assertEquals("b.png", afterCloseLast?.name)
        assertEquals(0, OpenDocsManager.activeIdx())

        // Closing final tab returns null
        assertNull(OpenDocsManager.close(0))
        assertEquals(0, OpenDocsManager.count())
    }

    @Test
    fun keepsPerTabScrollAndZoomIndependent() {
        OpenDocsManager.openOrActivate("content://a.pdf", "a.pdf", DocKind.PDF)
        val docA = OpenDocsManager.activeDoc()!!
        docA.pdfPage = 2
        docA.pdfScrollOffset = -180
        docA.hasPdfPos = true
        docA.zoomScale = 2.5f
        docA.zoomTransX = -120f
        docA.zoomTransY = 45f

        OpenDocsManager.openOrActivate("content://b.pdf", "b.pdf", DocKind.PDF)
        val docB = OpenDocsManager.activeDoc()!!
        assertEquals(0, docB.pdfPage)
        assertEquals(0, docB.pdfScrollOffset)
        assertEquals(false, docB.hasPdfPos)
        assertEquals(1f, docB.zoomScale, 0.001f)

        // Switching back preserves docA's exact scroll and zoom
        val backToA = OpenDocsManager.select(0)!!
        assertEquals(2, backToA.pdfPage)
        assertEquals(-180, backToA.pdfScrollOffset)
        assertEquals(true, backToA.hasPdfPos)
        assertEquals(2.5f, backToA.zoomScale, 0.001f)
        assertEquals(-120f, backToA.zoomTransX, 0.001f)
        assertEquals(45f, backToA.zoomTransY, 0.001f)
    }
}
