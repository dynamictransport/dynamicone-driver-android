package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.core.print.DocumentPrinter
import com.dynamictransport.dynamicone.core.print.FakeDocuments
import com.dynamictransport.dynamicone.core.print.FakePrinter
import com.dynamictransport.dynamicone.core.print.PrintFailure
import com.dynamictransport.dynamicone.core.print.raster
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandStatus
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.testing.FakeDeviceAlerts
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakeRemoteSessionCommands
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import com.dynamictransport.dynamicone.testing.appInstaller
import com.dynamictransport.dynamicone.testing.appUninstaller
import com.dynamictransport.dynamicone.testing.appUpdater
import com.dynamictransport.dynamicone.testing.command
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** docs/29 §23: `print.document` and `print.test` in the contract's order, and that nothing is printed twice. */
class DocumentPrintTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dataStore = InMemoryPreferencesDataStore()
    private val clock = MutableClock()
    private val gateway = FakeDeviceManagementGateway()
    private val policy = FakeDevicePolicyController()
    private val printer = FakePrinter()
    private val documents = FakeDocuments()
    private val pdf = ByteArray(2_000) { (it % 101).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(pdf).joinToString("") { "%02x".format(it) }
    private var free = 10L * 1024 * 1024 * 1024

    private val spool = object : PrintSpool {
        override val directory: File get() = File(folder.root, "print")
        override val freeBytes: Long get() = free
    }

    private fun prints() = OfficePrints(DocumentPrinter(printer, documents, { raster() }, NoOpLogger), gateway, spool, NoOpLogger, Dispatchers.Unconfined)

    /** A new instance is the app after a restart: only the stored ids survive. */
    private fun executor(prints: PrintCommands = prints()): DeviceCommandExecutor {
        val ledger = DeviceCommandLedger(dataStore, clock)
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(dataStore), policy, gateway, clock)
        return DeviceCommandExecutor(
            ledger, DeviceCommandReporter(ledger, gateway), policy, FakeDeviceAlerts(), FakeRemoteSessionCommands(),
            appUpdater(ledger, gateway), appUninstaller(policy), appInstaller(gateway), managed.settings, managed.checkIns, NoOpLogger,
            prints = prints,
        )
    }

    private fun payload(vararg changes: Pair<String, String?>): Map<String, String> {
        val payload = mutableMapOf("documentId" to DOCUMENT_ID, "sizeBytes" to pdf.size.toString(), "sha256" to sha256, "fileName" to "CMR 4711.pdf")
        for ((key, value) in changes) if (value == null) payload.remove(key) else payload[key] = value
        return payload
    }

    private fun result(commandId: String): DeviceCommandResult = gateway.results.last { it.first == commandId }.second

    private suspend fun print(id: String, payload: Map<String, String> = payload()): DeviceCommandResult {
        executor().execute(listOf(command(id, DeviceCommandTypes.PRINT_DOCUMENT, payload)))
        return result(id)
    }

    @Test
    fun `the office's PDF is downloaded, printed and deleted`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf

        assertEquals(DeviceCommandResult.succeeded("printed:2"), print("p-1"))

        assertTrue("print:$DOCUMENT_ID" in gateway.calls)
        assertEquals(2, printer.frames.size)
        assertFalse(File(spool.directory, OfficePrints.FILE_NAME).exists())
    }

    @Test
    fun `copies are printed and a device that is not device owner prints too`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf
        policy.isDeviceOwner = false

        assertEquals(DeviceCommandResult.succeeded("printed:6"), print("p-1", payload("copies" to "3")))
        assertEquals(DeviceCommandResult.succeeded("printed:4"), print("p-2", payload("copies" to "2.0")))
    }

    @Test
    fun `a malformed payload downloads nothing`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf
        val malformed = listOf(
            payload("documentId" to null),
            payload("documentId" to "../secrets"),
            payload("sizeBytes" to "0"),
            payload("sizeBytes" to (PrintDocumentRequest.MAX_SIZE_BYTES + 1).toString()),
            payload("sha256" to "abc"),
            payload("copies" to "0"),
            payload("copies" to "6"),
            payload("copies" to "1.5"),
            payload("copies" to "two"),
        )

        malformed.forEachIndexed { index, payload ->
            assertEquals("$payload", DeviceCommandResult.failed("invalid_payload"), print("p-$index", payload))
        }

        assertTrue(gateway.calls.none { it.startsWith("print:") })
        assertTrue(printer.writes.isEmpty())
    }

    @Test
    fun `a file that is not the announced one is not printed`() = runBlocking {
        assertEquals(DeviceCommandResult.failed("download_failed"), print("p-1"))
        gateway.printDocuments[DOCUMENT_ID] = pdf + 1
        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), print("p-2"))
        gateway.printDocuments[DOCUMENT_ID] = pdf.copyOf().also { it[0] = 99 }
        assertEquals(DeviceCommandResult.failed("checksum_mismatch"), print("p-3"))
        gateway.printDocuments[DOCUMENT_ID] = pdf
        free = 1_000
        assertEquals(DeviceCommandResult.failed("no_space"), print("p-4"))

        assertTrue(printer.writes.isEmpty())
        assertFalse(File(spool.directory, OfficePrints.FILE_NAME).exists())
    }

    @Test
    fun `why the printer did not print is told, with the sheets that are already out`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf

        printer.reachable = PrintFailure.PRINTER_NOT_FOUND
        assertEquals(DeviceCommandResult.failed("printer_not_found"), print("p-1"))
        printer.reachable = PrintFailure.NO_BLUETOOTH
        assertEquals(DeviceCommandResult.unsupported("no_bluetooth"), print("p-2"))
        printer.reachable = null
        printer.afterPage = listOf(byteArrayOf(0xAA.toByte()), null)
        assertEquals(DeviceCommandResult.failed("printer_no_answer:1"), print("p-3"))
        documents.pageCount = null
        assertEquals(DeviceCommandResult.failed("not_a_pdf"), print("p-4"))
    }

    @Test
    fun `the test page needs no download`() = runBlocking {
        executor().execute(listOf(command("t-1", DeviceCommandTypes.PRINT_TEST)))

        assertEquals(DeviceCommandResult.succeeded("printed:1"), result("t-1"))
        assertTrue(gateway.calls.none { it.startsWith("print:") })
    }

    @Test
    fun `a command that comes back is answered again and printed once`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf
        val command = command("p-1", DeviceCommandTypes.PRINT_DOCUMENT, payload())

        executor().execute(listOf(command))
        executor().execute(listOf(command))

        assertEquals(2, printer.frames.size)
        assertEquals(DeviceCommandResult.succeeded("printed:2"), result("p-1"))
    }

    @Test
    fun `a print the system stopped is not started again`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf
        val command = command("p-1", DeviceCommandTypes.PRINT_DOCUMENT, payload())
        val stopped = object : PrintCommands {
            override suspend fun document(command: com.dynamictransport.dynamicone.domain.model.DeviceCommand) = throw CancellationException("stopped")

            override suspend fun testPage() = throw CancellationException("stopped")
        }
        assertThrows(CancellationException::class.java) { runBlocking { executor(stopped).execute(listOf(command)) } }
        assertTrue(gateway.results.none { it.first == "p-1" })

        executor().execute(listOf(command))

        // Paper may be out already: the office decides whether to send the document again.
        assertEquals(DeviceCommandResult(DeviceCommandStatus.FAILED, "interrupted"), result("p-1"))
        assertTrue(printer.writes.isEmpty())
    }

    @Test
    fun `a print does not run in the seconds of a push`() = runBlocking {
        gateway.printDocuments[DOCUMENT_ID] = pdf

        executor().execute(listOf(command("p-1", DeviceCommandTypes.PRINT_DOCUMENT, payload())), quick = true)

        assertTrue(printer.writes.isEmpty())
        assertTrue(gateway.results.none { it.first == "p-1" })
    }

    @Test
    fun `a build without a printer answers unsupported`() = runBlocking {
        executor(PrintCommands.Unavailable).execute(listOf(command("t-1", DeviceCommandTypes.PRINT_TEST)))

        assertEquals(DeviceCommandResult.unsupported("no_bluetooth"), result("t-1"))
    }

    private companion object {
        const val DOCUMENT_ID = "7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f"
    }
}
