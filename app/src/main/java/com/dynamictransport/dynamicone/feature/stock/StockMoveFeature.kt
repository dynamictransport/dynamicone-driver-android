package com.dynamictransport.dynamicone.feature.stock

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.MoveToInbox
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RvHookup
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.common.IdGenerator
import com.dynamictransport.dynamicone.core.design.component.ChoiceRow
import com.dynamictransport.dynamicone.core.design.component.ClickableCard
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockRules
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import com.dynamictransport.dynamicone.feature.common.ActionBar
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import com.dynamictransport.dynamicone.feature.common.NoteField
import com.dynamictransport.dynamicone.feature.common.currentLocale
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal

enum class StockDirection { IN, OUT }

/** Why the last save did not go through; shown above the save button until the form changes. */
sealed interface StockMoveError {
    data class Message(@param:StringRes val message: Int) : StockMoveError

    /** `not_enough_stock`: [available] is what the server has right now (null when it did not say). */
    data class NotEnough(val available: BigDecimal?) : StockMoveError
}

data class StockMoveUiState(
    val part: StockPart? = null,
    val loading: Boolean = false,
    @param:StringRes val loadError: Int? = null,
    val unavailable: Boolean = false,
    val accessRemoved: Boolean = false,
    val direction: StockDirection = StockDirection.OUT,
    val quantityText: String = "1",
    /** Where a stock-out goes; null until chosen. */
    val destination: StockDestination? = null,
    val targetQuery: String = "",
    val targets: List<StockTarget> = emptyList(),
    val targetsLoading: Boolean = false,
    /** The server answered the current search (so an empty list means "nothing found"). */
    val targetsSearched: Boolean = false,
    @param:StringRes val targetsError: Int? = null,
    val note: String = "",
    val saving: Boolean = false,
    val error: StockMoveError? = null,
    val movements: List<StockMovement> = emptyList(),
    val undoingId: String? = null,
    @param:StringRes val message: Int? = null,
    /** The server confirmed the save: the screen closes and the list shows the new stock. */
    val done: Boolean = false,
) {
    val quantity: BigDecimal? get() = StockRules.parseQuantity(quantityText)

    val canSave: Boolean
        get() = part != null && !saving && !accessRemoved && StockRules.isValidMoveQuantity(quantity) &&
            (direction == StockDirection.IN || destination != null)
}

/**
 * Stock in or out for one part (docs/34). Online only: the save is sent once and the screen waits for the server's
 * answer; nothing is queued. A save that got no answer keeps the form, and the same form sent again carries the same
 * `clientRequestId`, so it can never count twice.
 */
