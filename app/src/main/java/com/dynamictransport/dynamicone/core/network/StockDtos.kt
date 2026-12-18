package com.dynamictransport.dynamicone.core.network

import kotlinx.serialization.Serializable

/**
 * Workshop stock wire model (docs/34_WORKSHOP_STOCK.md §3), relative to `workshop/stock/`. Fields are read tolerantly.
 * Quantities are JSON numbers with at most three decimals.
 */
@Serializable
data class StockPartDto(
    val id: String? = null,
    val code: String? = null,
    val name: String? = null,
    val barcode: String? = null,
    val unit: String? = null,
    val stock: Double? = null,
    val minimumStock: Double? = null,
)

@Serializable
data class StockPartListDto(
    val items: List<StockPartDto>? = null,
    val exact: StockPartDto? = null,
    val total: Int? = null,
)

@Serializable
data class StockTargetDto(
    val kind: String? = null,
    val id: String? = null,
    val dynaCode: String? = null,
    val plate: String? = null,
    val description: String? = null,
    val driverName: String? = null,
) {
    // The driver's name is personal: keep it out of logs.
    override fun toString(): String = "StockTargetDto(kind=$kind, id=$id)"
}

@Serializable
data class StockMovementDto(
    val id: String? = null,
    val occurredAtUtc: String? = null,
    val isReceipt: Boolean? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val partId: String? = null,
    val partName: String? = null,
    val partCode: String? = null,
    val targetKind: String? = null,
    val targetDynaCode: String? = null,
    val targetPlate: String? = null,
    val driverName: String? = null,
    val note: String? = null,
    val actorName: String? = null,
    val stockAfter: Double? = null,
    val canUndo: Boolean? = null,
) {
    // Names of the driver and the technician and the free-text note stay out of logs.
    override fun toString(): String = "StockMovementDto(id=$id, isReceipt=$isReceipt)"
}

/** `201`/`200 { part, movementId }` of a new part, a receipt, an issue and an undo. */
@Serializable
data class StockSavedDto(
    val part: StockPartDto? = null,
    val movementId: String? = null,
)

@Serializable
data class StockNewPartRequestDto(
    val name: String,
    val barcode: String? = null,
    val unit: String,
    val initialQuantity: Double,
)

@Serializable
data class StockReceiptRequestDto(
    val partId: String,
    val quantity: Double,
    val note: String? = null,
    val clientRequestId: String,
) {
    override fun toString(): String = "StockReceiptRequestDto(partId=$partId, clientRequestId=$clientRequestId)"
}

/** [targetKind] `Vehicle`, `Trailer` or `Workshop`; [targetId] is not sent for `Workshop`. */
@Serializable
data class StockIssueRequestDto(
    val partId: String,
    val quantity: Double,
    val targetKind: String,
    val targetId: String? = null,
    val note: String? = null,
    val clientRequestId: String,
) {
    override fun toString(): String = "StockIssueRequestDto(partId=$partId, targetKind=$targetKind, clientRequestId=$clientRequestId)"
}

/** Problem `code` values of the stock endpoints and the names of their problem extensions. */
object StockErrorCodes {
    const val ACCESS_REQUIRED = "workshop_stock_access_required"
    const val NAME_REQUIRED = "name_required"
    const val NAME_TOO_LONG = "name_too_long"
    const val BARCODE_TOO_LONG = "barcode_too_long"
    const val BARCODE_IN_USE = "barcode_in_use"
    const val QUANTITY_INVALID = "quantity_invalid"
    const val TARGET_REQUIRED = "target_required"
    const val PART_NOT_FOUND = "part_not_found"
    const val TARGET_NOT_FOUND = "target_not_found"
    const val MOVEMENT_NOT_FOUND = "movement_not_found"
    const val NOT_ENOUGH_STOCK = "not_enough_stock"
    const val UNDO_NOT_ALLOWED = "undo_not_allowed"

    /** `not_enough_stock`: the quantity the server has right now. */
    const val EXTENSION_AVAILABLE = "available"

    /** `not_enough_stock` and `barcode_in_use`: the part concerned. */
    const val EXTENSION_PART = "part"
}
