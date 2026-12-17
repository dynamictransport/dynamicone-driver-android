package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.domain.model.NewStockPart
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockLevel
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.model.StockUnit
import com.dynamictransport.dynamicone.testing.RealApiHarness
import com.dynamictransport.dynamicone.testing.RoutingDispatcher.Companion.MOBILE_API
import com.dynamictransport.dynamicone.testing.StockJson
import com.dynamictransport.dynamicone.testing.TEST_JSON
import com.dynamictransport.dynamicone.testing.drainRequests
import com.dynamictransport.dynamicone.testing.jsonResponse
import com.dynamictransport.dynamicone.testing.problemResponse
import com.dynamictransport.dynamicone.testing.route
import com.dynamictransport.dynamicone.testing.stockTrailer
import com.dynamictransport.dynamicone.testing.stockVehicle
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.math.BigDecimal
import java.time.Instant

/** Workshop stock against the docs/34 contract with the production HTTP stack and a MockWebServer. */
class RealWorkshopStockRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var h: RealApiHarness
    private lateinit var repository: RealWorkshopStockRepository

    private val stock = "$MOBILE_API/workshop/stock"

    @Before
    fun setUp() {
        h = RealApiHarness(folder, mobileAccount = true)
        h.signInOffice()
        repository = RealWorkshopStockRepository(h.mobileApi, h.tracker)
    }

    @After
    fun tearDown() = h.close()

    /** The request reaches the server but no answer comes back: the outcome is unknown to the phone. */
    private fun offline() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    private fun RecordedRequest.json(): JsonObject = TEST_JSON.parseToJsonElement(body.readUtf8()).jsonObject

    private fun <T> StockResult<T>.value(): T = (this as StockResult.Success<T>).value

    private fun StockResult<*>.failure(): StockFailure = (this as StockResult.Failure).failure

    @Test
    fun `search sends the text and maps parts, the exact match and the stock level`() = runBlocking {
        h.routes.on("GET", "$stock/parts") {
            jsonResponse(
                StockJson.parts(
                    StockJson.part("part-1", stock = "12", minimumStock = "5"),
                    StockJson.part("part-2", name = "Brake pad", barcode = null, unit = "set", stock = "2.5", minimumStock = "4"),
                    StockJson.part("part-3", name = "Coolant", unit = "l", stock = "0"),
                    """{"id":"","name":"broken"}""",
                    exact = StockJson.part("part-1", stock = "12", minimumStock = "5"),
                    total = 73,
                ),
            )
        }

        val list = repository.searchParts(" 5901234123457 ").value()

        val request = h.server.drainRequests().single()
        assertEquals("GET $stock/parts", request.route)
        assertEquals("5901234123457", request.requestUrl!!.queryParameter("q"))
        // `low` is only sent when asked for.
        assertNull(request.requestUrl!!.queryParameter("low"))
        assertEquals(listOf("part-1", "part-2", "part-3"), list.items.map { it.id })
        assertEquals("part-1", list.exact!!.id)
        assertEquals(73, list.total)
        assertEquals(listOf(StockLevel.OK, StockLevel.LOW, StockLevel.NONE), list.items.map { it.level })
        assertEquals(BigDecimal("2.5"), list.items[1].stock)
        assertEquals(BigDecimal("12"), list.items[0].stock)
        assertEquals("set", list.items[1].unit)
    }

    @Test
    fun `a blank search sends no text and low only asks for low parts`() = runBlocking {
        h.routes.on("GET", "$stock/parts") { jsonResponse(StockJson.parts()) }

        assertTrue(repository.searchParts("  ", lowOnly = true).value().items.isEmpty())

        val url = h.server.drainRequests().single().requestUrl!!
        assertNull(url.queryParameter("q"))
        assertEquals("true", url.queryParameter("low"))
    }

    @Test
    fun `targets map vehicles with their driver and trailers without one`() = runBlocking {
        h.routes.on("GET", "$stock/targets") {
            jsonResponse(
                "[" + listOf(
                    StockJson.target("Vehicle", "veh-1", "Dyna042", "WGM 12345", driverName = "Test Driver"),
                    StockJson.target("Vehicle", "veh-2", null, "WGM 55555"),
                    StockJson.target("Trailer", "trl-1", "DynaT07", "WGM 9988P", driverName = "ignored"),
                    StockJson.target("Spaceship", "x-1", null, "X"),
                ).joinToString(",") + "]",
            )
        }

        val targets = repository.targets("wgm").value()

        assertEquals("wgm", h.server.drainRequests().single().requestUrl!!.queryParameter("q"))
        assertEquals(listOf(StockTargetKind.VEHICLE, StockTargetKind.VEHICLE, StockTargetKind.TRAILER), targets.map { it.kind })
        assertEquals("Test Driver", targets[0].driverName)
        assertNull(targets[1].driverName)
        assertNull(targets[1].dynaCode)
        // A trailer has no driver, whatever the answer says.
        assertNull(targets[2].driverName)
    }

    @Test
    fun `movements of a part map the direction, the target and what can be undone`() = runBlocking {
        h.routes.on("GET", "$stock/movements") {
            jsonResponse(
                "[" + listOf(
                    StockJson.movement("mov-2", isReceipt = false, quantity = "2", targetKind = "Vehicle", targetDynaCode = "Dyna042", targetPlate = "WGM 12345", driverName = "Test Driver", canUndo = true),
                    StockJson.movement("mov-1", isReceipt = true, quantity = "10.5"),
                ).joinToString(",") + "]",
            )
        }

        val movements = repository.movements("part-1").value()

        assertEquals("part-1", h.server.drainRequests().single().requestUrl!!.queryParameter("partId"))
        assertEquals(listOf("mov-2", "mov-1"), movements.map { it.id })
        assertFalse(movements[0].isReceipt)
        assertEquals(StockTargetKind.VEHICLE, movements[0].targetKind)
        assertEquals("Dyna042", movements[0].targetDynaCode)
        assertTrue(movements[0].canUndo)
        assertTrue(movements[1].isReceipt)
        assertEquals(BigDecimal("10.5"), movements[1].quantity)
        assertNull(movements[1].targetKind)
        assertEquals(Instant.parse("2026-12-17T08:30:00Z"), movements[1].occurredAt)
    }

    @Test
    fun `receipt sends the part, the quantity and the request id and returns the new stock`() = runBlocking {
        h.routes.on("POST", "$stock/receipts") { jsonResponse(StockJson.saved(StockJson.part(stock = "17.5")), code = 201) }

        val saved = repository.receive("part-1", BigDecimal("5.5"), "  from supplier ", "req-1").value()

        val body = h.server.drainRequests().single().json()
        assertEquals("part-1", body["partId"]!!.jsonPrimitive.content)
        assertEquals(5.5, body["quantity"]!!.jsonPrimitive.double, 0.0)
        assertEquals("from supplier", body["note"]!!.jsonPrimitive.content)
        assertEquals("req-1", body["clientRequestId"]!!.jsonPrimitive.content)
        assertEquals(BigDecimal("17.5"), saved.part.stock)
        assertEquals("mov-1", saved.movementId)
    }

    @Test
    fun `issue to a vehicle, a trailer and the workshop sends the target the contract asks for`() = runBlocking {
        h.routes.on("POST", "$stock/issues") { jsonResponse(StockJson.saved(StockJson.part(stock = "10")), code = 201) }

        repository.issue("part-1", BigDecimal("2"), StockDestination.Unit(stockVehicle()), null, "req-1").value()
        repository.issue("part-1", BigDecimal("1"), StockDestination.Unit(stockTrailer()), null, "req-2").value()
        repository.issue("part-1", BigDecimal("1"), StockDestination.Workshop, " ", "req-3").value()

        val bodies = h.server.drainRequests().map { it.json() }
        assertEquals(listOf("Vehicle", "Trailer", "Workshop"), bodies.map { it["targetKind"]!!.jsonPrimitive.content })
        assertEquals("veh-1", bodies[0]["targetId"]!!.jsonPrimitive.content)
        assertEquals("trl-1", bodies[1]["targetId"]!!.jsonPrimitive.content)
        // Workshop use carries no target id and a blank note is not sent.
        assertFalse(bodies[2].containsKey("targetId"))
        assertFalse(bodies[2].containsKey("note"))
        assertEquals(listOf("req-1", "req-2", "req-3"), bodies.map { it["clientRequestId"]!!.jsonPrimitive.content })
    }

    @Test
    fun `offline issue is reported as not saved and the retry carries the same request id`() = runBlocking {
        h.routes.on("POST", "$stock/issues") { offline() }

        val first = repository.issue("part-1", BigDecimal("2"), StockDestination.Workshop, null, "req-7")

        // Never a success, and nothing is kept on the phone to send later.
        assertEquals(StockFailure.Offline, first.failure())
        h.server.drainRequests()

        // The connection is back: the caller sends the same request again; the server answers with the first result.
        h.routes.on("POST", "$stock/issues") { jsonResponse(StockJson.saved(StockJson.part(stock = "10"), movementId = "mov-9"), code = 201) }
        val second = repository.issue("part-1", BigDecimal("2"), StockDestination.Workshop, null, "req-7").value()

        val sent = h.server.drainRequests().single().json()
        assertEquals("req-7", sent["clientRequestId"]!!.jsonPrimitive.content)
        assertEquals("mov-9", second.movementId)
        assertEquals(BigDecimal("10"), second.part.stock)
    }

    @Test
    fun `not enough stock carries what is available and the part`() = runBlocking {
        h.routes.on("POST", "$stock/issues") {
            StockJson.problem(409, "not_enough_stock", ""","available":3.5,"part":${StockJson.part(stock = "3.5")}""")
        }

        val failure = repository.issue("part-1", BigDecimal("5"), StockDestination.Workshop, null, "req-1").failure()

        failure as StockFailure.NotEnoughStock
        assertEquals(BigDecimal("3.5"), failure.available)
        assertEquals("part-1", failure.part!!.id)
        assertEquals(BigDecimal("3.5"), failure.part!!.stock)
    }

    @Test
    fun `not enough stock without extensions is still understood`() = runBlocking {
        h.routes.on("POST", "$stock/issues") { problemResponse(409, "not_enough_stock") }

        val failure = repository.issue("part-1", BigDecimal("5"), StockDestination.Workshop, null, "req-1").failure()

        assertEquals(StockFailure.NotEnoughStock(null, null), failure)
    }

    @Test
    fun `losing the module is access required on every call, but an undo refusal is not`() = runBlocking {
        h.routes.on("GET", "$stock/parts") { problemResponse(403, "workshop_stock_access_required") }
        h.routes.on("POST", "$stock/receipts") { problemResponse(403, "workshop_stock_access_required") }
        h.routes.on("POST", "$stock/movements/mov-1/undo") { problemResponse(403, "undo_not_allowed") }

        assertEquals(StockFailure.AccessRequired, repository.searchParts("").failure())
        assertEquals(StockFailure.AccessRequired, repository.receive("part-1", BigDecimal.ONE, null, "req-1").failure())
        assertEquals(StockFailure.UndoNotAllowed, repository.undo("mov-1").failure())
    }

    @Test
    fun `new part sends name, barcode, unit and quantity and a used barcode names its part`() = runBlocking {
        h.routes.on("POST", "$stock/parts") { jsonResponse(StockJson.saved(StockJson.part("part-9", name = "Wiper blade", stock = "4"), movementId = null), code = 201) }

        val saved = repository.createPart(NewStockPart(" Wiper blade ", "4006381333931", StockUnit.SET, BigDecimal("4"))).value()

        val body = h.server.drainRequests().single().json()
        assertEquals("Wiper blade", body["name"]!!.jsonPrimitive.content)
        assertEquals("4006381333931", body["barcode"]!!.jsonPrimitive.content)
        assertEquals("set", body["unit"]!!.jsonPrimitive.content)
        assertEquals(4.0, body["initialQuantity"]!!.jsonPrimitive.double, 0.0)
        assertEquals("part-9", saved.part.id)
        assertNull(saved.movementId)

        h.routes.on("POST", "$stock/parts") { StockJson.problem(409, "barcode_in_use", ""","part":${StockJson.part("part-1")}""") }
        val failure = repository.createPart(NewStockPart("Other", "5901234123457", StockUnit.PIECES, BigDecimal.ZERO)).failure()
        assertEquals("part-1", (failure as StockFailure.BarcodeInUse).part!!.id)
    }

    @Test
    fun `undo posts to the movement and problem codes become their failures`() = runBlocking {
        h.routes.on("POST", "$stock/movements/mov-1/undo") { jsonResponse(StockJson.saved(StockJson.part(stock = "12"), movementId = "mov-2")) }
        assertEquals(BigDecimal("12"), repository.undo("mov-1").value().part.stock)
        assertEquals("POST $stock/movements/mov-1/undo", h.server.drainRequests().single().route)

        h.routes.on("POST", "$stock/movements/mov-1/undo") { problemResponse(404, "movement_not_found") }
        assertEquals(StockFailure.MovementNotFound, repository.undo("mov-1").failure())

        h.routes.on("GET", "$stock/parts/part-1") { problemResponse(404, "part_not_found") }
        assertEquals(StockFailure.PartNotFound, repository.part("part-1").failure())

        h.routes.on("POST", "$stock/issues") { problemResponse(422, "quantity_invalid") }
        assertEquals(StockFailure.QuantityInvalid, repository.issue("part-1", BigDecimal.ONE, StockDestination.Workshop, null, "r").failure())
        h.routes.on("POST", "$stock/issues") { problemResponse(422, "target_required") }
        assertEquals(StockFailure.TargetRequired, repository.issue("part-1", BigDecimal.ONE, StockDestination.Workshop, null, "r").failure())
        h.routes.on("POST", "$stock/issues") { problemResponse(404, "target_not_found") }
        assertEquals(StockFailure.TargetNotFound, repository.issue("part-1", BigDecimal.ONE, StockDestination.Unit(stockVehicle()), null, "r").failure())
        h.routes.on("POST", "$stock/issues") { MockResponse().setResponseCode(503) }
        assertEquals(StockFailure.ServiceUnavailable, repository.issue("part-1", BigDecimal.ONE, StockDestination.Workshop, null, "r").failure())
    }

    @Test
    fun `a server without the stock endpoints is not supported, and a confirmation without a part is not a success`() = runBlocking {
        h.routes.on("GET", "$stock/parts") { MockResponse().setResponseCode(404) }
        assertEquals(StockFailure.NotSupported, repository.searchParts("").failure())

        h.routes.on("POST", "$stock/receipts") { jsonResponse("""{"part":null,"movementId":"mov-1"}""", code = 201) }
        assertEquals(StockFailure.Failed, repository.receive("part-1", BigDecimal.ONE, null, "req-1").failure())
    }
}
