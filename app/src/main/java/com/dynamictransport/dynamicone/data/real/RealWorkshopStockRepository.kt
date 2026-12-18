package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.network.MobileApi
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.network.StockIssueRequestDto
import com.dynamictransport.dynamicone.core.network.StockNewPartRequestDto
import com.dynamictransport.dynamicone.core.network.StockReceiptRequestDto
import com.dynamictransport.dynamicone.core.network.StockSavedDto
import com.dynamictransport.dynamicone.domain.model.NewStockPart
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockPartList
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockSaved
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Workshop stock against the Mobile API (docs/34_WORKSHOP_STOCK.md). Online only: nothing is written to the phone and
 * nothing is sent later, because a stock-out is checked against the live stock. A receipt or an issue carries the
 * caller's `clientRequestId`; sending the same id again after a lost answer does not move stock twice. Only the
 * server's answer is reported as saved.
 */
@Singleton
class RealWorkshopStockRepository @Inject constructor(
    private val api: MobileApi,
    private val tracker: ApiActivityTracker,
) : WorkshopStockRepository {

    override suspend fun searchParts(query: String, lowOnly: Boolean): StockResult<StockPartList> = call {
        StockMapping.partList(api.stockParts(query.trim().takeIf { it.isNotEmpty() }, lowOnly.takeIf { it }))
    }

    override suspend fun part(partId: String): StockResult<StockPart> = call {
        StockMapping.part(api.stockPart(partId)) ?: throw RemoteException.InvalidResponse()
    }

    override suspend fun targets(query: String): StockResult<List<StockTarget>> = call {
        api.stockTargets(query.trim().takeIf { it.isNotEmpty() }).mapNotNull(StockMapping::target)
    }

    override suspend fun movements(partId: String?): StockResult<List<StockMovement>> = call {
        api.stockMovements(partId).mapNotNull(StockMapping::movement)
    }

    override suspend fun createPart(part: NewStockPart): StockResult<StockSaved> = call {
        saved(
            api.createStockPart(
                StockNewPartRequestDto(
                    name = part.name.trim(),
                    barcode = part.barcode?.trim()?.takeIf { it.isNotEmpty() },
                    unit = part.unit.wireName,
                    initialQuantity = part.initialQuantity.toDouble(),
                ),
            ),
        )
    }

    override suspend fun receive(partId: String, quantity: BigDecimal, note: String?, clientRequestId: String): StockResult<StockSaved> = call {
        saved(api.receiveStock(StockReceiptRequestDto(partId, quantity.toDouble(), cleanNote(note), clientRequestId)))
    }

    override suspend fun issue(
        partId: String,
        quantity: BigDecimal,
        destination: StockDestination,
        note: String?,
        clientRequestId: String,
    ): StockResult<StockSaved> = call {
        val (kind, targetId) = when (destination) {
            StockDestination.Workshop -> StockTargetKind.WORKSHOP to null
            is StockDestination.Unit -> destination.target.kind to destination.target.id
        }
        saved(api.issueStock(StockIssueRequestDto(partId, quantity.toDouble(), kind.wireName, targetId, cleanNote(note), clientRequestId)))
    }

    override suspend fun undo(movementId: String): StockResult<StockSaved> = call { saved(api.undoStockMovement(movementId)) }

    /** A 2xx answer without a readable part is not a confirmation: the caller may send the same request id again. */
    private fun saved(dto: StockSavedDto): StockSaved = StockMapping.saved(dto) ?: throw RemoteException.InvalidResponse()

    private fun cleanNote(note: String?): String? = note?.trim()?.takeIf { it.isNotEmpty() }

    private suspend fun <T> call(block: suspend () -> T): StockResult<T> = try {
        StockResult.Success(tracker.call(block)).also { tracker.markReadSucceeded() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RemoteException) {
        StockResult.Failure(StockMapping.failure(e))
    }
}
