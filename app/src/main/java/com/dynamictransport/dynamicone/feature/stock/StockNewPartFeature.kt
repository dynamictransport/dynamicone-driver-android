package com.dynamictransport.dynamicone.feature.stock

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.domain.model.NewStockPart
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockRules
import com.dynamictransport.dynamicone.domain.model.StockUnit
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import com.dynamictransport.dynamicone.feature.common.ActionBar
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal

data class StockNewPartUiState(
    val name: String = "",
    val barcode: String = "",
    val unit: StockUnit = StockUnit.PIECES,
    /** Quantity on hand right now; empty means none. */
    val quantityText: String = "",
    val saving: Boolean = false,
    @param:StringRes val error: Int? = null,
    /** `barcode_in_use`: the part that already carries the code, offered instead of a second registration. */
    val existingPart: StockPart? = null,
    val accessRemoved: Boolean = false,
    val done: Boolean = false,
) {
    val canSave: Boolean get() = name.isNotBlank() && !saving && !accessRemoved
}

/**
 * Registers a part (docs/34 §3.3): a name, and optionally a barcode, a unit and the quantity on hand. Online only;
 * the part exists once the server confirmed it.
 */
@HiltViewModel(assistedFactory = StockNewPartViewModel.Factory::class)
class StockNewPartViewModel @AssistedInject constructor(
    @Assisted initialBarcode: String?,
    private val repository: WorkshopStockRepository,
    private val notices: StockNotices,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(initialBarcode: String?): StockNewPartViewModel
    }

    private val state = MutableStateFlow(StockNewPartUiState(barcode = initialBarcode.orEmpty().trim().take(StockRules.MAX_BARCODE)))
    val uiState: StateFlow<StockNewPartUiState> = state.asStateFlow()

    fun onNameChanged(text: String) = state.update { it.copy(name = text.take(StockRules.MAX_NAME), error = null) }

    /** Typed or read by the camera. */
    fun onBarcodeChanged(text: String) =
        state.update { it.copy(barcode = text.trim().take(StockRules.MAX_BARCODE), error = null, existingPart = null) }

    fun onUnitSelected(unit: StockUnit) = state.update { it.copy(unit = unit, error = null) }

    fun onQuantityChanged(text: String) {
        val cleaned = text.filter { it.isDigit() || it == '.' || it == ',' }.take(MAX_QUANTITY_CHARS)
        state.update { it.copy(quantityText = cleaned, error = null) }
    }

    fun onSave() {
        val current = state.value
        // A second tap while the first save waits for its answer does nothing.
        if (current.saving || current.done) return
        val name = current.name.trim()
        if (name.isEmpty()) {
            state.update { it.copy(error = R.string.stock_error_name_required) }
            return
        }
        val quantity = if (current.quantityText.isBlank()) BigDecimal.ZERO else StockRules.parseQuantity(current.quantityText)
        if (quantity == null || !StockRules.isValidInitialQuantity(quantity)) {
            state.update { it.copy(error = R.string.stock_error_quantity_on_hand) }
            return
        }
        state.update { it.copy(saving = true, error = null, existingPart = null) }
        viewModelScope.launch {
            val draft = NewStockPart(name = name, barcode = current.barcode.takeIf { it.isNotEmpty() }, unit = current.unit, initialQuantity = quantity)
            when (val result = repository.createPart(draft)) {
                is StockResult.Success -> {
                    notices.post(StockNotice(StockNoticeKind.PART_CREATED, result.value.part))
                    state.update { it.copy(saving = false, done = true) }
                }
                is StockResult.Failure -> state.update {
                    when (val failure = result.failure) {
                        is StockFailure.BarcodeInUse -> it.copy(saving = false, existingPart = failure.part, error = if (failure.part == null) failure.messageRes() else null)
                        StockFailure.AccessRequired -> it.copy(saving = false, accessRemoved = true)
                        else -> it.copy(saving = false, error = failure.messageRes())
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_QUANTITY_CHARS = 10
    }
}

@Composable
fun StockNewPartRoute(
    initialBarcode: String?,
    onClose: () -> Unit,
    onOpenPart: (partId: String) -> Unit,
    viewModel: StockNewPartViewModel = hiltViewModel(
        creationCallback = { factory: StockNewPartViewModel.Factory -> factory.create(initialBarcode) },
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var scanning by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.done) { if (state.done) onClose() }
    if (scanning) {
        BarcodeScannerScreen(
            onScanned = { code ->
                scanning = false
                viewModel.onBarcodeChanged(code)
            },
            onClose = { scanning = false },
        )
        return
    }
    StockNewPartScreen(
        state = state,
        onBack = onClose,
        onNameChanged = viewModel::onNameChanged,
        onBarcodeChanged = viewModel::onBarcodeChanged,
        onScan = { scanning = true },
        onUnitSelected = viewModel::onUnitSelected,
        onQuantityChanged = viewModel::onQuantityChanged,
        onSave = viewModel::onSave,
        onOpenExisting = { onOpenPart(it.id) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StockNewPartScreen(
    state: StockNewPartUiState,
    onBack: () -> Unit,
    onNameChanged: (String) -> Unit,
    onBarcodeChanged: (String) -> Unit,
    onScan: () -> Unit,
    onUnitSelected: (StockUnit) -> Unit,
    onQuantityChanged: (String) -> Unit,
    onSave: () -> Unit,
    onOpenExisting: (StockPart) -> Unit,
) {
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.stock_new_part),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        bottomBar = {
            if (!state.accessRemoved) {
                ActionBar {
                    state.existingPart?.let { existing ->
                        StatusBanner(
                            message = stringResource(R.string.stock_error_barcode_in_use_part, existing.name),
                            icon = Icons.Filled.Info,
                            tone = StatusTone.Warning,
                            actionLabel = stringResource(R.string.stock_open_part),
                            onAction = { onOpenExisting(existing) },
                            modifier = Modifier.testTag("stock_new_existing"),
                        )
                    }
                    state.error?.let { error ->
                        StatusBanner(
                            message = stringResource(error),
                            icon = Icons.Filled.ErrorOutline,
                            tone = StatusTone.Danger,
                            modifier = Modifier.testTag("stock_new_error"),
                        )
                    }
                    PrimaryActionButton(
                        text = stringResource(R.string.stock_save),
                        onClick = onSave,
                        icon = Icons.Filled.Check,
                        enabled = state.canSave,
                        loading = state.saving,
                        modifier = Modifier.testTag("stock_new_save"),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)
                .testTag("stock_new"),
        ) {
            if (state.accessRemoved) {
                EmptyState(Icons.Filled.PhonelinkErase, stringResource(R.string.stock_access_removed), body = null, modifier = Modifier.testTag("stock_access_removed"))
                return@Column
            }
            OutlinedTextField(
                value = state.name,
                onValueChange = onNameChanged,
                enabled = !state.saving,
                label = { Text(stringResource(R.string.stock_part_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("stock_new_name"),
            )
            OutlinedTextField(
                value = state.barcode,
                onValueChange = onBarcodeChanged,
                enabled = !state.saving,
                label = { Text(stringResource(R.string.stock_part_barcode_optional)) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = onScan, enabled = !state.saving, modifier = Modifier.size(56.dp).testTag("stock_new_scan")) {
                        Icon(Icons.Filled.QrCodeScanner, contentDescription = stringResource(R.string.stock_scan))
                    }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().testTag("stock_new_barcode"),
            )
            Text(stringResource(R.string.stock_part_unit), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
                StockUnit.entries.forEach { unit ->
                    val selected = unit == state.unit
                    FilterChip(
                        selected = selected,
                        onClick = { onUnitSelected(unit) },
                        enabled = !state.saving,
                        label = { Text(stringResource(unit.labelRes()), style = MaterialTheme.typography.titleSmall) },
                        // The chosen unit carries a tick, not only a colour.
                        leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("stock_new_unit_${unit.wireName}"),
                    )
                }
            }
            OutlinedTextField(
                value = state.quantityText,
                onValueChange = onQuantityChanged,
                enabled = !state.saving,
                label = { Text(stringResource(R.string.stock_part_quantity_optional)) },
                suffix = { Text(stringResource(state.unit.labelRes())) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("stock_new_quantity"),
            )
        }
    }
}
