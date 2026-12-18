package com.dynamictransport.dynamicone.feature.stock

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ClickableCard
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import com.dynamictransport.dynamicone.feature.common.ActionBar
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StockListUiState(
    val query: String = "",
    val parts: List<StockPart> = emptyList(),
    /** Parts matching on the server; the list shows at most the first 60. */
    val total: Int = 0,
    /** False until the server answered once. */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    @param:StringRes val loadError: Int? = null,
    val unavailable: Boolean = false,
    val accessRemoved: Boolean = false,
    /** A scanned code no part carries: offered as a new part. */
    val unknownBarcode: String? = null,
    /** A scanned code with exactly one part: the screen opens it and reports back. */
    val openPartId: String? = null,
    /** The server's confirmation of the last save, shown once with the new stock. */
    val notice: StockNotice? = null,
    val undoing: Boolean = false,
    @param:StringRes val message: Int? = null,
)

/**
 * The workshop's parts (docs/34): search by name or code, or scan a barcode. Everything shown is the server's last
 * answer; nothing is kept on the phone.
 */
@HiltViewModel
class StockListViewModel @Inject constructor(
    private val repository: WorkshopStockRepository,
    private val notices: StockNotices,
) : ViewModel() {

    private val state = MutableStateFlow(StockListUiState())
    val uiState: StateFlow<StockListUiState> = state.asStateFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch { notices.latest.collect { notice -> state.update { it.copy(notice = notice) } } }
    }

    /** Reads the list for the current search text again (screen shown, pull to refresh, retry). */
    fun refresh() = search(state.value.query, scanned = false, debounce = false)

    fun onQueryChanged(text: String) {
        val query = text.take(MAX_QUERY)
        state.update { it.copy(query = query) }
        search(query, scanned = false, debounce = true)
    }

    /** A code read by the camera: one part owns it → open that part; nobody owns it → offer a new part. */
    fun onScanned(code: String) {
        val query = code.trim().take(MAX_QUERY)
        if (query.isEmpty()) return
        state.update { it.copy(query = query, unknownBarcode = null) }
        search(query, scanned = true, debounce = false)
    }

    fun onOpenHandled() = state.update { it.copy(openPartId = null) }

    fun onUnknownBarcodeHandled() = state.update { it.copy(unknownBarcode = null) }

    fun onNoticeShown(notice: StockNotice) {
        notices.consume(notice)
    }

    /** Takes the movement of the notice back; the list is read again with the server's stock. */
    fun onUndo(notice: StockNotice) {
        val movementId = notice.movementId ?: return
        // One notice, one undo: a second tap finds the notice already taken.
        if (state.value.undoing || !notices.consume(notice)) return
        state.update { it.copy(undoing = true) }
        viewModelScope.launch {
            when (val result = repository.undo(movementId)) {
                is StockResult.Success -> notices.post(StockNotice(StockNoticeKind.UNDONE, result.value.part))
                is StockResult.Failure -> fail(result.failure, asMessage = true)
            }
            state.update { it.copy(undoing = false) }
            refresh()
        }
    }

    fun onMessageShown() = state.update { it.copy(message = null) }

    private fun search(query: String, scanned: Boolean, debounce: Boolean) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            // Typing: wait for a pause so every key does not become a request; the newest text always wins.
            if (debounce) delay(SEARCH_DEBOUNCE_MS)
            state.update { it.copy(loading = true) }
            when (val result = repository.searchParts(query)) {
                is StockResult.Success -> {
                    val list = result.value
                    state.update {
                        it.copy(
                            parts = list.items,
                            total = list.total,
                            loaded = true,
                            loading = false,
                            loadError = null,
                            unavailable = false,
                            accessRemoved = false,
                            openPartId = if (scanned) list.exact?.id else it.openPartId,
                            unknownBarcode = if (scanned && list.exact == null) query else it.unknownBarcode,
                        )
                    }
                }
                // A failed search never says "not registered": the code is simply not checked yet.
                is StockResult.Failure -> {
                    state.update { it.copy(loading = false) }
                    fail(result.failure, asMessage = scanned)
                }
            }
        }
    }

    private fun fail(failure: StockFailure, asMessage: Boolean) = state.update {
        when (failure) {
            StockFailure.AccessRequired -> it.copy(accessRemoved = true, parts = emptyList(), total = 0, loadError = null)
            StockFailure.NotSupported -> it.copy(unavailable = true, loadError = null)
            else -> if (asMessage) it.copy(message = failure.loadMessageRes()) else it.copy(loadError = failure.loadMessageRes())
        }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MAX_QUERY = 100
    }
}

