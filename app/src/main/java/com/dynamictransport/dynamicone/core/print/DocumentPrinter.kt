package com.dynamictransport.dynamicone.core.print

import com.dynamictransport.dynamicone.core.common.AppLogger
import kotlinx.coroutines.sync.Mutex
import java.io.Closeable
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Why nothing, or not everything, was printed; [detail] is the text the office's server gets (docs/29 §23.3). */
enum class PrintFailure(val detail: String) {
    /** The device has no Bluetooth that reaches the printer. */
    NO_BLUETOOTH("no_bluetooth"),
    BLUETOOTH_OFF("bluetooth_off"),

    /** The app may not use Bluetooth and cannot give itself the permission. */
    BLUETOOTH_PERMISSION("bluetooth_permission"),

    /** No printer of the known model is paired, connected or heard nearby. */
    PRINTER_NOT_FOUND("printer_not_found"),
    PRINTER_CONNECT_FAILED("printer_connect_failed"),

    /** Something with the printer's name answers, but not the way the model does. */
    PRINTER_UNKNOWN("printer_unknown"),

    /** The printer did not say it took the page: switched off meanwhile, or stuck until it is switched off and on. */
    PRINTER_NO_ANSWER("printer_no_answer"),
    PRINTER_ERROR("printer_error"),
    PRINTER_LINK_LOST("printer_link_lost"),

    /** Another print is running on this device. */
    BUSY("busy"),

    /** The file is not a PDF this device can draw (damaged, password protected). */
    NOT_A_PDF("not_a_pdf"),
    TOO_MANY_PAGES("too_many_pages"),
}

class PrinterException(val failure: PrintFailure, message: String? = null) : Exception(message ?: failure.detail)

/** The way to the printer; the Bluetooth of a phone in the app, a list of bytes in a test. */
fun interface PrinterLink {
    /** @throws PrinterException when the printer cannot be reached. */
    suspend fun open(): PrinterSession
}

interface PrinterSession : Closeable {
    /** @throws PrinterException when the link is lost. */
    suspend fun write(bytes: ByteArray)

    /** The next thing the printer said, or null when it said nothing for [timeoutMillis] or the link is gone. */
    suspend fun receive(timeoutMillis: Long): ByteArray?
}

/** One conversation with the printer in the order the maker's app keeps (docs/29 §23.4). */
class A4PrinterJob(private val session: PrinterSession) {

    /** The printer is asked who it is: a job is never sent to something that only carries the name. */
    suspend fun greet() {
        session.write(A4PrinterProtocol.ASK_MODEL)
        val deadline = System.nanoTime() + GREETING_TIMEOUT_MILLIS * NANOS_PER_MILLI
        while (true) {
            val left = (deadline - System.nanoTime()) / NANOS_PER_MILLI
            val answer = (if (left > 0) session.receive(left) else null) ?: throw PrinterException(PrintFailure.PRINTER_UNKNOWN)
            if (A4PrinterProtocol.isModelAnswer(answer)) return
        }
    }

    /** One page, fed out of the printer. Returns when the printer said it took the page. */
    suspend fun print(page: PageRaster, framing: PageFraming) {
        // What the printer said before this page is not an answer to it.
        while (session.receive(0) != null) Unit
        session.write(A4PrinterProtocol.PAPER_ROLL)
        session.write(A4PrinterProtocol.WAKE_UP)
        session.write(A4PrinterProtocol.ENABLE)
        session.write(A4PrinterProtocol.pageFrame(page, framing))
        session.write(A4PrinterProtocol.POSITION)
        session.write(A4PrinterProtocol.ADJUST_POSITION)
        session.write(A4PrinterProtocol.FEED_OUT)
        session.write(A4PrinterProtocol.STOP)
        val deadline = System.nanoTime() + PAGE_TIMEOUT_MILLIS * NANOS_PER_MILLI
        while (true) {
            val left = (deadline - System.nanoTime()) / NANOS_PER_MILLI
            val message = (if (left > 0) session.receive(left) else null) ?: throw PrinterException(PrintFailure.PRINTER_NO_ANSWER)
            if (A4PrinterProtocol.isAck(message)) return
            if (A4PrinterProtocol.isError(message)) throw PrinterException(PrintFailure.PRINTER_ERROR, message.joinToString(" ") { "%02X".format(it) })
        }
    }

