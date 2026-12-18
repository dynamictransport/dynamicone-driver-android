package com.dynamictransport.dynamicone.feature.stock

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.StatusBadge
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockLevel
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.model.StockUnit
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.currentLocale
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What just happened to a part, told on the stock list after the form closed. */
enum class StockNoticeKind { MOVED, PART_CREATED, UNDONE }

data class StockNotice(
    val kind: StockNoticeKind,
    /** The part with the stock the server answered. */
    val part: StockPart,
    /** The movement that can be taken back from the notice; null when there is none. */
    val movementId: String? = null,
)

/**
 * Carries the server's confirmation from the form (move, new part) to the stock list, which shows the new stock.
 * In memory only: nothing about stock is kept on the phone (docs/34 §5).
 */
@Singleton
class StockNotices @Inject constructor() {
    private val state = MutableStateFlow<StockNotice?>(null)

    val latest: StateFlow<StockNotice?> = state.asStateFlow()

    fun post(notice: StockNotice) {
        state.value = notice
    }

    /** Ends [notice]; false when it was already ended (shown, or acted on by an earlier tap). */
    fun consume(notice: StockNotice): Boolean = state.compareAndSet(notice, null)
}

@StringRes
fun StockUnit.labelRes(): Int = when (this) {
    StockUnit.PIECES -> R.string.stock_unit_pcs
    StockUnit.SET -> R.string.stock_unit_set
    StockUnit.LITRES -> R.string.stock_unit_l
    StockUnit.KILOGRAMS -> R.string.stock_unit_kg
    StockUnit.METRES -> R.string.stock_unit_m
}

/** The unit in the app's language; a unit this version does not know shows the server's text. */
@Composable
fun stockUnitLabel(unit: String): String = StockUnit.fromWire(unit)?.let { stringResource(it.labelRes()) } ?: unit

/** "12 pcs", "2.5 l": the quantity in the app's number format with its unit. */
@Composable
fun stockQuantity(quantity: BigDecimal, unit: String): String =
    stringResource(R.string.stock_quantity_unit, DriverFormats.decimal(quantity, currentLocale()), stockUnitLabel(unit))

/** Low and none-left are always icon + text + colour; enough stock shows no badge. */
@Composable
fun StockLevelBadge(level: StockLevel, modifier: Modifier = Modifier) {
    when (level) {
        StockLevel.NONE -> StatusBadge(stringResource(R.string.stock_level_none), Icons.Filled.ErrorOutline, StatusTone.Danger, modifier)
        StockLevel.LOW -> StatusBadge(stringResource(R.string.stock_level_low), Icons.Filled.WarningAmber, StatusTone.Warning, modifier)
        StockLevel.OK -> Unit
    }
}

/** "Dyna042 · WGM 12345": DYNA code first, then the plate; whichever exists. */
fun targetTitle(dynaCode: String?, plate: String?): String = listOfNotNull(dynaCode, plate).joinToString(" · ")

@Composable
fun targetTitle(target: StockTarget): String = targetTitle(target.dynaCode, target.plate).ifEmpty {
    target.description ?: stringResource(if (target.kind == StockTargetKind.TRAILER) R.string.stock_target_trailer else R.string.stock_target_vehicle)
}

/** A vehicle shows its driver (or that none is assigned); a trailer is labelled as trailer. */
@Composable
fun targetSubtitle(target: StockTarget): String = when (target.kind) {
    StockTargetKind.TRAILER -> listOfNotNull(stringResource(R.string.stock_target_trailer), target.description).joinToString(" · ")
    else -> target.driverName ?: stringResource(R.string.stock_target_no_driver)
}

/** The text for a failed read (list, part, vehicles): nothing was sent, so "no connection" promises nothing. */
@StringRes
fun StockFailure.loadMessageRes(): Int = if (this == StockFailure.Offline) R.string.stock_error_no_connection else messageRes()

/** The text for a failed save. Stock that is short and a barcode already in use carry values and have their own texts. */
@StringRes
fun StockFailure.messageRes(): Int = when (this) {
    StockFailure.Offline -> R.string.stock_error_offline
    StockFailure.SessionExpired -> R.string.refresh_session_expired
    StockFailure.AccessRequired -> R.string.stock_access_removed
    is StockFailure.NotEnoughStock -> R.string.stock_error_not_enough
    is StockFailure.BarcodeInUse -> R.string.stock_error_barcode_in_use
    StockFailure.PartNotFound -> R.string.stock_error_part_not_found
    StockFailure.TargetNotFound -> R.string.stock_error_target_not_found
    StockFailure.MovementNotFound -> R.string.stock_error_movement_not_found
    StockFailure.UndoNotAllowed -> R.string.stock_error_undo_not_allowed
    StockFailure.QuantityInvalid -> R.string.stock_error_quantity
    StockFailure.TargetRequired -> R.string.stock_error_target_required
    StockFailure.NameRequired -> R.string.stock_error_name_required
    StockFailure.NameTooLong -> R.string.stock_error_name_too_long
    StockFailure.BarcodeTooLong -> R.string.stock_error_barcode_too_long
    StockFailure.RateLimited -> R.string.refresh_rate_limited
    StockFailure.ServiceUnavailable -> R.string.refresh_service_unavailable
    StockFailure.NotSupported -> R.string.feature_not_connected
    StockFailure.Failed -> R.string.stock_error_failed
}
