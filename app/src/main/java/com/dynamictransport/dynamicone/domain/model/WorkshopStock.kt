package com.dynamictransport.dynamicone.domain.model

import java.math.BigDecimal
import java.time.Instant

/** Units a part is counted in (docs/34 §3.1). A part with a unit this version does not know shows the server's text. */
enum class StockUnit(val wireName: String) {
    PIECES("pcs"),
    SET("set"),
    LITRES("l"),
    KILOGRAMS("kg"),
    METRES("m"),
    ;

    companion object {
        fun fromWire(value: String?): StockUnit? = entries.firstOrNull { it.wireName == value }
    }
}

/** What the technician sees at a glance next to the stock figure. */
enum class StockLevel { OK, LOW, NONE }

/** One workshop part with its live stock. Only the server's answer is shown: nothing is counted on the phone. */
data class StockPart(
    val id: String,
    val code: String,
    val name: String,
    val barcode: String?,
    /** Wire name of the unit, also when it is not one of [StockUnit]. */
    val unit: String,
    val stock: BigDecimal,
    val minimumStock: BigDecimal,
) {
    /** Same rule as the server's `low=true` filter: nothing left, or at/below the minimum when one is set. */
    val level: StockLevel
        get() = when {
            stock.signum() <= 0 -> StockLevel.NONE
            minimumStock.signum() > 0 && stock <= minimumStock -> StockLevel.LOW
            else -> StockLevel.OK
        }
}

data class StockPartList(
    val items: List<StockPart>,
    /** The one part that owns the searched code (barcode or part code); null without an exact match. */
    val exact: StockPart?,
    val total: Int,
)

enum class StockTargetKind(val wireName: String) {
    VEHICLE("Vehicle"),
    TRAILER("Trailer"),
    WORKSHOP("Workshop"),
    ;

    companion object {
        fun fromWire(value: String?): StockTargetKind? = entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
    }
}

/** A vehicle or trailer stock can be given out to (`GET targets`). */
data class StockTarget(
    val kind: StockTargetKind,
    val id: String,
    val dynaCode: String?,
    val plate: String?,
    val description: String?,
    /** The driver assigned to the vehicle right now; always null for a trailer. */
    val driverName: String?,
)

/** Where a stock-out goes: used up in the workshop, or one vehicle/trailer. */
sealed interface StockDestination {
    data object Workshop : StockDestination

    data class Unit(val target: StockTarget) : StockDestination
}

data class StockMovement(
    val id: String,
    val occurredAt: Instant?,
    val isReceipt: Boolean,
    val quantity: BigDecimal,
    val unit: String,
    val partId: String,
    val partName: String,
    val partCode: String,
    /** Null for a receipt. */
    val targetKind: StockTargetKind?,
    val targetDynaCode: String?,
    val targetPlate: String?,
    val driverName: String?,
    val note: String?,
    val actorName: String?,
    val stockAfter: BigDecimal?,
    /** The server allows taking it back (own entry, last 24 hours); checked again on the server. */
    val canUndo: Boolean,
)

/** The server's answer to a saved movement, a new part or an undo: the part with its stock afterwards. */
data class StockSaved(
    val part: StockPart,
    /** Null when nothing moved (a new part without quantity on hand). */
    val movementId: String?,
)

data class NewStockPart(
    val name: String,
    val barcode: String?,
    val unit: StockUnit,
    /** Quantity on hand right now; zero when not entered. */
    val initialQuantity: BigDecimal,
)

/** Why a stock call did not succeed. Nothing is ever stored for later: the technician tries again (docs/34 §5). */
sealed interface StockFailure {
    /** No answer from the server; the outcome of a save is unknown, the same request id goes again. */
    data object Offline : StockFailure

    data object SessionExpired : StockFailure

    /** `403 workshop_stock_access_required`: the account lost the module. */
    data object AccessRequired : StockFailure

    /** `409 not_enough_stock`: [available] is what the server has right now. */
    data class NotEnoughStock(val available: BigDecimal?, val part: StockPart?) : StockFailure

    /** `409 barcode_in_use`: [part] already carries the code. */
    data class BarcodeInUse(val part: StockPart?) : StockFailure

    data object PartNotFound : StockFailure

    data object TargetNotFound : StockFailure

    /** Already taken back, or never existed. */
    data object MovementNotFound : StockFailure

    /** `403 undo_not_allowed`: not the own entry or older than 24 hours. */
    data object UndoNotAllowed : StockFailure

    data object QuantityInvalid : StockFailure

    data object TargetRequired : StockFailure

    data object NameRequired : StockFailure

    data object NameTooLong : StockFailure

    data object BarcodeTooLong : StockFailure

    data object RateLimited : StockFailure

    data object ServiceUnavailable : StockFailure

    /** The connected server has no stock endpoints (yet), or the demo backend. */
    data object NotSupported : StockFailure

    data object Failed : StockFailure
}

sealed interface StockResult<out T> {
    data class Success<T>(val value: T) : StockResult<T>

    data class Failure(val failure: StockFailure) : StockResult<Nothing>
}

/** Rules the app checks before sending, mirroring the server (docs/34 §3); the server stays the judge. */
object StockRules {
    val MAX_QUANTITY: BigDecimal = BigDecimal(100_000)
    const val MAX_DECIMALS = 3
    const val MAX_NAME = 200
    const val MAX_BARCODE = 100
    const val MAX_NOTE = 500

    /** One spelling per quantity (`2`, never `2.0` or `2E+1`), so equal quantities are equal values. */
    fun normalize(value: BigDecimal): BigDecimal = value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }

    /** Reads what the technician typed (comma or dot); null when it is not a number. */
    fun parseQuantity(text: String): BigDecimal? =
        text.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.let { runCatching { normalize(BigDecimal(it)) }.getOrNull() }

    /** A movement needs more than zero, at most [MAX_QUANTITY] and at most [MAX_DECIMALS] decimals. */
    fun isValidMoveQuantity(value: BigDecimal?): Boolean =
        value != null && value.signum() > 0 && value <= MAX_QUANTITY && value.stripTrailingZeros().scale() <= MAX_DECIMALS

    /** Quantity on hand of a new part may be zero. */
    fun isValidInitialQuantity(value: BigDecimal?): Boolean =
        value != null && value.signum() >= 0 && value <= MAX_QUANTITY && value.stripTrailingZeros().scale() <= MAX_DECIMALS
}