@Composable
fun StockListRoute(
    onBack: (() -> Unit)?,
    onOpenPart: (partId: String) -> Unit,
    onNewPart: (barcode: String?) -> Unit,
    viewModel: StockListViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var scanning by rememberSaveable { mutableStateOf(false) }
    // Stock is live data: read again whenever the screen comes back (after a move, from the background).
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.openPartId) {
        state.openPartId?.let { partId ->
            viewModel.onOpenHandled()
            onOpenPart(partId)
        }
    }
    if (scanning) {
        BarcodeScannerScreen(
            onScanned = { code ->
                scanning = false
                viewModel.onScanned(code)
            },
            onClose = { scanning = false },
        )
        return
    }
    StockListScreen(
        state = state,
        onBack = onBack,
        onRefresh = viewModel::refresh,
        onQueryChanged = viewModel::onQueryChanged,
        onScan = { scanning = true },
        // Leaving the list ends the confirmation of the previous save: it is not shown a second time on return.
        onOpenPart = { part ->
            state.notice?.let(viewModel::onNoticeShown)
            onOpenPart(part.id)
        },
        onNewPart = {
            state.notice?.let(viewModel::onNoticeShown)
            onNewPart(null)
        },
        onRegisterUnknown = { code ->
            viewModel.onUnknownBarcodeHandled()
            onNewPart(code)
        },
        onUnknownDismissed = viewModel::onUnknownBarcodeHandled,
        onNoticeShown = viewModel::onNoticeShown,
        onUndo = viewModel::onUndo,
        onMessageShown = viewModel::onMessageShown,
    )
}

