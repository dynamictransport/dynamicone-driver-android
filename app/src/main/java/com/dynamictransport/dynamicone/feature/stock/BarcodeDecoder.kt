package com.dynamictransport.dynamicone.feature.stock

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer

/**
 * Reads one barcode from a grey-scale camera frame with ZXing core: on the phone, without Play Services or a
 * connection (docs/34 §6). Not thread-safe: one instance per analyzer thread.
 */
class BarcodeDecoder {

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to FORMATS,
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }

    /**
     * [luma]: one brightness byte per pixel, [width] × [height], rows without padding. A linear code lying along the
     * short side of the frame (a phone held upright) is found in the second pass on the frame turned by 90°.
     * Returns the code's text, or null when the frame shows none.
     */
    fun decode(luma: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || luma.size < width * height) return null
        return read(luma, width, height) ?: read(rotate(luma, width, height), height, width)
    }

    private fun read(luma: ByteArray, width: Int, height: Int): String? = try {
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: ReaderException) {
        null
    } catch (_: IllegalArgumentException) {
        // ZXing rejects frames it cannot sample; the next frame is tried.
        null
    } finally {
        reader.reset()
    }

    private fun rotate(luma: ByteArray, width: Int, height: Int): ByteArray {
        val rotated = ByteArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) rotated[x * height + (height - 1 - y)] = luma[row + x]
        }
        return rotated
    }

    companion object {
        /** What workshop parts carry: retail codes, the two common industrial codes and QR labels. */
        val FORMATS = listOf(
            BarcodeFormat.QR_CODE,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
        )
    }
}
