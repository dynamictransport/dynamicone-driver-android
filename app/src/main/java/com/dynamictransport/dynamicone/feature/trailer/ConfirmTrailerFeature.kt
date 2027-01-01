package com.dynamictransport.dynamicone.feature.trailer

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.ActionTone
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.ActionResult
import com.dynamictransport.dynamicone.domain.model.HeardTrailer
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.TrailerOption
import com.dynamictransport.dynamicone.domain.model.TrailerSignal
import com.dynamictransport.dynamicone.domain.repository.NetworkMonitor
import com.dynamictransport.dynamicone.domain.repository.TripExecutionRepository
import com.dynamictransport.dynamicone.domain.repository.TripRepository
import com.dynamictransport.dynamicone.feature.common.ActionBar
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.MessageEffect
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.common.SingleFlight
import com.dynamictransport.dynamicone.feature.common.currentLocale
import com.dynamictransport.dynamicone.feature.common.messageRes
import com.dynamictransport.dynamicone.feature.tripdetail.TRIP_ID_ARG
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

/**
 * Trailer confirmation after accepting a trip (docs/20_DRIVER_TRAILER_CONFIRMATION.md).
 * The driver picks the trailer that is really under the truck from the office's active list;
 * the planned one is only marked, never confirmed for them. When a device near the driver heard a
 * trailer's Bluetooth tag, the screen first asks whether that is the one: one tap confirms it, and
 * the list stays one tap away.
 */

/** From this many options on, the list gets a search field; below it, scrolling is faster than typing. */
private const val SEARCH_FROM = 8

/** A tag is reported about every half minute: while nothing is confirmed, the heard trailers are read again this often. */
private const val HEARD_REFRESH_MILLIS = 15_000L

data class ConfirmTrailerUiState(
    val loading: Boolean = true,
    val tripNo: String? = null,
    val options: List<TrailerOption> = emptyList(),
    val plannedId: String? = null,
    val confirmedId: String? = null,
    val confirmedAt: Instant? = null,
    val selectedId: String? = null,
    val query: String = "",
    /** The server accepts a (new) choice: an accepted trip that has not started. */
    val canConfirm: Boolean = false,
    val submitting: Boolean = false,
    val isOnline: Boolean = true,
    @param:StringRes val message: Int? = null,
    /** The list could not be read and nothing is known about it. */
    @param:StringRes val loadError: Int? = null,
    val completed: Boolean = false,
    /** Trailers heard near the driver, the server's order (docs/20 "Heard trailers"). */
    val heard: List<HeardTrailer> = emptyList(),
    /** The heard trailer the question is about. It stays the same while it is still heard: a plate must not change under a finger. */
    val suggestedId: String? = null,
    /** The driver said the suggested trailer is not theirs and wants the list. */
    val choosingOther: Boolean = false,
) {
    val hasSearch: Boolean get() = options.size >= SEARCH_FROM

    /** The trailers to show: the planned one first, filtered by the search text. */
    val visibleOptions: List<TrailerOption>
        get() {
            val text = query.trim()
            if (text.isEmpty()) return options
            return options.filter { it.searchText.contains(text, ignoreCase = true) }
        }

    /** The heard trailers that match the search: the first section of the list. */
    val visibleHeard: List<HeardTrailer>
        get() {
            val visible = visibleOptions.mapTo(HashSet()) { it.id }
            return heard.filter { it.option.id in visible }
        }

    /** Every other trailer: the second section of the list. */
    val visibleOthers: List<TrailerOption>
        get() {
            val heardIds = heard.mapTo(HashSet()) { it.option.id }
            return visibleOptions.filter { it.id !in heardIds }
        }

    val listEmpty: Boolean get() = options.isEmpty() && loadError == null

    val confirmedOption: TrailerOption? get() = options.firstOrNull { it.id == confirmedId }

    val plannedOption: TrailerOption? get() = options.firstOrNull { it.id == plannedId }

    val suggestion: HeardTrailer? get() = heard.firstOrNull { it.option.id == suggestedId }

    /** One question instead of the list: a trailer was heard, and nothing is confirmed or picked yet. */
    val asksSuggestion: Boolean
        get() = canConfirm && confirmedId == null && selectedId == null && !choosingOther && suggestion != null

    /** Nothing was heard for a trip that still needs its trailer: the list says so. */
    val noneHeard: Boolean get() = canConfirm && confirmedId == null && heard.isEmpty()

    /** The trailers are still worth reading again: a tag may be heard any moment. */
    val awaitsHeard: Boolean get() = canConfirm && confirmedId == null && !submitting && !completed

    /** Confirming the choice that is already recorded would change nothing. */
    val canSubmit: Boolean get() = canConfirm && selectedId != null && selectedId != confirmedId && !submitting
}