@Composable
fun StockListScreen(
    state: StockListUiState,
    onBack: (() -> Unit)?,
    onRefresh: () -> Unit,
    onQueryChanged: (String) -> Unit,
    onScan: () -> Unit,
    onOpenPart: (StockPart) -> Unit,
    onNewPart: () -> Unit,
    onRegisterUnknown: (String) -> Unit,
    onUnknownDismissed: () -> Unit,
    onNoticeShown: (StockNotice) -> Unit,
    onUndo: (StockNotice) -> Unit,
    onMessageShown: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    StockNoticeEffect(state.notice, snackbarHostState, onNoticeShown, onUndo)
    val usable = !state.accessRemoved && !state.unavailable
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.stock_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.loading, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.common_refresh))
                    }
                },
            )
        },
        bottomBar = {
            if (usable) {
                ActionBar {
                    // One dominant action: scanning. Registering a part is the secondary one.
                    PrimaryActionButton(stringResource(R.string.stock_scan), onScan, icon = Icons.Filled.QrCodeScanner, modifier = Modifier.testTag("stock_scan"))
                    SecondaryActionButton(stringResource(R.string.stock_new_part), onNewPart, icon = Icons.Filled.Add, modifier = Modifier.testTag("stock_new_part"))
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
                .testTag("stock_list"),
        ) {
            if (usable) {
                item(key = "search") { SearchField(state.query, onQueryChanged) }
            }
            if (state.loading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("stock_loading")) }
            when {
                state.accessRemoved -> item(key = "access") {
                    EmptyState(Icons.Filled.PhonelinkErase, stringResource(R.string.stock_access_removed), body = null, modifier = Modifier.testTag("stock_access_removed"))
                }
                state.unavailable -> item(key = "unavailable") {
                    EmptyState(Icons.Filled.CloudOff, stringResource(R.string.feature_not_connected), body = null)
                }
                state.loadError != null && state.parts.isEmpty() -> item(key = "error") {
                    EmptyState(Icons.Filled.CloudOff, stringResource(state.loadError), body = null, modifier = Modifier.testTag("stock_error")) {
                        Spacer(Modifier.height(12.dp))
                        SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRefresh, icon = Icons.Filled.Refresh)
                    }
                }
                else -> {
                    if (state.loadError != null) {
                        item(key = "stale") {
                            StatusBanner(
                                message = stringResource(state.loadError),
                                icon = Icons.Filled.SyncProblem,
                                tone = StatusTone.Warning,
                                actionLabel = stringResource(R.string.common_retry),
                                onAction = onRefresh,
                            )
                        }
                    }
                    if (state.loaded && state.parts.isEmpty()) {
                        item(key = "empty") {
                            EmptyState(
                                Icons.Filled.Inventory2,
                                stringResource(if (state.query.isBlank()) R.string.stock_empty_title else R.string.stock_no_match_title),
                                body = stringResource(if (state.query.isBlank()) R.string.stock_empty_body else R.string.stock_no_match_body),
                                modifier = Modifier.testTag("stock_empty"),
                            )
                        }
                    }
                    items(state.parts, key = { "part_${it.id}" }) { part -> PartRow(part, onOpenPart) }
                    if (state.total > state.parts.size && state.parts.isNotEmpty()) {
                        item(key = "more") {
                            Text(
                                stringResource(R.string.stock_more_results, state.parts.size, state.total),
                                style = MaterialTheme.typography.bodyMedium,
                                color = DriverTheme.colors.muted,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    state.unknownBarcode?.let { code ->
        AlertDialog(
            onDismissRequest = onUnknownDismissed,
            title = { Text(stringResource(R.string.stock_unknown_barcode_title)) },
            text = { Text(code, style = MaterialTheme.typography.titleMedium) },
            confirmButton = {
                TextButton(onClick = { onRegisterUnknown(code) }, modifier = Modifier.testTag("stock_register_unknown")) {
                    Text(stringResource(R.string.stock_register_as_new))
                }
            },
            dismissButton = { TextButton(onClick = onUnknownDismissed) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

/** The confirmation after a save: the part with its new stock, and *Undo* while the movement can be taken back. */
@Composable
private fun StockNoticeEffect(
    notice: StockNotice?,
    snackbarHostState: SnackbarHostState,
    onShown: (StockNotice) -> Unit,
    onUndo: (StockNotice) -> Unit,
) {
    val text = notice?.let {
        stringResource(
            when (it.kind) {
                StockNoticeKind.MOVED -> R.string.stock_saved
                StockNoticeKind.PART_CREATED -> R.string.stock_part_created
                StockNoticeKind.UNDONE -> R.string.stock_undone
            },
            it.part.name,
            stockQuantity(it.part.stock, it.part.unit),
        )
    }
    val undoLabel = stringResource(R.string.stock_undo)
    LaunchedEffect(notice) {
        if (notice != null && text != null) {
            val canUndo = notice.movementId != null && notice.kind != StockNoticeKind.UNDONE
            val result = snackbarHostState.showSnackbar(
                message = text,
                actionLabel = undoLabel.takeIf { canUndo },
                withDismissAction = canUndo,
                duration = if (canUndo) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) onUndo(notice) else onShown(notice)
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChanged: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChanged,
        label = { Text(stringResource(R.string.stock_search_label)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChanged("") }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.stock_search_clear))
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Search),
        modifier = Modifier.fillMaxWidth().testTag("stock_search"),
    )
}

@Composable
private fun PartRow(part: StockPart, onOpen: (StockPart) -> Unit) {
    ClickableCard(onClick = { onOpen(part) }, modifier = Modifier.testTag("stock_part_${part.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(part.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (part.code.isNotEmpty()) {
                    Text(part.code, style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(stockQuantity(part.stock, part.unit), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                StockLevelBadge(part.level, Modifier.padding(top = 4.dp))
            }
        }
    }
}
