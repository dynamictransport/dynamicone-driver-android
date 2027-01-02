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
    private fun rows(frame: ByteArray) = (frame[7].toInt() and 0xFF shl 8) or (frame[6].toInt() and 0xFF)

    @Test
    fun `a page is sent in the order that printed after the printer said who it is`() = runBlocking {
        documents.pageCount = 1

        assertEquals(PrintOutcome.Printed(1), documentPrinter().print(file))

        assertEquals(7, printer.writes.size)
        assertArrayEquals(A4PrinterProtocol.ASK_MODEL, printer.writes[0])
        assertArrayEquals(A4PrinterProtocol.PAPER_ROLL, printer.writes[1])
        assertArrayEquals(ByteArray(12), printer.writes[2])
        assertArrayEquals(A4PrinterProtocol.ENABLE, printer.writes[3])
        assertArrayEquals(A4PrinterProtocol.pageFrame(raster(rows = 1), PageFraming.PLAIN), printer.writes[4])
        assertArrayEquals(A4PrinterProtocol.FEED_OUT, printer.writes[5])
        assertArrayEquals(A4PrinterProtocol.STOP, printer.writes[6])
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
    fun `an error from the printer ends the print with its reason`() = runBlocking {
        val reasons = mapOf(0x04 to PrintFailure.PRINTER_NO_PAPER, 0x02 to PrintFailure.PRINTER_LID_OPEN, 0x06 to PrintFailure.PRINTER_LID_OPEN, 0x01 to PrintFailure.PRINTER_ERROR)
        for ((reason, failure) in reasons) {
            printer.afterPage = listOf(byteArrayOf(0xFF.toByte(), reason.toByte()))

            assertEquals(PrintOutcome.Failed(failure), documentPrinter().print(file))
        }
    }

    @Test
    fun `a picture goes in packets of twenty bytes, whole and in order`() = runBlocking {
        val page = raster(rows = 50)

        assertEquals(PrintOutcome.Printed(1), documentPrinter(testPage = { page }).printTestPage())

        val picture = printer.writes.drop(4).dropLast(2)
        assertEquals(listOf(20, 20, 20, 20, 20, 8), picture.map { it.size })
        assertArrayEquals(A4PrinterProtocol.pageFrame(page, PageFraming.PLAIN), picture.reduce { all, packet -> all + packet })
    }

    @Test
    fun `no packet leaves without a credit of the printer, and one credit stays with it`() = runBlocking {
        printer.grant = 0
        val sparing = object : PrinterLink {
            override suspend fun open(): PrinterSession {
                val session = printer.open()
                return object : PrinterSession by session {
                    private var greeted = false

                    // Three credits when the connection is up, as the real printer gives, and none after.
                    override suspend fun receive(timeoutMillis: Long): ByteArray? =
                        session.receive(timeoutMillis) ?: byteArrayOf(0x01, 0x03).takeIf { !greeted }.also { greeted = true }
                }
            }
        }

        val outcome = DocumentPrinter(sparing, documents, { raster(rows = 50) }, NoOpLogger).printTestPage()

        assertEquals(PrintOutcome.Failed(PrintFailure.PRINTER_NO_ANSWER), outcome)
        assertEquals(listOf(20, 20), printer.writes.drop(4).map { it.size })
        assertEquals(1, printer.closed)
    }

    @Test
    fun `paper that runs out in the middle of a picture stops the picture`() = runBlocking {
        printer.duringPicture = 2 to byteArrayOf(0xFF.toByte(), 0x04)

        assertEquals(PrintOutcome.Failed(PrintFailure.PRINTER_NO_PAPER), documentPrinter(testPage = { raster(rows = 50) }).printTestPage())

        assertEquals(2, printer.writes.size - 4)
    }

    @Test
    fun `the end of a trouble is no error`() = runBlocking {
        documents.pageCount = 1
        printer.duringPicture = 1 to byteArrayOf(0xFF.toByte(), 0x00)

        assertEquals(PrintOutcome.Printed(1), documentPrinter().print(file))
    }

    @Test
    fun `what the printer says besides credits, errors and the confirmation is passed over`() = runBlocking {
        documents.pageCount = 1
        val chatty = object : PrinterLink {
            override suspend fun open() = object : PrinterSession {
                private val incoming = ArrayDeque<ByteArray>()

                override suspend fun write(bytes: ByteArray) {
                    if (bytes.contentEquals(A4PrinterProtocol.ASK_MODEL)) incoming += listOf(byteArrayOf(0x01, 0x07), byteArrayOf(0x02, 0xB9.toByte(), 0x00), "FICHERO_6181".toByteArray())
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
        assertEquals(PrintOutcome.Printed(1), documentPrinter(testPage = { raster(rows = 5) }).printTestPage())

        assertArrayEquals(A4PrinterProtocol.pageFrame(raster(rows = 5), PageFraming.PLAIN), printer.frames.single())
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
