package com.dynamictransport.dynamicone.core.mdm

import android.content.Context
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.print.DocumentPrinter
import com.dynamictransport.dynamicone.core.print.PrintFailure
import com.dynamictransport.dynamicone.core.print.PrintOutcome
import com.dynamictransport.dynamicone.domain.model.DeviceCommand
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** The payload of `print.document` (docs/29 §23.1). */
data class PrintDocumentRequest(
    /** The file the office uploaded; a part of the download path. */
    val documentId: String,
    val sizeBytes: Long,
    /** 64 hex digits, lower case. */
    val sha256: String,
    val copies: Int,
) {
    companion object {
        /** The server takes no larger file for printing. */
        const val MAX_SIZE_BYTES = 20L * 1024 * 1024
        const val MAX_COPIES = 5
        private val DOCUMENT_ID = Regex("[0-9a-fA-F]{8}-?([0-9a-fA-F]{4}-?){3}[0-9a-fA-F]{12}")
        private val SHA_256 = Regex("[0-9a-fA-F]{64}")

        /** Null for a missing or malformed payload. */
        fun from(payload: Map<String, String>): PrintDocumentRequest? {
            val documentId = payload["documentId"]?.trim()?.takeIf { DOCUMENT_ID.matches(it) } ?: return null
            val sizeBytes = payload["sizeBytes"]?.toLongOrNull()?.takeIf { it in 1..MAX_SIZE_BYTES } ?: return null
            val sha256 = payload["sha256"]?.trim()?.takeIf { SHA_256.matches(it) } ?: return null
            // A number arrives as text; "2.0" is what some serializers make of 2.
            val copies = when (val text = payload["copies"]?.trim()) {
                null, "" -> 1
                else -> text.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && it >= 1 && it <= MAX_COPIES }?.toInt() ?: return null
            }
            return PrintDocumentRequest(documentId, sizeBytes, sha256.lowercase(), copies)
        }
    }
}

/** Where a document waits between the download and the printer. */
interface PrintSpool {
    /** A folder in the app's cache directory. */
    val directory: File
    val freeBytes: Long
}

@Singleton
class AndroidPrintSpool @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val installer: AppPackageInstaller,
) : PrintSpool {
    override val directory: File get() = File(context.cacheDir, "print")

    /** Measured the way a download for the installer is: the same cache holds both. */
    override val freeBytes: Long get() = installer.freeBytes
}

/** The printing side of the office's commands (docs/29 §23). */
interface PrintCommands {
    suspend fun document(command: DeviceCommand): DeviceCommandResult

    suspend fun testPage(): DeviceCommandResult

    /** A build that cannot print. */
    object Unavailable : PrintCommands {
        override suspend fun document(command: DeviceCommand) = DeviceCommandResult.unsupported(PrintFailure.NO_BLUETOOTH.detail)

        override suspend fun testPage() = DeviceCommandResult.unsupported(PrintFailure.NO_BLUETOOTH.detail)
    }
}

/**
 * `print.document` and `print.test` (docs/29 §23): the office's PDF is downloaded, checked and printed on the A4
 * printer beside the device. The driver does nothing. The file is the office's, never the driver's: it is deleted
 * when the command ends, whatever its outcome.
 */
@Singleton
class OfficePrints @Inject constructor(
    private val printer: DocumentPrinter,
    private val gateway: DeviceManagementGateway,
    private val spool: PrintSpool,
    private val logger: AppLogger,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : PrintCommands {

    override suspend fun document(command: DeviceCommand): DeviceCommandResult {
        val request = PrintDocumentRequest.from(command.payload) ?: return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_INVALID_PAYLOAD)
        val file = File(spool.directory, FILE_NAME)
        return try {
            withContext(io) { download(request, file) } ?: answer(printer.print(file, request.copies))
        } finally {
            withContext(io) { file.delete() }
        }
    }

    override suspend fun testPage(): DeviceCommandResult = answer(printer.printTestPage())

    /** @return null when [file] is the announced document, or why it is not there. */
    private suspend fun download(request: PrintDocumentRequest, file: File): DeviceCommandResult? {
        // A file a killed process left behind is not this command's.
        file.delete()
        if (spool.freeBytes < request.sizeBytes + AppUpdater.SPACE_RESERVE_BYTES) return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_NO_SPACE)
        try {
            spool.directory.mkdirs()
            // One byte more than announced is enough to see that the file is not the announced one.
            gateway.downloadPrintDocument(request.documentId, file, maxBytes = request.sizeBytes + 1)
        } catch (e: RemoteException) {
            logger.warn("print download", e)
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
        } catch (e: IOException) {
            logger.warn("print download", e)
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_DOWNLOAD_FAILED)
        }
        if (file.length() != request.sizeBytes || sha256Hex(file) != request.sha256) {
            return DeviceCommandResult.failed(DeviceCommandExecutor.DETAIL_CHECKSUM_MISMATCH)
        }
        return null
    }

    private fun answer(outcome: PrintOutcome): DeviceCommandResult = when (outcome) {
        is PrintOutcome.Printed -> DeviceCommandResult.succeeded("$DETAIL_PRINTED:${outcome.sheets}")
        is PrintOutcome.Failed -> {
            // The office must know how much paper is already out before it sends the document again.
            val detail = if (outcome.sheets > 0) "${outcome.failure.detail}:${outcome.sheets}" else outcome.failure.detail
            if (outcome.failure == PrintFailure.NO_BLUETOOTH) DeviceCommandResult.unsupported(detail) else DeviceCommandResult.failed(detail)
        }
    }

    companion object {
        const val FILE_NAME = "document.pdf"

        /** Followed by `:` and the number of sheets. */
        const val DETAIL_PRINTED = "printed"
    }
}
