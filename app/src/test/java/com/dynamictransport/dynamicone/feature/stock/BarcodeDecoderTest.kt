package com.dynamictransport.dynamicone.feature.stock

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The formats workshop parts carry are read from a grey frame, in either orientation, without any service. */
class BarcodeDecoderTest {

    private class Frame(val luma: ByteArray, val width: Int, val height: Int)

    /** Draws the code black on white in the middle of a light grey frame, as a camera would see a label. */
    private fun frame(text: String, format: BarcodeFormat, codeWidth: Int, codeHeight: Int): Frame {
        val matrix = MultiFormatWriter().encode(text, format, codeWidth, codeHeight)
        val margin = 40
        val width = matrix.width + 2 * margin
        val height = matrix.height + 2 * margin
        val luma = ByteArray(width * height) { 0xE0.toByte() }
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                luma[(y + margin) * width + x + margin] = if (matrix[x, y]) 0x10 else 0xF0.toByte()
            }
        }
        return Frame(luma, width, height)
    }

    /** The same frame as a phone held upright delivers it: turned by a quarter. */
    private fun Frame.turned(): Frame {
        val turned = ByteArray(luma.size)
        for (y in 0 until height) for (x in 0 until width) turned[(width - 1 - x) * height + y] = luma[y * width + x]
        return Frame(turned, height, width)
    }

    private val decoder = BarcodeDecoder()

    private fun read(frame: Frame) = decoder.decode(frame.luma, frame.width, frame.height)

    @Test
    fun `reads EAN-13, EAN-8, Code 128, Code 39 and QR`() {
        assertEquals("5901234123457", read(frame("5901234123457", BarcodeFormat.EAN_13, 380, 120)))
        assertEquals("96385074", read(frame("96385074", BarcodeFormat.EAN_8, 268, 120)))
        assertEquals("DYNA-P-0001", read(frame("DYNA-P-0001", BarcodeFormat.CODE_128, 400, 120)))
        assertEquals("P0001", read(frame("P0001", BarcodeFormat.CODE_39, 400, 120)))
        assertEquals("https://dynamicone.example/part/1", read(frame("https://dynamicone.example/part/1", BarcodeFormat.QR_CODE, 240, 240)))
    }

    @Test
    fun `reads a linear code lying along the short side of the frame`() {
        assertEquals("5901234123457", read(frame("5901234123457", BarcodeFormat.EAN_13, 380, 120).turned()))
        assertEquals("DYNA-P-0001", read(frame("DYNA-P-0001", BarcodeFormat.CODE_128, 400, 120).turned()))
    }

    @Test
    fun `a frame without a code and a broken frame give nothing`() {
        assertNull(decoder.decode(ByteArray(320 * 240) { 0x80.toByte() }, 320, 240))
        assertNull(decoder.decode(ByteArray(10), 320, 240))
        assertNull(decoder.decode(ByteArray(0), 0, 0))
        // The decoder is reused frame after frame.
        assertEquals("96385074", read(frame("96385074", BarcodeFormat.EAN_8, 268, 120)))
    }
}
