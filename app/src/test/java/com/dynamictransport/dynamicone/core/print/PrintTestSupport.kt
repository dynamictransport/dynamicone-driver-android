package com.dynamictransport.dynamicone.core.print

import java.io.File

/** A printer that is a list of what it was sent and a script of what it says back. */
class FakePrinter(
    var reachable: PrintFailure? = null,
    var modelAnswer: ByteArray? = "FICHERO_6181".toByteArray(),
    /** What the printer says after the stop of each page, in order; the last entry repeats. */
    var afterPage: List<ByteArray?> = listOf(byteArrayOf(0xAA.toByte())),
    /** The credits the printer hands out after everything it is sent; the real one gives three at a time. */
    var grant: Int = 3,
    /** What the printer says in the middle of a picture, after this many of its packets. */
    var duringPicture: Pair<Int, ByteArray>? = null,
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
                if (grant > 0) incoming += byteArrayOf(0x01, grant.toByte())
                if (writes.size > PACKETS_BEFORE_PICTURE) duringPicture?.let { (after, said) -> if (writes.size == PACKETS_BEFORE_PICTURE + after) incoming += said }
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

    /** The first packet of every picture that arrived, by its first two bytes. */
    val frames: List<ByteArray> get() = writes.filter { it.size > 8 && (it[0].toInt() == 0x1F && it[1].toInt() == 0x10 || it[0].toInt() == 0x1D && it[1].toInt() == 0x76) }

    private companion object {
        /** The question for the model, the paper, the wake-up and the enable. */
        const val PACKETS_BEFORE_PICTURE = 4
    }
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
