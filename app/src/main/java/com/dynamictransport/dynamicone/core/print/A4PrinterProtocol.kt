package com.dynamictransport.dynamicone.core.print

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * One page as the print head takes it: [height] rows of [rowBytes] bytes, one bit a dot, the leftmost dot in the
 * highest bit, a set bit printed black.
 */
class PageRaster(val rowBytes: Int, val height: Int, val data: ByteArray) {
    init {
        require(rowBytes in 1..A4PrinterProtocol.MAX_ROW_BYTES) { "row of $rowBytes bytes" }
        require(height in 1..A4PrinterProtocol.MAX_ROWS) { "$height rows" }
        require(data.size == rowBytes * height) { "${data.size} bytes for $rowBytes x $height" }
    }
}

/** How a page travels to the printer (docs/29 §23.4). */
enum class PageFraming {
    /**
     * `1F 10`: the rows packed with zlib. Not used for a print: on the trial of 2027-01-02 the printer ran paper
     * through without stopping after such a page, twice. It is kept for the trial only.
     */
    COMPRESSED,

    /** `1D 76 30 00`: the rows as they are. The printer is slower than the link, so packing would gain nothing. */
    PLAIN,
}

/**
 * The language of the Fichero A4 thermal printer, model `FICHERO_6181` (docs/29 §23.4). The maker publishes none:
 * the bytes are the ones third parties read out of the maker's app and tried on the printer. Nothing here talks to
 * Bluetooth; [A4PrinterJob] sends what this object builds.
 */
object A4PrinterProtocol {
    /** The print head: 1648 dots, 8 a millimetre. A wider row locks the printer up until it is switched off and on. */
    const val HEAD_DOTS = 1648
    const val MAX_ROW_BYTES = HEAD_DOTS / 8

    /** Twice an A4 page: a longer picture is not a page of a document. */
    const val MAX_ROWS = 4800

    /** The name the model answers with, and the start of the name it advertises (`FICHERO_6181_BLE`). */
    const val MODEL_NAME = "FICHERO_6181"

    /** Continuous paper; the only paper setting that was seen printing. */
    val PAPER_ROLL = bytes(0x10, 0xFF, 0x10, 0x03, 0x01)
    val WAKE_UP = ByteArray(12)

    /** This model's pair. The `F1` pair of its relatives feeds paper without printing a dot. */
    val ENABLE = bytes(0x10, 0xFF, 0xFE, 0x01)
    val STOP = bytes(0x10, 0xFF, 0xFE, 0x45)

    /** 80 dots, 10 mm: the end of the page leaves the printer. */
    val FEED_OUT = bytes(0x1B, 0x4A, 0x50)
    val ASK_MODEL = bytes(0x10, 0xFF, 0x20, 0xF0)

    /** The printer took a page or a stop. */
    const val ACK = 0xAA

    /** The picture goes in packets of this size, one of the printer's credits each. */
    const val PACKET_BYTES = 20

    /** `01 NN`: the printer has room for NN more packets. Zero when [message] is something else. */
    fun credit(message: ByteArray): Int = if (message.size == 2 && message[0].toInt() == 0x01) message[1].toInt() and 0xFF else 0

    fun pageFrame(page: PageRaster, framing: PageFraming): ByteArray = when (framing) {
        PageFraming.COMPRESSED -> {
            val packed = deflate(page.data)
            ByteArrayOutputStream(packed.size + 10).apply {
                write(0x1F)
                write(0x10)
                writeBigEndian16(page.rowBytes)
                writeBigEndian16(page.height)
                writeBigEndian32(packed.size)
                write(packed)
            }.toByteArray()
        }
        PageFraming.PLAIN -> ByteArrayOutputStream(page.data.size + 8).apply {
            write(bytes(0x1D, 0x76, 0x30, 0x00))
            writeLittleEndian16(page.rowBytes)
            writeLittleEndian16(page.height)
            write(page.data)
        }.toByteArray()
    }