    companion object {
        const val GREETING_TIMEOUT_MILLIS = 5_000L

        /** The answer to a full page comes when the page is through the printer. */
        const val PAGE_TIMEOUT_MILLIS = 120_000L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** The pages of a document as the print head takes them. */
interface PrintablePages : Closeable {
    val pageCount: Int

    /** Null when the page cannot be drawn. */
    suspend fun page(index: Int): PageRaster?
}

fun interface PrintableDocumentOpener {
    /** Null when [file] is not a document this device can draw. */
    suspend fun open(file: File): PrintablePages?
}

fun interface TestPageSource {
    /** A page that shows the edges of the paper, a ruler and every shade of grey. */
    suspend fun page(): PageRaster
}

sealed interface PrintOutcome {
    data class Printed(val sheets: Int) : PrintOutcome

    /** [sheets] left the printer before it went wrong. */
    data class Failed(val failure: PrintFailure, val sheets: Int = 0) : PrintOutcome
}

/**
 * Prints on the A4 printer beside the device (docs/29 §23). One print at a time. The printer does not tell whether
 * it has paper: "printed" means it took every page, not that somebody holds the paper.
 */
@Singleton
class DocumentPrinter @Inject constructor(
    private val link: PrinterLink,
    private val documents: PrintableDocumentOpener,
    private val testPage: TestPageSource,
    private val logger: AppLogger,
) {
    private val busy = Mutex()

    /** Every page of the PDF [file], [copies] times, a whole copy after the other. */
    suspend fun print(file: File, copies: Int = 1, framing: PageFraming = PageFraming.COMPRESSED): PrintOutcome = exclusively {
        val pages = documents.open(file) ?: return@exclusively PrintOutcome.Failed(PrintFailure.NOT_A_PDF)
        pages.use {
            if (pages.pageCount < 1) return@exclusively PrintOutcome.Failed(PrintFailure.NOT_A_PDF)
            if (pages.pageCount.toLong() * copies > MAX_SHEETS) return@exclusively PrintOutcome.Failed(PrintFailure.TOO_MANY_PAGES)
            send(pages.pageCount * copies, framing) { sheet -> pages.page(sheet % pages.pageCount) }
        }
    }

    suspend fun printTestPage(framing: PageFraming = PageFraming.COMPRESSED): PrintOutcome = exclusively {
        send(1, framing) { testPage.page() }
    }

    private suspend fun send(sheets: Int, framing: PageFraming, page: suspend (sheet: Int) -> PageRaster?): PrintOutcome {
        var done = 0
        return try {
            link.open().use { session ->
                val job = A4PrinterJob(session)
                job.greet()
                while (done < sheets) {
                    val raster = page(done) ?: return PrintOutcome.Failed(PrintFailure.NOT_A_PDF, done)
                    job.print(raster, framing)
                    done++
                }
            }
            logger.event("print", mapOf("sheets" to done.toString()))
            PrintOutcome.Printed(done)
        } catch (e: PrinterException) {
            logger.warn("print ${e.failure.detail} after $done sheets", e)
            PrintOutcome.Failed(e.failure, done)
        }
    }

    private suspend fun exclusively(block: suspend () -> PrintOutcome): PrintOutcome {
        if (!busy.tryLock()) return PrintOutcome.Failed(PrintFailure.BUSY)
        return try {
            block()
        } finally {
            busy.unlock()
        }
    }

    companion object {
        /** A print the office sends is a few pages for the driver, not a book: paper and battery are the driver's. */
        const val MAX_SHEETS = 30
    }
}
