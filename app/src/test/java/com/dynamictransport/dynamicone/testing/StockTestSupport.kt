package com.dynamictransport.dynamicone.testing

import com.dynamictransport.dynamicone.domain.model.NewStockPart
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockPartList
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockSaved
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import kotlinx.coroutines.CompletableDeferred
import okhttp3.mockwebserver.MockResponse
import java.math.BigDecimal

/** docs/34 §3 response bodies. Identifiers, names and plates are invented samples, not production data. */
object StockJson {
    private fun q(value: String?) = value?.let { "\"$it\"" } ?: "null"

    fun part(
        id: String = "part-1",
        code: String = "P-0001",
        name: String = "Oil filter",
        barcode: String? = "5901234123457",
        unit: String = "pcs",
        stock: String = "12",
        minimumStock: String = "0",
    ) = """{"id":"$id","code":"$code","name":"$name","barcode":${q(barcode)},"unit":"$unit","stock":$stock,"minimumStock":$minimumStock}"""

    fun parts(vararg items: String, exact: String? = null, total: Int = items.size) =
        """{"items":[${items.joinToString(",")}],"exact":${exact ?: "null"},"total":$total}"""

    fun saved(part: String, movementId: String? = "mov-1") = """{"part":$part,"movementId":${q(movementId)}}"""

    fun target(kind: String, id: String, dynaCode: String?, plate: String, driverName: String? = null, description: String? = null) =
        """{"kind":"$kind","id":"$id","dynaCode":${q(dynaCode)},"plate":"$plate","description":${q(description)},"driverName":${q(driverName)}}"""

    fun movement(
        id: String,
        isReceipt: Boolean,
        quantity: String,
        targetKind: String? = null,
        targetDynaCode: String? = null,
        targetPlate: String? = null,
        driverName: String? = null,
        canUndo: Boolean = false,
        stockAfter: String = "10",
    ) = """{"id":"$id","occurredAtUtc":"2026-12-17T08:30:00Z","isReceipt":$isReceipt,"quantity":$quantity,"unit":"pcs","partId":"part-1",""" +
        """"partName":"Oil filter","partCode":"P-0001","targetKind":${q(targetKind)},"targetDynaCode":${q(targetDynaCode)},""" +
        """"targetPlate":${q(targetPlate)},"driverName":${q(driverName)},"note":null,"actorName":"Test Technician","stockAfter":$stockAfter,"canUndo":$canUndo}"""

    /** problem+json with the stock extensions next to `code` (docs/34 §4). */
    fun problem(status: Int, code: String, extensions: String = ""): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/problem+json")
        .setBody("""{"type":"about:blank","title":"$code","status":$status,"code":"$code","traceId":"00-trace-01"$extensions}""")
}

fun stockPart(
    id: String = "part-1",
    name: String = "Oil filter",
    stock: String = "12",
    minimumStock: String = "0",
    unit: String = "pcs",
    barcode: String? = "5901234123457",
) = StockPart(id, "P-0001", name, barcode, unit, BigDecimal(stock), BigDecimal(minimumStock))

fun stockVehicle(id: String = "veh-1", driverName: String? = "Test Driver") =
    StockTarget(StockTargetKind.VEHICLE, id, "Dyna042", "WGM 12345", null, driverName)

fun stockTrailer(id: String = "trl-1") = StockTarget(StockTargetKind.TRAILER, id, "DynaT07", "WGM 9988P", null, null)

/** Answers with what the test sets and records every call; [gate] holds a save open to test double taps. */
class FakeWorkshopStockRepository(var currentPart: StockPart = stockPart()) : WorkshopStockRepository {
    data class Move(
        val partId: String,
        val quantity: BigDecimal,
        val destination: StockDestination?,
        val note: String?,
        val clientRequestId: String,
    )

    val searches = mutableListOf<String>()
    val targetSearches = mutableListOf<String>()
    val moves = mutableListOf<Move>()
    val created = mutableListOf<NewStockPart>()
    val undone = mutableListOf<String>()

    var searchResult: StockResult<StockPartList>? = null
    var partFailure: StockFailure? = null
    var targetList: List<StockTarget> = emptyList()
    var movementList: List<StockMovement> = emptyList()
    var saveFailure: StockFailure? = null
    var createFailure: StockFailure? = null
    var undoFailure: StockFailure? = null
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun searchParts(query: String, lowOnly: Boolean): StockResult<StockPartList> {
        searches += query
        return searchResult ?: StockResult.Success(StockPartList(listOf(currentPart), null, 1))
    }

    override suspend fun part(partId: String): StockResult<StockPart> =
        partFailure?.let { StockResult.Failure(it) } ?: StockResult.Success(currentPart)

    override suspend fun targets(query: String): StockResult<List<StockTarget>> {
        targetSearches += query
        return StockResult.Success(targetList)
    }

    override suspend fun movements(partId: String?): StockResult<List<StockMovement>> = StockResult.Success(movementList)

    override suspend fun createPart(part: NewStockPart): StockResult<StockSaved> {
        created += part
        gate?.await()
        createFailure?.let { return StockResult.Failure(it) }
        return StockResult.Success(StockSaved(stockPart(id = "part-new", name = part.name, stock = part.initialQuantity.toPlainString(), barcode = part.barcode), null))
    }

    override suspend fun receive(partId: String, quantity: BigDecimal, note: String?, clientRequestId: String): StockResult<StockSaved> =
        move(Move(partId, quantity, null, note, clientRequestId)) { currentPart.stock + quantity }

    override suspend fun issue(
        partId: String,
        quantity: BigDecimal,
        destination: StockDestination,
        note: String?,
        clientRequestId: String,
    ): StockResult<StockSaved> = move(Move(partId, quantity, destination, note, clientRequestId)) { currentPart.stock - quantity }

    override suspend fun undo(movementId: String): StockResult<StockSaved> {
        undone += movementId
        undoFailure?.let { return StockResult.Failure(it) }
        return StockResult.Success(StockSaved(currentPart, "undo-$movementId"))
    }

    private suspend fun move(move: Move, newStock: () -> BigDecimal): StockResult<StockSaved> {
        moves += move
        gate?.await()
        saveFailure?.let { return StockResult.Failure(it) }
        currentPart = currentPart.copy(stock = newStock())
        return StockResult.Success(StockSaved(currentPart, "mov-${moves.size}"))
    }
}