@HiltViewModel
class ConfirmTrailerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    tripRepository: TripRepository,
    networkMonitor: NetworkMonitor,
    private val executionRepository: TripExecutionRepository,
) : ViewModel() {

    private val tripId: String = checkNotNull(savedStateHandle[TRIP_ID_ARG])
    private val singleFlight = SingleFlight()
    private val form = MutableStateFlow(ConfirmTrailerUiState())
    private val lastRefresh = MutableStateFlow<RefreshResult?>(null)

    /** The trailer the question was first asked about; see [ConfirmTrailerUiState.suggestedId]. */
    private var askedAbout: String? = null

    val uiState: StateFlow<ConfirmTrailerUiState> = combine(
        form,
        executionRepository.observeTrailers(tripId),
        tripRepository.observeTrip(tripId),
        networkMonitor.isOnline,
        combine(singleFlight.busy, lastRefresh, ::Pair),
    ) { state, trailers, trip, online, (busy, refresh) ->
        val heard = trailers?.heard.orEmpty()
        askedAbout = askedAbout?.takeIf { id -> heard.any { it.option.id == id } } ?: heard.firstOrNull()?.option?.id
        state.copy(
            loading = trailers == null && refresh == null,
            tripNo = trip?.tripNo,
            options = trailers?.ordered.orEmpty(),
            plannedId = trailers?.plannedTrailerId,
            confirmedId = trailers?.confirmedTrailerId,
            confirmedAt = trailers?.confirmedAt,
            // The recorded choice is shown as selected; a different one is the driver's own decision.
            selectedId = state.selectedId ?: trailers?.confirmed?.id,
            canConfirm = trailers?.canConfirm == true,
            submitting = busy,
            isOnline = online,
            loadError = refresh?.takeIf { trailers == null }?.messageRes(),
            heard = heard,
            suggestedId = askedAbout,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConfirmTrailerUiState())

    init {
        refresh()
    }

    fun onQueryChanged(query: String) = form.update { it.copy(query = query.take(QUERY_MAX_LENGTH)) }

    fun onSelect(trailerId: String) = form.update { it.copy(selectedId = trailerId) }

    /** "Yes, this trailer": the id is the one the driver saw on the screen, not whatever is strongest by now. */
    fun onAcceptSuggestion(trailerId: String) {
        form.update { it.copy(selectedId = trailerId) }
        onConfirm()
    }

    fun onChooseOther() = form.update { it.copy(choosingOther = true) }

    /** Back from the list to the question, with nothing picked. */
    fun onBackToSuggestion() = form.update { it.copy(choosingOther = false, selectedId = null, query = "") }

    fun onConfirm() {
        val selected = form.value.selectedId ?: return
        singleFlight.launch(viewModelScope) {
            when (val result = executionRepository.confirmTrailer(tripId, selected)) {
                ActionResult.Queued -> form.update { it.copy(completed = true, message = R.string.trailer_confirmed_message) }
                is ActionResult.Rejected -> form.update { it.copy(message = result.reason.messageRes()) }
            }
        }
    }

    fun onRetry() = refresh()

    /** Reads the trailers again without a loading state: only to learn what is heard now. */
    fun onRefreshHeard() {
        if (!uiState.value.awaitsHeard) return
        viewModelScope.launch { executionRepository.refreshTrailers(tripId) }
    }

    fun onMessageShown() = form.update { it.copy(message = null) }

    private fun refresh() {
        viewModelScope.launch {
            lastRefresh.value = null
            lastRefresh.value = executionRepository.refreshTrailers(tripId)
        }
    }

    private companion object {
        const val QUERY_MAX_LENGTH = 20
    }
}

@Composable
fun ConfirmTrailerRoute(
    onBack: () -> Unit,
    onConfirmed: () -> Unit,
    viewModel: ConfirmTrailerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The trip screen shows the confirmed trailer and the next step.
    LaunchedEffect(state.completed) {
        if (state.completed) onConfirmed()
    }
    // A tag is heard shortly after the trailer is coupled: the screen learns it without the driver doing anything.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, state.awaitsHeard) {
        if (state.awaitsHeard) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(HEARD_REFRESH_MILLIS)
                    viewModel.onRefreshHeard()
                }
            }
        }
    }
    // From the list the driver opened with "No, pick another", back leads to the question again.
    val backToQuestion = state.choosingOther && state.suggestion != null && state.canConfirm && state.confirmedId == null
    BackHandler(enabled = backToQuestion, onBack = viewModel::onBackToSuggestion)
    ConfirmTrailerScreen(
        state = state,
        onBack = if (backToQuestion) viewModel::onBackToSuggestion else onBack,
        onQueryChanged = viewModel::onQueryChanged,
        onSelect = viewModel::onSelect,
        onConfirm = viewModel::onConfirm,
        onRetry = viewModel::onRetry,
        onMessageShown = viewModel::onMessageShown,
        onAcceptSuggestion = viewModel::onAcceptSuggestion,
        onChooseOther = viewModel::onChooseOther,
    )
}

