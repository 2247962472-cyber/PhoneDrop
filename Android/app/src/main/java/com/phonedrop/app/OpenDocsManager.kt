package com.phonedrop.app

enum class DocKind { PDF, IMAGE }

data class OpenDoc(
    val uriStr: String,
    val name: String,
    val kind: DocKind,
    var pdfPage: Int = 0,
    var pdfScrollOffset: Int = 0,
    var hasPdfPos: Boolean = false,
    var zoomScale: Float = 1f,
    var zoomTransX: Float = 0f,
    var zoomTransY: Float = 0f,
    var imgScale: Float = 1f,
    var imgTx: Float = 0f,
    var imgTy: Float = 0f,
    var hasImgZoom: Boolean = false
)

/** 管理应用内同时打开的多个文档标签页及当前激活索引。 */
object OpenDocsManager {
    private val docs = mutableListOf<OpenDoc>()
    private var activeIndex = -1

    @Synchronized
    fun openOrActivate(uriStr: String, name: String, kind: DocKind): Int {
        val existing = docs.indexOfFirst { it.uriStr == uriStr }
        if (existing >= 0) {
            activeIndex = existing
            return existing
        }
        docs.add(OpenDoc(uriStr, name, kind))
        activeIndex = docs.lastIndex
        return activeIndex
    }

    @Synchronized
    fun select(index: Int): OpenDoc? {
        if (index !in docs.indices) return null
        activeIndex = index
        return docs[index]
    }

    @Synchronized
    fun close(index: Int): OpenDoc? {
        if (index !in docs.indices) return activeDoc()
        docs.removeAt(index)
        if (docs.isEmpty()) {
            activeIndex = -1
            return null
        }
        if (activeIndex > index) {
            activeIndex -= 1
        } else if (activeIndex >= docs.size) {
            activeIndex = docs.lastIndex
        }
        return docs[activeIndex]
    }

    @Synchronized
    fun removeByUri(uriStr: String) {
        val idx = docs.indexOfFirst { it.uriStr == uriStr }
        if (idx >= 0) close(idx)
    }

    @Synchronized
    fun closeAll() {
        docs.clear()
        activeIndex = -1
    }

    @Synchronized
    fun all(): List<OpenDoc> = docs.toList()

    @Synchronized
    fun activeDoc(): OpenDoc? = docs.getOrNull(activeIndex)

    @Synchronized
    fun activeIdx(): Int = activeIndex

    @Synchronized
    fun count(): Int = docs.size
}