@HiltViewModel(assistedFactory = StockMoveViewModel.Factory::class)
class StockMoveViewModel @AssistedInject constructor(
    @Assisted private val partId: String,
    private val repository: WorkshopStockRepository,
    private val notices: StockNotices,
    private val ids: IdGenerator,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(partId: String): StockMoveViewModel
    }

    private val state = MutableStateFlow(StockMoveUiState())
    val uiState: StateFlow<StockMoveUiState> = state.asStateFlow()

    private var loadJob: Job? = null
    private var targetJob: Job? = null
    private var directionChosen = false

    /** The request id of the last unanswered save and the form it was made for. */
    private var pendingRequest: Pair<String, String>? = null

    /** Reads the part and its latest movements (screen shown, retry). The form is kept. */
    fun refresh() {
        if (loadJob?.isActive == true) return
        state.update { it.copy(loading = true) }
        loadJob = viewModelScope.launch {
            val (part, movements) = coroutineScope {
                val part = async { repository.part(partId) }
                val movements = async { repository.movements(partId) }
                part.await() to movements.await()
            }
            when (part) {
                is StockResult.Success -> {
                    state.update {
                        it.copy(
                            part = part.value,
                            loading = false,
                            loadError = null,
                            unavailable = false,
                            accessRemoved = false,
                            // Nothing in stock: there is nothing to give out, so the form starts with stock in.
                            direction = if (!directionChosen && part.value.stock.signum() <= 0) StockDirection.IN else it.direction,
                            movements = (movements as? StockResult.Success)?.value ?: it.movements,
                        )
                    }
                }
                is StockResult.Failure -> state.update {
                    when (part.failure) {
                        StockFailure.AccessRequired -> it.copy(loading = false, accessRemoved = true)
                        StockFailure.NotSupported -> it.copy(loading = false, unavailable = true)
                        else -> it.copy(loading = false, loadError = part.failure.loadMessageRes())
                    }
                }
            }
        }
    }

    fun onDirectionChanged(direction: StockDirection) {
        directionChosen = true
        state.update { it.copy(direction = direction, error = null) }
    }

    fun onQuantityChanged(text: String) {
        // Digits with one decimal separator; anything else is not typed.
        val cleaned = text.filter { it.isDigit() || it == '.' || it == ',' }.take(MAX_QUANTITY_CHARS)
        state.update { it.copy(quantityText = cleaned, error = null) }
    }

    /** The big − / + buttons: whole steps, never below one. */
    fun onQuantityStep(delta: Int) = state.update {
        val next = ((it.quantity ?: BigDecimal.ZERO) + BigDecimal(delta)).coerceIn(BigDecimal.ONE, StockRules.MAX_QUANTITY)
        it.copy(quantityText = StockRules.normalize(next).toPlainString(), error = null)
    }

    fun onDestinationSelected(destination: StockDestination) =
        state.update { it.copy(destination = destination, error = null) }

    fun onDestinationCleared() = state.update { it.copy(destination = null, error = null) }

    fun onTargetQueryChanged(text: String) {
        val query = text.take(MAX_TARGET_QUERY)
        state.update { it.copy(targetQuery = query, targetsError = null) }
        targetJob?.cancel()
        if (query.trim().length < MIN_TARGET_QUERY) {
            state.update { it.copy(targets = emptyList(), targetsLoading = false, targetsSearched = false) }
            return
        }
        targetJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            state.update { it.copy(targetsLoading = true) }
            when (val result = repository.targets(query)) {
                is StockResult.Success -> state.update { it.copy(targets = result.value, targetsLoading = false, targetsSearched = true) }
                is StockResult.Failure -> state.update {
                    if (result.failure == StockFailure.AccessRequired) {
                        it.copy(targetsLoading = false, accessRemoved = true)
                    } else {
                        it.copy(targets = emptyList(), targetsLoading = false, targetsSearched = false, targetsError = result.failure.loadMessageRes())
                    }
                }
            }
        }
    }

    fun onNoteChanged(text: String) = state.update { it.copy(note = text.take(StockRules.MAX_NOTE), error = null) }

    fun onSave() {
        val current = state.value
        val part = current.part ?: return
        // A second tap while the first save waits for its answer does nothing.
        if (current.saving || current.done) return
        val quantity = current.quantity
        if (!StockRules.isValidMoveQuantity(quantity) || quantity == null) {
            state.update { it.copy(error = StockMoveError.Message(R.string.stock_error_quantity)) }
            return
        }
        val destination = current.destination
        if (current.direction == StockDirection.OUT && destination == null) {
            state.update { it.copy(error = StockMoveError.Message(R.string.stock_error_target_required)) }
            return
        }
        val note = current.note.trim().takeIf { it.isNotEmpty() }
        val form = listOf(part.id, current.direction.name, quantity.toPlainString(), destination.key(), note.orEmpty()).joinToString("|")
        // The same form again (after "no connection") is the same request; a changed form is a new one.
        val requestId = pendingRequest?.takeIf { it.first == form }?.second ?: ids.newId().also { pendingRequest = form to it }
        state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = if (current.direction == StockDirection.IN || destination == null) {
                repository.receive(part.id, quantity, note, requestId)
            } else {
                repository.issue(part.id, quantity, destination, note, requestId)
            }
            when (result) {
                is StockResult.Success -> {
                    pendingRequest = null
                    notices.post(StockNotice(StockNoticeKind.MOVED, result.value.part, result.value.movementId))
                    state.update { it.copy(saving = false, part = result.value.part, done = true) }
                }
                is StockResult.Failure -> onSaveFailed(result.failure)
            }
        }
    }

    private fun onSaveFailed(failure: StockFailure) {
        // The server answered and refused: the request is over. Without an answer the id is kept for the retry.
        if (failure !in UNANSWERED) pendingRequest = null
        state.update {
            when (failure) {
                is StockFailure.NotEnoughStock -> it.copy(
                    saving = false,
                    error = StockMoveError.NotEnough(failure.available),
                    part = failure.part ?: failure.available?.let { available -> it.part?.copy(stock = available) } ?: it.part,
                )
                StockFailure.AccessRequired -> it.copy(saving = false, accessRemoved = true)
                StockFailure.TargetNotFound -> it.copy(saving = false, destination = null, error = StockMoveError.Message(failure.messageRes()))
                else -> it.copy(saving = false, error = StockMoveError.Message(failure.messageRes()))
            }
        }
    }

    /** Takes one of the own recent movements back; the part and the list are read again from the server. */
    fun onUndo(movement: StockMovement) {
        if (state.value.undoingId != null || !movement.canUndo) return
        state.update { it.copy(undoingId = movement.id) }
        viewModelScope.launch {
            when (val result = repository.undo(movement.id)) {
                is StockResult.Success -> state.update {
                    it.copy(part = result.value.part, movements = it.movements.filterNot { row -> row.id == movement.id }, message = R.string.stock_undone_short)
                }
                is StockResult.Failure -> state.update {
                    if (result.failure == StockFailure.AccessRequired) it.copy(accessRemoved = true) else it.copy(message = result.failure.messageRes())
                }
            }
            state.update { it.copy(undoingId = null) }
            refresh()
        }
    }

    fun onMessageShown() = state.update { it.copy(message = null) }

    private fun StockDestination?.key(): String = when (this) {
        null -> ""
        StockDestination.Workshop -> StockTargetKind.WORKSHOP.wireName
        is StockDestination.Unit -> "${target.kind.wireName}:${target.id}"
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MIN_TARGET_QUERY = 2
        const val MAX_TARGET_QUERY = 40
        const val MAX_QUANTITY_CHARS = 10

        /** No answer, or an answer that says nothing about the request: it may still have been (or be) recorded. */
        val UNANSWERED = setOf(
            StockFailure.Offline,
            StockFailure.ServiceUnavailable,
            StockFailure.RateLimited,
            StockFailure.SessionExpired,
            StockFailure.Failed,
        )
    }
}

