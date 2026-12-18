package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.network.ApiProblem
import com.dynamictransport.dynamicone.core.network.DriverErrorCodes
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.network.StockErrorCodes
import com.dynamictransport.dynamicone.core.network.StockMovementDto
import com.dynamictransport.dynamicone.core.network.StockPartDto
import com.dynamictransport.dynamicone.core.network.StockPartListDto
import com.dynamictransport.dynamicone.core.network.StockSavedDto
import com.dynamictransport.dynamicone.core.network.StockTargetDto
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockPartList
import com.dynamictransport.dynamicone.domain.model.StockRules
import com.dynamictransport.dynamicone.domain.model.StockSaved
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/** Workshop stock wire model to domain model and problem codes to [StockFailure] (docs/34 §3–4). */
object StockMapping {
    private val json = Json { ignoreUnknownKeys = true }

    fun quantity(value: Double?): BigDecimal? = value?.takeIf { it.isFinite() }
        ?.let { StockRules.normalize(BigDecimal.valueOf(it).setScale(StockRules.MAX_DECIMALS, RoundingMode.HALF_UP)) }

    /** A part without an id or a name is unusable and skipped. */
    fun part(dto: StockPartDto?): StockPart? {
        val id = dto?.id?.takeIf { it.isNotBlank() } ?: return null
        val name = dto.name?.takeIf { it.isNotBlank() } ?: return null
        return StockPart(
            id = id,
            code = dto.code.orEmpty(),
            name = name,
            barcode = dto.barcode?.takeIf { it.isNotBlank() },
            unit = dto.unit?.takeIf { it.isNotBlank() } ?: "pcs",
            stock = quantity(dto.stock) ?: BigDecimal.ZERO,
            minimumStock = quantity(dto.minimumStock) ?: BigDecimal.ZERO,
        )
    }

    fun partList(dto: StockPartListDto): StockPartList {
        val items = dto.items.orEmpty().mapNotNull(::part)
        return StockPartList(items = items, exact = part(dto.exact), total = dto.total ?: items.size)
    }

    /** A target of a kind this version does not know (or the workshop itself) is not offered. */
    fun target(dto: StockTargetDto): StockTarget? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val kind = StockTargetKind.fromWire(dto.kind)?.takeIf { it != StockTargetKind.WORKSHOP } ?: return null
        return StockTarget(
            kind = kind,
            id = id,
            dynaCode = dto.dynaCode?.takeIf { it.isNotBlank() },
            plate = dto.plate?.takeIf { it.isNotBlank() },
            description = dto.description?.takeIf { it.isNotBlank() },
            driverName = dto.driverName?.takeIf { it.isNotBlank() && kind == StockTargetKind.VEHICLE },
        )
    }

    fun movement(dto: StockMovementDto): StockMovement? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val quantity = quantity(dto.quantity) ?: return null
        return StockMovement(
            id = id,
            occurredAt = instant(dto.occurredAtUtc),
            isReceipt = dto.isReceipt == true,
            quantity = quantity,
            unit = dto.unit?.takeIf { it.isNotBlank() } ?: "pcs",
            partId = dto.partId.orEmpty(),
            partName = dto.partName.orEmpty(),
            partCode = dto.partCode.orEmpty(),
            targetKind = StockTargetKind.fromWire(dto.targetKind),
            targetDynaCode = dto.targetDynaCode?.takeIf { it.isNotBlank() },
            targetPlate = dto.targetPlate?.takeIf { it.isNotBlank() },
            driverName = dto.driverName?.takeIf { it.isNotBlank() },
            note = dto.note?.takeIf { it.isNotBlank() },
            actorName = dto.actorName?.takeIf { it.isNotBlank() },
            stockAfter = quantity(dto.stockAfter),
            canUndo = dto.canUndo == true,
        )
    }

    /** Null when the answer carries no usable part: the save is then treated as unconfirmed. */
    fun saved(dto: StockSavedDto): StockSaved? = part(dto.part)?.let { StockSaved(it, dto.movementId?.takeIf { id -> id.isNotBlank() }) }

    fun failure(e: RemoteException): StockFailure {
        val code = e.problem?.code
        return when (e) {
            is RemoteException.Offline -> StockFailure.Offline
            is RemoteException.Unauthorized -> StockFailure.SessionExpired
            is RemoteException.Forbidden -> when (code) {
                StockErrorCodes.UNDO_NOT_ALLOWED -> StockFailure.UndoNotAllowed
                // A password change comes first and is not a lost permission.
                DriverErrorCodes.PASSWORD_CHANGE_REQUIRED -> StockFailure.SessionExpired
                else -> StockFailure.AccessRequired
            }
            is RemoteException.NotFound -> when {
                code == StockErrorCodes.PART_NOT_FOUND -> StockFailure.PartNotFound
                code == StockErrorCodes.TARGET_NOT_FOUND -> StockFailure.TargetNotFound
                code == StockErrorCodes.MOVEMENT_NOT_FOUND -> StockFailure.MovementNotFound
                e.isApiDisabled -> StockFailure.ServiceUnavailable
                // A 404 without the contract's code is a server without these endpoints.
                else -> StockFailure.NotSupported
            }
            is RemoteException.Conflict -> when (code) {
                StockErrorCodes.NOT_ENOUGH_STOCK -> StockFailure.NotEnoughStock(available(e.problem), problemPart(e.problem))
                StockErrorCodes.BARCODE_IN_USE -> StockFailure.BarcodeInUse(problemPart(e.problem))
                else -> StockFailure.Failed
            }
            is RemoteException.RateLimited -> StockFailure.RateLimited
            is RemoteException.ServerUnavailable -> StockFailure.ServiceUnavailable
            is RemoteException.NotSupported -> StockFailure.NotSupported
            // 422 (and 400) with the contract's code.
            else -> when (code) {
                StockErrorCodes.QUANTITY_INVALID -> StockFailure.QuantityInvalid
                StockErrorCodes.TARGET_REQUIRED -> StockFailure.TargetRequired
                StockErrorCodes.NAME_REQUIRED -> StockFailure.NameRequired
                StockErrorCodes.NAME_TOO_LONG -> StockFailure.NameTooLong
                StockErrorCodes.BARCODE_TOO_LONG -> StockFailure.BarcodeTooLong
                else -> StockFailure.Failed
            }
        }
    }

    private fun available(problem: ApiProblem?): BigDecimal? =
        quantity((problem?.extensions?.get(StockErrorCodes.EXTENSION_AVAILABLE) as? JsonPrimitive)?.doubleOrNull)

    private fun problemPart(problem: ApiProblem?): StockPart? = problem?.extensions?.get(StockErrorCodes.EXTENSION_PART)?.let { element ->
        runCatching { json.decodeFromJsonElement(StockPartDto.serializer(), element) }.getOrNull()?.let(::part)
    }

    private fun instant(value: String?): Instant? = value?.let { text ->
        runCatching { Instant.parse(text) }.getOrNull()
            // The server writes UTC without a zone designator in some answers.
            ?: runCatching { Instant.parse(text + "Z") }.getOrNull()
    }
}
