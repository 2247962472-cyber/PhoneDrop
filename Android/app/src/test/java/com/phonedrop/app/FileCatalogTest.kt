package com.phonedrop.app

import org.junit.Assert.*
import org.junit.Test

class FileCatalogTest {
    @Test
    fun categoryMapping() {
        assertEquals("PPT", FileCatalog.categoryOf("课件.pptx"))
        assertEquals("PPT", FileCatalog.categoryOf("slides.PPT"))
        assertEquals("PDF", FileCatalog.categoryOf("论文.pdf"))
        assertEquals("Word", FileCatalog.categoryOf("报告.docx"))
        assertEquals("Word", FileCatalog.categoryOf("文档.wps"))
        assertEquals("Excel", FileCatalog.categoryOf("数据.xlsx"))
        assertEquals("Excel", FileCatalog.categoryOf("表格.csv"))
        assertEquals("图片", FileCatalog.categoryOf("photo.JPG"))
        assertEquals("视频", FileCatalog.categoryOf("demo.mp4"))
        assertEquals("音频", FileCatalog.categoryOf("bgm.mp3"))
        assertEquals("压缩包", FileCatalog.categoryOf("pack.7z"))
        assertEquals("其他", FileCatalog.categoryOf("binary.xyz"))
        assertEquals("其他", FileCatalog.categoryOf("README"))
    }

    @Test
    fun subdirAndSanitization() {
        assertEquals("PDF", FileCatalog.computeSubdir("book.pdf", ""))
        assertEquals("课件/第1章", FileCatalog.computeSubdir("a.pptx", "../课件/第1章"))
        assertEquals("PPT", FileCatalog.computeSubdir("a.pptx", "../../.."))
    }

    @Test
    fun uniqueNameDeduplication() {
        val existing = setOf("A.pdf", "a (1).pdf", "note")
        assertEquals("a (2).pdf", FileCatalog.uniqueName("a.pdf", existing))
        assertEquals("note (1)", FileCatalog.uniqueName("note", existing))
        assertEquals("fresh.pptx", FileCatalog.uniqueName("fresh.pptx", existing))
    }

    @Test
    fun mimeTypes() {
        assertEquals("application/pdf", FileCatalog.mimeTypeOf("test.PDF"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            FileCatalog.mimeTypeOf("deck.pptx")
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            FileCatalog.mimeTypeOf("doc.docx")
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            FileCatalog.mimeTypeOf("sheet.xlsx")
        )
    }

    @Test
    fun textPreviewFormatting() {
        assertEquals("hello world", textPreview("  hello\r\nworld\t "))
        val longText = "a".repeat(50)
        assertEquals("a".repeat(40) + "…", textPreview(longText))
    }
}