    /** True for the answer to [ASK_MODEL] of the model this language belongs to. */
    fun isModelAnswer(answer: ByteArray): Boolean = String(answer, Charsets.US_ASCII).contains(MODEL_NAME)

    fun isAck(message: ByteArray): Boolean = message.size == 1 && message[0].toInt() and 0xFF == ACK

    /**
     * What went wrong, or null when [message] is no error. `FF nn` carries the reason in its bits (`FF 00`: the
     * trouble is over); six bytes that start with `FF 10` and carry anything are the printer throwing away what
     * it is sent.
     */
    fun failure(message: ByteArray): PrintFailure? {
        if (message.isEmpty() || message[0].toInt() and 0xFF != 0xFF) return null
        return when (message.size) {
            2 -> {
                val reason = message[1].toInt() and 0xFF
                when {
                    reason == 0 -> null
                    reason and LID_OPEN != 0 -> PrintFailure.PRINTER_LID_OPEN
                    reason and NO_PAPER != 0 -> PrintFailure.PRINTER_NO_PAPER
                    else -> PrintFailure.PRINTER_ERROR
                }
            }
            6 -> PrintFailure.PRINTER_ERROR.takeIf { message[1].toInt() == 0x10 && message.drop(2).any { it.toInt() != 0 } }
            else -> null
        }
    }

    private const val LID_OPEN = 0x02
    private const val NO_PAPER = 0x04

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(ZLIB_LEVEL)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(data.size / 8 + 64)
            val buffer = ByteArray(8192)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun ByteArrayOutputStream.writeBigEndian16(value: Int) {
        write(value shr 8 and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLittleEndian16(value: Int) {
        write(value and 0xFF)
        write(value shr 8 and 0xFF)
    }

    private fun ByteArrayOutputStream.writeBigEndian32(value: Int) {
        writeBigEndian16(value ushr 16)
        writeBigEndian16(value and 0xFFFF)
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private const val ZLIB_LEVEL = 6
}

/**
 * Turns a picture into the dots of a page. The printer knows black and white only: grey and colour become a
 * pattern of dots (Floyd–Steinberg), so a logo or a stamp stays readable and black text stays black.
 */
object PageDots {
    /**
     * @param argb the picture's pixels, row after row, [width] a row; an invisible pixel counts as white paper.
     * @param width at most [A4PrinterProtocol.HEAD_DOTS]; the last byte of a row is filled with white.
     */
    fun from(argb: IntArray, width: Int, height: Int): PageRaster {
        require(width in 1..A4PrinterProtocol.HEAD_DOTS && height > 0 && argb.size == width * height)
        val rowBytes = (width + 7) / 8
        val data = ByteArray(rowBytes * height)
        // The error of the row being written and of the one below it.
        var here = IntArray(width + 2)
        var below = IntArray(width + 2)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val wanted = (luminance(argb[y * width + x]) + here[x + 1] / ERROR_SCALE).coerceIn(0, WHITE)
                val black = wanted < WHITE / 2
                if (black) data[y * rowBytes + x / 8] = (data[y * rowBytes + x / 8].toInt() or (0x80 ushr (x % 8))).toByte()
                val error = wanted - if (black) 0 else WHITE
                here[x + 2] += error * 7
                below[x] += error * 3
                below[x + 1] += error * 5
                below[x + 2] += error
            }
            val spent = here
            here = below
            below = spent
            below.fill(0)
        }
        return PageRaster(rowBytes, height, data)
    }

    /** 0 black to 255 white, as the eye weighs the colours, over white paper. */
    private fun luminance(argb: Int): Int {
        val alpha = argb ushr 24
        val red = argb shr 16 and 0xFF
        val green = argb shr 8 and 0xFF
        val blue = argb and 0xFF
        val grey = (red * 299 + green * 587 + blue * 114) / 1000
        return (grey * alpha + WHITE * (WHITE - alpha)) / WHITE
    }

    private const val WHITE = 255
    private const val ERROR_SCALE = 16
}
