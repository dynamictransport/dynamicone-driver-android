package com.dynamictransport.dynamicone.core.print

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.Inflater

/** docs/29 §23.4: the bytes the printer is sent, and the dots a picture becomes. */
class A4PrinterProtocolTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `a plain page carries its size low byte first and the rows as they are`() {
        val page = PageRaster(206, 300, ByteArray(206 * 300) { (it % 7).toByte() })

        val frame = A4PrinterProtocol.pageFrame(page, PageFraming.PLAIN)

        assertArrayEquals(bytes(0x1D, 0x76, 0x30, 0x00, 206, 0x00, 0x2C, 0x01), frame.copyOf(8))
        assertArrayEquals(page.data, frame.copyOfRange(8, frame.size))
    }

    @Test
    fun `a packed page carries its size high byte first and unpacks to the rows`() {
        val page = PageRaster(206, 300, ByteArray(206 * 300) { (it % 7).toByte() })

        val frame = A4PrinterProtocol.pageFrame(page, PageFraming.COMPRESSED)

        assertArrayEquals(bytes(0x1F, 0x10, 0x00, 206, 0x01, 0x2C), frame.copyOf(6))
        val length = (frame[6].toInt() and 0xFF shl 24) or (frame[7].toInt() and 0xFF shl 16) or (frame[8].toInt() and 0xFF shl 8) or (frame[9].toInt() and 0xFF)
        assertEquals(frame.size - 10, length)
        val unpacked = ByteArray(page.data.size)
        val inflater = Inflater().apply { setInput(frame, 10, length) }
        assertEquals(page.data.size, inflater.inflate(unpacked))
        assertTrue(inflater.finished())
        assertArrayEquals(page.data, unpacked)
    }

    @Test
    fun `a page of text is a small part of its plain size when packed`() {
        val mostlyWhite = ByteArray(206 * 2332).also { data -> for (i in data.indices step 97) data[i] = 0x3C }

        val frame = A4PrinterProtocol.pageFrame(PageRaster(206, 2332, mostlyWhite), PageFraming.COMPRESSED)

        assertTrue("${frame.size} bytes", frame.size < mostlyWhite.size / 10)
    }

    @Test
    fun `a row wider than the print head is never built`() {
        // A wider row locks the printer up until it is switched off and on.
        assertThrows(IllegalArgumentException::class.java) { PageRaster(207, 1, ByteArray(207)) }
        assertThrows(IllegalArgumentException::class.java) { PageDots.from(IntArray(1649), 1649, 1) }
        assertEquals(206, PageDots.from(IntArray(1648) { WHITE }, 1648, 1).rowBytes)
    }

    @Test
    fun `this model's enable and stop pair is sent, not its relatives'`() {
        assertArrayEquals(bytes(0x10, 0xFF, 0xFE, 0x01), A4PrinterProtocol.ENABLE)
        assertArrayEquals(bytes(0x10, 0xFF, 0xFE, 0x45), A4PrinterProtocol.STOP)
    }

    @Test
    fun `black is a set bit and the leftmost dot is the highest bit`() {
        val page = PageDots.from(intArrayOf(BLACK, WHITE, WHITE, WHITE, WHITE, WHITE, WHITE, WHITE, WHITE, BLACK), 10, 1)

        assertEquals(2, page.rowBytes)
        assertArrayEquals(bytes(0x80, 0x40), page.data)
    }

    @Test
    fun `an invisible pixel is white paper and colours are weighed as the eye sees them`() {
        val transparentBlack = 0x00000000
        val yellow = 0xFFFFFF00.toInt()
        val blue = 0xFF0000FF.toInt()

        val page = PageDots.from(intArrayOf(transparentBlack, yellow, blue), 3, 1)

        assertArrayEquals(bytes(0x20), page.data)
    }

    @Test
    fun `grey becomes a pattern with as many black dots as it is dark`() {
        val width = 400
        val height = 100
        val quarterDark = 0xFFBFBFBF.toInt()

        val page = PageDots.from(IntArray(width * height) { quarterDark }, width, height)

        val black = page.data.sumOf { Integer.bitCount(it.toInt() and 0xFF) }
        val share = black.toDouble() / (width * height)
        assertTrue("$share", share in 0.22..0.28)
    }

    @Test
    fun `what the printer says is told apart`() {
        assertTrue(A4PrinterProtocol.isAck(bytes(0xAA)))
        assertFalse(A4PrinterProtocol.isAck(bytes(0xAA, 0x00)))
        assertEquals(PrintFailure.PRINTER_NO_PAPER, A4PrinterProtocol.failure(bytes(0xFF, 0x04)))
        assertEquals(PrintFailure.PRINTER_LID_OPEN, A4PrinterProtocol.failure(bytes(0xFF, 0x06)))
        assertEquals(PrintFailure.PRINTER_ERROR, A4PrinterProtocol.failure(bytes(0xFF, 0x08)))
        assertEquals(PrintFailure.PRINTER_ERROR, A4PrinterProtocol.failure(bytes(0xFF, 0x10, 0x00, 0x00, 0x01, 0x00)))
        // The end of a trouble, the same report with nothing in it, and the busy mark of a running print.
        assertNull(A4PrinterProtocol.failure(bytes(0xFF, 0x00)))
        assertNull(A4PrinterProtocol.failure(bytes(0xFF, 0x10, 0x00, 0x00, 0x00, 0x00)))
        assertNull(A4PrinterProtocol.failure(bytes(0xFB, 0x02)))
        // A credit for three packets; the packet size the printer announces is none.
        assertEquals(3, A4PrinterProtocol.credit(bytes(0x01, 0x03)))
        assertEquals(0, A4PrinterProtocol.credit(bytes(0x02, 0xB9, 0x00)))
        assertTrue(A4PrinterProtocol.isModelAnswer("FICHERO_6181".toByteArray()))
        assertFalse(A4PrinterProtocol.isModelAnswer("D11s".toByteArray()))
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
