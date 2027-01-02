package com.dynamictransport.dynamicone.core.print

import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** docs/29 §23: what is sent for a document, in which order, and what is told when the printer does not play along. */
class DocumentPrinterTest {

    private val printer = FakePrinter()
    private val documents = FakeDocuments()
    private val file = File("document.pdf")

    private fun documentPrinter(testPage: TestPageSource = TestPageSource { raster(rows = 9) }) = DocumentPrinter(printer, documents, testPage, NoOpLogger)

    /** The rows of a frame: page n of [FakeDocuments] is n+1 rows high. */
    private fun rows(frame: ByteArray) = (frame[4].toInt() and 0xFF shl 8) or (frame[5].toInt() and 0xFF)

    @Test
    fun `a page is sent in the maker's order after the printer said who it is`() = runBlocking {
        documents.pageCount = 1

        assertEquals(PrintOutcome.Printed(1), documentPrinter().print(file))

        assertEquals(9, printer.writes.size)
        assertArrayEquals(A4PrinterProtocol.ASK_MODEL, printer.writes[0])
        assertArrayEquals(A4PrinterProtocol.PAPER_ROLL, printer.writes[1])
        assertArrayEquals(ByteArray(12), printer.writes[2])
        assertArrayEquals(A4PrinterProtocol.ENABLE, printer.writes[3])
        assertArrayEquals(A4PrinterProtocol.pageFrame(raster(rows = 1), PageFraming.COMPRESSED), printer.writes[4])
        assertArrayEquals(A4PrinterProtocol.POSITION, printer.writes[5])
        assertArrayEquals(A4PrinterProtocol.ADJUST_POSITION, printer.writes[6])
        assertArrayEquals(A4PrinterProtocol.FEED_OUT, printer.writes[7])
        assertArrayEquals(A4PrinterProtocol.STOP, printer.writes[8])
        assertEquals(1, printer.closed)
        assertEquals(1, documents.closed)
    }

    @Test
    fun `copies come out one whole document after the other over one connection`() = runBlocking {
        assertEquals(PrintOutcome.Printed(4), documentPrinter().print(file, copies = 2))

        assertEquals(listOf(1, 2, 1, 2), printer.frames.map(::rows))
        assertEquals(1, printer.sessions)
    }

    @Test
    fun `something that carries the name but does not answer like the model gets no page`() = runBlocking {
        printer.modelAnswer = "OTHER".toByteArray()

        assertEquals(PrintOutcome.Failed(PrintFailure.PRINTER_UNKNOWN), documentPrinter().print(file))

        assertTrue(printer.frames.isEmpty())
        assertEquals(1, printer.closed)
    }

    @Test
    fun `a printer that cannot be reached is told with its reason`() = runBlocking {
        for (failure in listOf(PrintFailure.NO_BLUETOOTH, PrintFailure.BLUETOOTH_OFF, PrintFailure.BLUETOOTH_PERMISSION, PrintFailure.PRINTER_NOT_FOUND)) {
            printer.reachable = failure
            assertEquals(PrintOutcome.Failed(failure), documentPrinter().print(file))
        }
        assertTrue(printer.writes.isEmpty())
    }

    @Test
    fun `a page the printer does not confirm ends the print and tells how many sheets are out`() = runBlocking {
        documents.pageCount = 3
        printer.afterPage = listOf(byteArrayOf(0xAA.toByte()), null)

        assertEquals(PrintOutcome.Failed(PrintFailure.PRINTER_NO_ANSWER, sheets = 1), documentPrinter().print(file))

        assertEquals(listOf(1, 2), printer.frames.map(::rows))
    }

    @Test
    fun `an error from the printer ends the print`() = runBlocking {
        printer.afterPage = listOf(byteArrayOf(0xFF.toByte(), 0x04))

        assertEquals(PrintOutcome.Failed(PrintFailure.PRINTER_ERROR), documentPrinter().print(file))
    }

    @Test
    fun `the printer's busy marks before the confirmation are passed over`() = runBlocking {
        documents.pageCount = 1
        val chatty = object : PrinterLink {
            override suspend fun open() = object : PrinterSession {
                private val incoming = ArrayDeque<ByteArray>()

                override suspend fun write(bytes: ByteArray) {
                    if (bytes.contentEquals(A4PrinterProtocol.ASK_MODEL)) incoming += listOf(byteArrayOf(0x01, 0x03), "FICHERO_6181".toByteArray())
                    if (bytes.contentEquals(A4PrinterProtocol.STOP)) incoming += listOf(byteArrayOf(0xFB.toByte(), 0x02), byteArrayOf(0xFB.toByte(), 0x00), byteArrayOf(0xAA.toByte()))
                }

                override suspend fun receive(timeoutMillis: Long) = incoming.removeFirstOrNull()

                override fun close() = Unit
            }
        }

        assertEquals(PrintOutcome.Printed(1), DocumentPrinter(chatty, documents, { raster() }, NoOpLogger).print(file))
    }

    @Test
    fun `a file that is not a PDF or has too many pages never reaches the printer`() = runBlocking {
        documents.pageCount = null
        assertEquals(PrintOutcome.Failed(PrintFailure.NOT_A_PDF), documentPrinter().print(file))
        documents.pageCount = 0
        assertEquals(PrintOutcome.Failed(PrintFailure.NOT_A_PDF), documentPrinter().print(file))
        documents.pageCount = 16
        assertEquals(PrintOutcome.Failed(PrintFailure.TOO_MANY_PAGES), documentPrinter().print(file, copies = 2))
        documents.pageCount = 30
        assertEquals(PrintOutcome.Printed(30), documentPrinter().print(file))

        assertEquals(1, printer.sessions)
    }

    @Test
    fun `a page that cannot be drawn ends the print after the pages before it`() = runBlocking {
        documents.pageCount = 3
        documents.brokenPage = 1

        assertEquals(PrintOutcome.Failed(PrintFailure.NOT_A_PDF, sheets = 1), documentPrinter().print(file))
    }

    @Test
    fun `the test page is one sheet`() = runBlocking {
        assertEquals(PrintOutcome.Printed(1), documentPrinter().printTestPage(PageFraming.PLAIN))

        assertArrayEquals(A4PrinterProtocol.pageFrame(raster(rows = 9), PageFraming.PLAIN), printer.frames.single())
    }

    @Test
    fun `a second print while one runs is refused`() = runBlocking {
        val drawing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val documentPrinter = documentPrinter(
            testPage = {
                drawing.complete(Unit)
                release.await()
                raster()
            },
        )
        val first = async { documentPrinter.printTestPage() }
        drawing.await()

        assertEquals(PrintOutcome.Failed(PrintFailure.BUSY), documentPrinter.print(file))

        release.complete(Unit)
        assertEquals(PrintOutcome.Printed(1), first.await())
        assertEquals(PrintOutcome.Printed(2), documentPrinter.print(file))
    }
}