@Composable
fun StockMoveRoute(
    partId: String,
    onClose: () -> Unit,
    viewModel: StockMoveViewModel = hiltViewModel(
        creationCallback = { factory: StockMoveViewModel.Factory -> factory.create(partId) },
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.done) { if (state.done) onClose() }
    StockMoveScreen(
        state = state,
        onBack = onClose,
        onRetry = viewModel::refresh,
        onDirectionChanged = viewModel::onDirectionChanged,
        onQuantityChanged = viewModel::onQuantityChanged,
        onQuantityStep = viewModel::onQuantityStep,
        onDestinationSelected = viewModel::onDestinationSelected,
        onDestinationCleared = viewModel::onDestinationCleared,
        onTargetQueryChanged = viewModel::onTargetQueryChanged,
        onNoteChanged = viewModel::onNoteChanged,
        onSave = viewModel::onSave,
        onUndo = viewModel::onUndo,
        onMessageShown = viewModel::onMessageShown,
    )
}

@Composable
fun StockMoveScreen(
    state: StockMoveUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onDirectionChanged: (StockDirection) -> Unit,
    onQuantityChanged: (String) -> Unit,
    onQuantityStep: (Int) -> Unit,
    onDestinationSelected: (StockDestination) -> Unit,
    onDestinationCleared: () -> Unit,
    onTargetQueryChanged: (String) -> Unit,
    onNoteChanged: (String) -> Unit,
    onSave: () -> Unit,
    onUndo: (StockMovement) -> Unit,
    onMessageShown: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    var undoing by remember { mutableStateOf<StockMovement?>(null) }
    val part = state.part
    val showForm = part != null && !state.accessRemoved
    Scaffold(
        topBar = {
            DriverTopBar(
                title = part?.name ?: stringResource(R.string.stock_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        bottomBar = {
            if (showForm) {
                ActionBar {
                    state.error?.let { error ->
                        StatusBanner(
                            message = when (error) {
                                is StockMoveError.Message -> stringResource(error.message)
                                is StockMoveError.NotEnough -> if (error.available != null && part != null) {
                                    stringResource(R.string.stock_error_not_enough_available, stockQuantity(error.available, part.unit))
                                } else {
                                    stringResource(R.string.stock_error_not_enough)
                                }
                            },
                            icon = Icons.Filled.ErrorOutline,
                            tone = StatusTone.Danger,
                            modifier = Modifier.testTag("stock_move_error"),
                        )
                    }
                    PrimaryActionButton(
                        text = stringResource(R.string.stock_save),
                        onClick = onSave,
                        icon = Icons.Filled.Check,
                        enabled = state.canSave,
                        loading = state.saving,
                        modifier = Modifier.testTag("stock_save"),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = Dimens.ScreenPadding,
                end = Dimens.ScreenPadding,
                top = padding.calculateTopPadding() + 12.dp,
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .readableWidth()
                .testTag("stock_move"),
        ) {
            if (state.loading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("stock_move_loading")) }
            when {
                state.accessRemoved -> item(key = "access") {
                    EmptyState(Icons.Filled.PhonelinkErase, stringResource(R.string.stock_access_removed), body = null, modifier = Modifier.testTag("stock_access_removed"))
                }
                state.unavailable -> item(key = "unavailable") {
                    EmptyState(Icons.Filled.CloudOff, stringResource(R.string.feature_not_connected), body = null)
                }
                part == null -> {
                    if (state.loadError != null) {
                        item(key = "error") {
                            EmptyState(Icons.Filled.CloudOff, stringResource(state.loadError), body = null, modifier = Modifier.testTag("stock_move_load_error")) {
                                Spacer(Modifier.height(12.dp))
                                SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRetry, icon = Icons.Filled.Refresh)
                            }
                        }
                    }
                }
                else -> {
                    item(key = "part") { PartHeader(part) }
                    item(key = "direction") { DirectionToggle(state.direction, onDirectionChanged, enabled = !state.saving) }
                    item(key = "quantity") { QuantityInput(state.quantityText, stockUnitLabel(part.unit), onQuantityChanged, onQuantityStep, enabled = !state.saving) }
                    if (state.direction == StockDirection.OUT) {
                        item(key = "where") {
                            Text(stringResource(R.string.stock_where_to), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
                        }
                        val chosen = state.destination
                        if (chosen != null) {
                            item(key = "chosen") { ChosenDestination(chosen, onDestinationCleared, enabled = !state.saving) }
                        } else {
                            item(key = "workshop") {
                                ChoiceRow(
                                    label = stringResource(R.string.stock_target_workshop),
                                    selected = false,
                                    onSelect = { onDestinationSelected(StockDestination.Workshop) },
                                    icon = Icons.Filled.Build,
                                    modifier = Modifier.testTag("stock_target_workshop"),
                                )
                            }
                            item(key = "target_search") { TargetSearchField(state.targetQuery, onTargetQueryChanged) }
                            if (state.targetsLoading) item(key = "targets_loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            state.targetsError?.let { error ->
                                item(key = "targets_error") {
                                    StatusBanner(
                                        message = stringResource(error),
                                        icon = Icons.Filled.CloudOff,
                                        tone = StatusTone.Warning,
                                        actionLabel = stringResource(R.string.common_retry),
                                        onAction = { onTargetQueryChanged(state.targetQuery) },
                                    )
                                }
                            }
                            if (state.targetsSearched && state.targets.isEmpty() && !state.targetsLoading) {
                                item(key = "targets_empty") {
                                    Text(stringResource(R.string.stock_target_none_found), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                                }
                            }
                            items(state.targets, key = { "target_${it.kind.name}_${it.id}" }) { target ->
                                TargetRow(target) { onDestinationSelected(StockDestination.Unit(target)) }
                            }
                        }
                    }
                    item(key = "note") {
                        NoteField(
                            value = state.note,
                            onValueChange = onNoteChanged,
                            label = stringResource(R.string.stock_note_optional),
                            maxLength = StockRules.MAX_NOTE,
                            modifier = Modifier.testTag("stock_note"),
                        )
                    }
                    if (state.loadError != null) {
                        item(key = "stale") {
                            StatusBanner(
                                message = stringResource(state.loadError),
                                icon = Icons.Filled.CloudOff,
                                tone = StatusTone.Warning,
                                actionLabel = stringResource(R.string.common_retry),
                                onAction = onRetry,
                            )
                        }
                    }
                    if (state.movements.isNotEmpty()) {
                        item(key = "movements") {
                            SectionCard(modifier = Modifier.testTag("stock_movements")) {
                                Text(stringResource(R.string.stock_recent_movements), style = MaterialTheme.typography.titleMedium)
                                state.movements.forEachIndexed { index, movement ->
                                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp)) else Spacer(Modifier.height(8.dp))
                                    MovementRow(movement, busy = state.undoingId == movement.id, enabled = state.undoingId == null) { undoing = movement }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    undoing?.let { movement ->
        AlertDialog(
            onDismissRequest = { undoing = null },
            title = { Text(stringResource(R.string.stock_undo_title)) },
            text = { Text(movementQuantity(movement) + " · " + movementTarget(movement)) },
            confirmButton = {
                TextButton(onClick = { undoing = null; onUndo(movement) }, modifier = Modifier.testTag("stock_undo_confirm")) {
                    Text(stringResource(R.string.stock_undo))
                }
            },
            dismissButton = { TextButton(onClick = { undoing = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun PartHeader(part: StockPart) {
    SectionCard(modifier = Modifier.testTag("stock_part_header")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.stock_in_stock), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                Text(
                    stockQuantity(part.stock, part.unit),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("stock_part_stock"),
                )
                if (part.code.isNotEmpty()) {
                    Text(part.code, style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                }
            }
            StockLevelBadge(part.level)
        }
    }
}

/** Two large halves; the chosen one carries a tick and a thick border as well as colour. */
@Composable
private fun DirectionToggle(direction: StockDirection, onChanged: (StockDirection) -> Unit, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        DirectionOption(
            label = stringResource(R.string.stock_direction_in),
            icon = Icons.Filled.MoveToInbox,
            selected = direction == StockDirection.IN,
            enabled = enabled,
            onSelect = { onChanged(StockDirection.IN) },
            modifier = Modifier.weight(1f).testTag("stock_direction_in"),
        )
        DirectionOption(
            label = stringResource(R.string.stock_direction_out),
            icon = Icons.Filled.Outbox,
            selected = direction == StockDirection.OUT,
            enabled = enabled,
            onSelect = { onChanged(StockDirection.OUT) },
            modifier = Modifier.weight(1f).testTag("stock_direction_out"),
        )
    }
}

@Composable
private fun DirectionOption(label: String, icon: ImageVector, selected: Boolean, enabled: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) DriverTheme.colors.infoContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) DriverTheme.colors.brand else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.selectable(selected = selected, enabled = enabled, onClick = onSelect, role = Role.RadioButton),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Icon(if (selected) Icons.Filled.Check else icon, contentDescription = null, tint = DriverTheme.colors.brand, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
        }
    }
}

@Composable
private fun QuantityInput(text: String, unit: String, onChanged: (String) -> Unit, onStep: (Int) -> Unit, enabled: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        FilledTonalIconButton(onClick = { onStep(-1) }, enabled = enabled, modifier = Modifier.size(64.dp).testTag("stock_quantity_minus")) {
            Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.stock_quantity_less), modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.width(12.dp))
        OutlinedTextField(
            value = text,
            onValueChange = onChanged,
            enabled = enabled,
            label = { Text(stringResource(R.string.stock_quantity)) },
            suffix = { Text(unit) },
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineSmall.copy(textAlign = TextAlign.Center, fontWeight = FontWeight.Bold),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            modifier = Modifier.weight(1f).testTag("stock_quantity"),
        )
        Spacer(Modifier.width(12.dp))
        FilledTonalIconButton(onClick = { onStep(1) }, enabled = enabled, modifier = Modifier.size(64.dp).testTag("stock_quantity_plus")) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.stock_quantity_more), modifier = Modifier.size(32.dp))
        }
    }
}

@Composable
private fun TargetSearchField(query: String, onChanged: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChanged,
        label = { Text(stringResource(R.string.stock_target_search_label)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().testTag("stock_target_search"),
    )
}

@Composable
private fun TargetRow(target: StockTarget, onSelect: () -> Unit) {
    ClickableCard(onClick = onSelect, modifier = Modifier.testTag("stock_target_${target.id}")) {
        TargetLine(target)
    }
}

@Composable
private fun TargetLine(target: StockTarget) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (target.kind == StockTargetKind.TRAILER) Icons.Filled.RvHookup else Icons.Filled.LocalShipping,
            contentDescription = null,
            tint = DriverTheme.colors.brand,
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(targetTitle(target), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(targetSubtitle(target), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
        }
    }
}

@Composable
private fun ChosenDestination(destination: StockDestination, onClear: () -> Unit, enabled: Boolean) {
    SectionCard(modifier = Modifier.testTag("stock_destination")) {
        when (destination) {
            StockDestination.Workshop -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Build, contentDescription = null, tint = DriverTheme.colors.brand, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.stock_target_workshop), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            is StockDestination.Unit -> TargetLine(destination.target)
        }
        Spacer(Modifier.height(8.dp))
        SecondaryActionButton(stringResource(R.string.stock_target_change), onClick = onClear, enabled = enabled, modifier = Modifier.testTag("stock_destination_change"))
    }
}

@Composable
private fun movementQuantity(movement: StockMovement): String =
    (if (movement.isReceipt) "+" else "−") + stockQuantity(movement.quantity, movement.unit)

@Composable
private fun movementTarget(movement: StockMovement): String = when {
    movement.isReceipt -> stringResource(R.string.stock_direction_in)
    movement.targetKind == StockTargetKind.WORKSHOP || movement.targetKind == null -> stringResource(R.string.stock_target_workshop)
    else -> {
        val title = targetTitle(movement.targetDynaCode, movement.targetPlate)
        val kind = stringResource(if (movement.targetKind == StockTargetKind.TRAILER) R.string.stock_target_trailer else R.string.stock_target_vehicle)
        listOfNotNull(title.ifEmpty { null } ?: kind, kind.takeIf { movement.targetKind == StockTargetKind.TRAILER && title.isNotEmpty() }, movement.driverName)
            .joinToString(" · ")
    }
}

@Composable
private fun MovementRow(movement: StockMovement, busy: Boolean, enabled: Boolean, onUndo: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("stock_movement_${movement.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(movementQuantity(movement), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(movementTarget(movement), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        }
        val who = listOfNotNull(movement.actorName, movement.occurredAt?.let { DriverFormats.dayTime(it, currentLocale()) }).joinToString(" · ")
        if (who.isNotEmpty()) Text(who, style = MaterialTheme.typography.bodySmall, color = DriverTheme.colors.muted)
        movement.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
        if (movement.canUndo) {
            Spacer(Modifier.height(8.dp))
            SecondaryActionButton(
                text = stringResource(R.string.stock_undo),
                onClick = onUndo,
                icon = Icons.AutoMirrored.Filled.Undo,
                enabled = enabled && !busy,
                modifier = Modifier.testTag("stock_undo_${movement.id}"),
            )
        }
    }
}