@Composable
fun ConfirmTrailerScreen(
    state: ConfirmTrailerUiState,
    onBack: () -> Unit,
    onQueryChanged: (String) -> Unit,
    onSelect: (String) -> Unit,
    onConfirm: () -> Unit,
    onRetry: () -> Unit,
    onMessageShown: () -> Unit,
    onAcceptSuggestion: (String) -> Unit = {},
    onChooseOther: () -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    MessageEffect(state.message, snackbarHostState, onMessageShown)
    val suggestion = state.suggestion?.takeIf { state.asksSuggestion && state.loadError == null }

    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.trailer_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
        bottomBar = {
            if (!state.listEmpty && state.loadError == null) {
                ActionBar {
                    if (!state.canConfirm) {
                        Text(
                            text = stringResource(R.string.trailer_locked),
                            style = MaterialTheme.typography.bodyMedium,
                            color = DriverTheme.colors.muted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("trailer_locked"),
                        )
                    } else if (suggestion != null) {
                        PrimaryActionButton(
                            text = stringResource(R.string.trailer_heard_yes),
                            onClick = { onAcceptSuggestion(suggestion.option.id) },
                            icon = Icons.Filled.CheckCircle,
                            tone = ActionTone.Positive,
                            enabled = !state.submitting,
                            loading = state.submitting,
                            modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                        )
                        SecondaryActionButton(
                            text = stringResource(R.string.trailer_heard_other),
                            onClick = onChooseOther,
                            enabled = !state.submitting,
                            modifier = Modifier.testTag("trailer_other"),
                        )
                    } else {
                        PrimaryActionButton(
                            text = stringResource(R.string.trailer_confirm),
                            onClick = onConfirm,
                            icon = Icons.Filled.CheckCircle,
                            tone = ActionTone.Positive,
                            enabled = state.canSubmit,
                            loading = state.submitting,
                            modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val loadError = state.loadError
        when {
            loadError != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .readableWidth()
                    .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
            ) {
                EmptyState(
                    icon = Icons.Filled.SearchOff,
                    title = stringResource(loadError),
                    body = null,
                    modifier = Modifier.testTag("trailer_load_error"),
                ) {
                    Spacer(Modifier.size(12.dp))
                    SecondaryActionButton(
                        text = stringResource(R.string.common_retry),
                        onClick = onRetry,
                        icon = Icons.Filled.Refresh,
                    )
                }
            }

            state.loading -> LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(padding)
                    .testTag("trailer_loading"),
            )

            state.listEmpty -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .readableWidth()
                    .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
            ) {
                EmptyState(
                    icon = Icons.Filled.LocalShipping,
                    title = stringResource(R.string.trailer_none_title),
                    body = stringResource(R.string.trailer_none_body),
                    modifier = Modifier.testTag("trailer_none"),
                )
            }

            suggestion != null -> HeardTrailerQuestion(state, suggestion, padding)

            else -> TrailerList(state, padding.calculateTopPadding(), padding.calculateBottomPadding(), onQueryChanged, onSelect)
        }
    }
}

/** "Is this the trailer behind your truck?": the heard trailer's plate, large enough to compare with the one outside. */
@Composable
private fun HeardTrailerQuestion(state: ConfirmTrailerUiState, heard: HeardTrailer, padding: PaddingValues) {
    val colors = DriverTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .readableWidth()
            .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp)
            .testTag("trailer_heard_question"),
    ) {
        state.tripNo?.let {
            StatusBanner(stringResource(R.string.incident_trip, it), Icons.Filled.LocalShipping, StatusTone.Neutral)
        }
        Text(
            text = stringResource(R.string.trailer_heard_question),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.hero,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("trailer_heard_card"),
        ) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Sensors, contentDescription = null, tint = colors.onHeroMuted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.trailer_heard_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onHeroMuted,
                    )
                }
                Spacer(Modifier.size(10.dp))
                Text(
                    text = heard.option.registrationNumber,
                    style = MaterialTheme.typography.displaySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = colors.onHero,
                    modifier = Modifier.testTag("trailer_heard_plate"),
                )
                heard.option.companyCode?.let {
                    Text(text = it, style = MaterialTheme.typography.titleMedium, color = colors.onHeroMuted)
                }
                signalLabel(heard.signal)?.let { label ->
                    Spacer(Modifier.size(14.dp))
                    Surface(shape = RoundedCornerShape(12.dp), color = colors.heroInset, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Icon(Icons.Filled.SignalCellularAlt, contentDescription = null, tint = colors.onHero, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.trailer_heard_now, label),
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onHero,
                            )
                        }
                    }
                }
            }
        }
        val planned = state.plannedOption
        when {
            planned == null -> Unit
            planned.id == heard.option.id -> StatusBanner(
                message = stringResource(R.string.trailer_heard_planned_same),
                icon = Icons.Filled.CheckCircle,
                tone = StatusTone.Positive,
                modifier = Modifier.testTag("trailer_heard_planned_same"),
            )
            else -> StatusBanner(
                message = stringResource(R.string.trailer_heard_planned_other, planned.registrationNumber),
                icon = Icons.Filled.WarningAmber,
                tone = StatusTone.Warning,
                modifier = Modifier.testTag("trailer_heard_planned_other"),
            )
        }
    }
}

