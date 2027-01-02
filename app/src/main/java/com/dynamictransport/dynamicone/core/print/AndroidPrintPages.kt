package com.dynamictransport.dynamicone.core.print

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.math.roundToInt

private fun Bitmap.toPageRaster(): PageRaster {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return PageDots.from(pixels, width, height)
}

/** A PDF's pages for the printer, drawn by the platform's own renderer: nothing leaves the app. */
class AndroidPrintableDocumentOpener @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : PrintableDocumentOpener {

    override suspend fun open(file: File): PrintablePages? = withContext(io) {
        val descriptor = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: IOException) {
            return@withContext null
        }
        try {
            PdfPrintPages(PdfRenderer(descriptor), descriptor, io)
        } catch (_: IOException) {
            descriptor.close()
            null
        } catch (_: SecurityException) {
            // Password protected.
            descriptor.close()
            null
        }
    }
}

private class PdfPrintPages(
    private val renderer: PdfRenderer,
    private val descriptor: ParcelFileDescriptor,
    private val io: CoroutineDispatcher,
) : PrintablePages {

    override val pageCount: Int = renderer.pageCount

    /**
     * The page fills the width of the print head. A page that is wider than high is turned a quarter, so a
     * landscape page is as large on the paper as a portrait one.
     */
    override suspend fun page(index: Int): PageRaster? = withContext(io) {
        if (index !in 0 until pageCount) return@withContext null
        val page = try {
            renderer.openPage(index)
        } catch (_: RuntimeException) {
            // A damaged page.
            return@withContext null
        }
        try {
            val turned = page.width > page.height
            val across = (if (turned) page.height else page.width).coerceAtLeast(1)
            val along = if (turned) page.width else page.height
            val scale = A4PrinterProtocol.HEAD_DOTS / across.toFloat()
            val rows = (along * scale).roundToInt().coerceIn(1, A4PrinterProtocol.MAX_ROWS)
            val bitmap = createBitmap(A4PrinterProtocol.HEAD_DOTS, rows)
            try {
                // Pages are transparent where nothing is printed.
                bitmap.eraseColor(Color.WHITE)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    if (turned) {
                        postRotate(QUARTER_TURN)
                        postTranslate(A4PrinterProtocol.HEAD_DOTS.toFloat(), 0f)
                    }
                }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                bitmap.toPageRaster()
            } finally {
                bitmap.recycle()
            }
        } finally {
            page.close()
        }
    }

    override fun close() {
        renderer.close()
        descriptor.close()
    }

    private companion object {
        const val QUARTER_TURN = 90f
    }
}

/**
 * The page that tells how the printer prints (docs/29 §23.5): a frame on the outermost dots, a ruler in
 * centimetres, the shades of grey, and a mark in the top left corner that shows a mirrored or upside-down page at
 * a glance. No sentence is on it, so it reads the same in every language.
 */
class AndroidTestPageSource @Inject constructor(
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : TestPageSource {

    override suspend fun page(): PageRaster = withContext(io) {
        val width = A4PrinterProtocol.HEAD_DOTS
        val bitmap = createBitmap(width, ROWS)
        try {
            bitmap.eraseColor(Color.WHITE)
            draw(Canvas(bitmap), width.toFloat(), ROWS.toFloat())
            bitmap.toPageRaster()
        } finally {
            bitmap.recycle()
        }
    }

    private fun draw(canvas: Canvas, width: Float, height: Float) {
        val line = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = FRAME_DOTS
        }
        val fill = Paint().apply { color = Color.BLACK }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
            textSize = TITLE_DOTS
        }
        canvas.drawRect(FRAME_DOTS / 2, FRAME_DOTS / 2, width - FRAME_DOTS / 2, height - FRAME_DOTS / 2, line)
        // Top left: a filled corner. Anywhere else on the paper, the page came out mirrored or turned.
        canvas.drawRect(0f, 0f, CORNER_DOTS, CORNER_DOTS, fill)
        canvas.drawText("DynamicONE", MARGIN_DOTS, 300f, text)
        text.textSize = LINE_DOTS
        text.typeface = Typeface.DEFAULT
        canvas.drawText("${A4PrinterProtocol.MODEL_NAME}  ${A4PrinterProtocol.HEAD_DOTS} × $ROWS", MARGIN_DOTS, 400f, text)
        canvas.drawText(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), MARGIN_DOTS, 480f, text)
        canvas.drawText("ABCÇDEFGĞHIİJKLMNOÖPRSŞTUÜVYZ 0123456789", MARGIN_DOTS, 560f, text)
        text.textSize = SMALL_DOTS
        canvas.drawText("abcçdefgğhıijklmnoöprsştuüvyz — Zażółć gęślą jaźń — Съешь ещё этих булок", MARGIN_DOTS, 620f, text)
        // A ruler across and one down, a tick every millimetre, a number every centimetre.
        var millimetre = 0
        while (millimetre * DOTS_PER_MM < width) {
            val x = millimetre * DOTS_PER_MM
            val long = millimetre % 10 == 0
            canvas.drawRect(x, 700f, x + 2, if (long) 760f else 730f, fill)
            if (long) canvas.drawText((millimetre / 10).toString(), x + 6, 800f, text)
            millimetre++
        }
        millimetre = 0
        while (millimetre * DOTS_PER_MM < height) {
            val y = millimetre * DOTS_PER_MM
            val long = millimetre % 10 == 0
            canvas.drawRect(width - if (long) 80f else 50f, y, width - 20f, y + 2, fill)
            if (long && millimetre > 0) canvas.drawText((millimetre / 10).toString(), width - 130f, y + 12, text)
            millimetre++
        }
        // Sixteen shades from black to white.
        val step = (width - 2 * MARGIN_DOTS - 200f) / SHADES
        repeat(SHADES) { shade ->
            val grey = shade * 255 / (SHADES - 1)
            fill.color = Color.rgb(grey, grey, grey)
            canvas.drawRect(MARGIN_DOTS + shade * step, 900f, MARGIN_DOTS + (shade + 1) * step, 1100f, fill)
        }
        fill.color = Color.BLACK
        // Lines one to four dots thick, then a diagonal: a worn or dirty print head shows here.
        repeat(4) { canvas.drawRect(MARGIN_DOTS, 1200f + it * 40, width - 300f, 1201f + it * 40 + it, fill) }
        line.strokeWidth = 2f
        canvas.drawLine(MARGIN_DOTS, 1400f, width - 300f, height - 200f, line)
        // A solid block: the heaviest thing a page can ask of the battery.
        canvas.drawRect(MARGIN_DOTS, height - 500f, MARGIN_DOTS + 400f, height - 200f, fill)
    }

    private companion object {
        /** 8 dots a millimetre. */
        const val DOTS_PER_MM = 8f

        /** A4: 297 mm. */
        const val ROWS = 2376
        const val FRAME_DOTS = 4f
        const val CORNER_DOTS = 120f
        const val MARGIN_DOTS = 160f
        const val TITLE_DOTS = 120f
        const val LINE_DOTS = 56f
        const val SMALL_DOTS = 36f
        const val SHADES = 16
    }
}
