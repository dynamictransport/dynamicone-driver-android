package com.dynamictransport.dynamicone.core.print

import java.io.File

/** A printer that is a list of what it was sent and a script of what it says back. */
class FakePrinter(
    var reachable: PrintFailure? = null,
    var modelAnswer: ByteArray? = "FICHERO_6181".toByteArray(),
    /** What the printer says after the stop of each page, in order; the last entry repeats. */
    var afterPage: List<ByteArray?> = listOf(byteArrayOf(0xAA.toByte())),
) : PrinterLink {
    val writes = mutableListOf<ByteArray>()
    var sessions = 0
    var closed = 0
    private var pages = 0

    override suspend fun open(): PrinterSession {
        reachable?.let { throw PrinterException(it) }
        sessions++
        return object : PrinterSession {
            private val incoming = ArrayDeque<ByteArray>()

            override suspend fun write(bytes: ByteArray) {
                writes += bytes
                if (bytes.contentEquals(A4PrinterProtocol.ASK_MODEL)) modelAnswer?.let { incoming += it }
                if (bytes.contentEquals(A4PrinterProtocol.STOP)) {
                    afterPage.getOrElse(pages) { afterPage.last() }?.let { incoming += it }
                    pages++
                }
            }

            override suspend fun receive(timeoutMillis: Long): ByteArray? = incoming.removeFirstOrNull()

            override fun close() {
                closed++
            }
        }
    }

    /** The page frames that arrived, by their first two bytes. */
    val frames: List<ByteArray> get() = writes.filter { it.size > 8 && (it[0].toInt() == 0x1F && it[1].toInt() == 0x10 || it[0].toInt() == 0x1D && it[1].toInt() == 0x76) }
}

/** A document of [pageCount] pages; page n is n+1 rows high, so a frame tells which page it carries. */
class FakeDocuments(var pageCount: Int? = 2, var brokenPage: Int? = null) : PrintableDocumentOpener {
    var closed = 0

    override suspend fun open(file: File): PrintablePages? {
        val count = pageCount ?: return null
        return object : PrintablePages {
            override val pageCount = count

            override suspend fun page(index: Int): PageRaster? = if (index == brokenPage) null else raster(rows = index + 1)

            override fun close() {
                closed++
            }
        }
    }
}

fun raster(rows: Int = 1, rowBytes: Int = 2): PageRaster = PageRaster(rowBytes, rows, ByteArray(rowBytes * rows) { 0x0F })