@Composable
private fun signalLabel(signal: TrailerSignal?): String? = when (signal) {
    TrailerSignal.VERY_CLOSE -> stringResource(R.string.trailer_signal_very_close)
    TrailerSignal.CLOSE -> stringResource(R.string.trailer_signal_close)
    TrailerSignal.FAR -> stringResource(R.string.trailer_signal_far)
    null -> null
}

@Composable
private fun TrailerList(
    state: ConfirmTrailerUiState,
    topPadding: Dp,
    bottomPadding: Dp,
    onQueryChanged: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val heard = state.visibleHeard
    val others = state.visibleOthers
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(
            start = Dimens.ScreenPadding,
            end = Dimens.ScreenPadding,
            top = topPadding + 12.dp,
            bottom = bottomPadding + 12.dp,
        ),
        modifier = Modifier
            .fillMaxSize()
            .readableWidth()
            .testTag("trailer_list"),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.tripNo?.let {
                    StatusBanner(stringResource(R.string.incident_trip, it), Icons.Filled.LocalShipping, StatusTone.Neutral)
                }
                val confirmed = state.confirmedOption
                if (confirmed != null) {
                    val locale = currentLocale()
                    val time = state.confirmedAt?.let { DriverFormats.dayTime(it, locale) }
                    StatusBanner(
                        message = if (time == null) {
                            stringResource(R.string.trailer_confirmed_banner, confirmed.registrationNumber)
                        } else {
                            stringResource(R.string.trailer_confirmed_banner_at, confirmed.registrationNumber, time)
                        },
                        icon = Icons.Filled.CheckCircle,
                        tone = StatusTone.Positive,
                        modifier = Modifier.testTag("trailer_confirmed"),
                    )
                }
                if (state.noneHeard) {
                    StatusBanner(
                        message = stringResource(R.string.trailer_none_heard),
                        icon = Icons.Filled.WarningAmber,
                        tone = StatusTone.Warning,
                        modifier = Modifier.testTag("trailer_none_heard"),
                    )
                }
                Text(
                    text = stringResource(if (confirmed == null) R.string.trailer_question else R.string.trailer_change_hint),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (state.hasSearch) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = onQueryChanged,
                        singleLine = true,
                        label = { Text(stringResource(R.string.trailer_search)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (state.query.isNotEmpty()) {
                                IconButton(onClick = { onQueryChanged("") }) {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.trailer_search_clear))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            imeAction = ImeAction.Search,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("trailer_search"),
                    )
                }
            }
        }

        if (heard.isEmpty() && others.isEmpty()) {
            item(key = "no_match") {
                Text(
                    text = stringResource(R.string.trailer_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = DriverTheme.colors.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("trailer_no_match"),
                )
            }
        }

        if (heard.isNotEmpty()) {
            item(key = "heard_title") { SectionTitle(stringResource(R.string.trailer_heard_section), Modifier.testTag("trailer_heard_section")) }
            items(heard, key = { it.option.id }) { item ->
                TrailerRow(
                    option = item.option,
                    selected = item.option.id == state.selectedId,
                    planned = item.option.id == state.plannedId,
                    enabled = state.canConfirm,
                    onSelect = { onSelect(item.option.id) },
                    signal = item.signal,
                )
            }
            if (others.isNotEmpty()) {
                item(key = "others_title") { SectionTitle(stringResource(R.string.trailer_all_section)) }
            }
        }

        items(others, key = { it.id }) { option ->
            TrailerRow(
                option = option,
                selected = option.id == state.selectedId,
                planned = option.id == state.plannedId,
                enabled = state.canConfirm,
                onSelect = { onSelect(option.id) },
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = DriverTheme.colors.muted,
        modifier = modifier.padding(top = 6.dp, start = 2.dp),
    )
}

/** One trailer: registration large enough to compare with the plate on the trailer, company code below it. */
@Composable
private fun TrailerRow(
    option: TrailerOption,
    selected: Boolean,
    planned: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    signal: TrailerSignal? = null,
) {
    val border = if (selected) DriverTheme.colors.brand else MaterialTheme.colorScheme.outlineVariant
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) DriverTheme.colors.infoContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(if (selected) 2.dp else 1.dp, border),
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, onClick = onSelect, role = Role.RadioButton)
            .testTag("trailer_option_${option.id}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 64.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = option.registrationNumber,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                )
                val details = listOfNotNull(
                    option.companyCode,
                    stringResource(R.string.trailer_planned).takeIf { planned },
                )
                if (details.isNotEmpty()) {
                    Text(
                        text = details.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (planned) DriverTheme.colors.brand else DriverTheme.colors.muted,
                    )
                }
            }
            signalLabel(signal)?.let { label -> SignalTag(label, signal) }
            Spacer(Modifier.width(12.dp))
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
    }
}

/** How near the tag was heard, as icon and words: never by colour alone. */
@Composable
private fun SignalTag(label: String, signal: TrailerSignal?) {
    val colors = DriverTheme.colors
    val (container: Color, content: Color) = when (signal) {
        TrailerSignal.VERY_CLOSE -> colors.positiveContainer to colors.onPositiveContainer
        TrailerSignal.CLOSE -> colors.infoContainer to colors.onInfoContainer
        else -> colors.neutralContainer to colors.onNeutralContainer
    }
    Surface(shape = RoundedCornerShape(50), color = container) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Icon(Icons.Filled.SignalCellularAlt, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text = label, style = MaterialTheme.typography.labelLarge, color = content)
        }
    }
}
