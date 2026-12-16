package com.dynamictransport.dynamicone.feature.payroll

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.EmptyState
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.component.cardShadow
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.domain.model.FinalizedMonthlyPay
import com.dynamictransport.dynamicone.domain.model.MonthlyPayroll
import com.dynamictransport.dynamicone.domain.model.PayrollCurrency
import com.dynamictransport.dynamicone.domain.model.PayrollLine
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.AppInfo
import com.dynamictransport.dynamicone.domain.repository.PayrollRepository
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.LabeledDivider
import com.dynamictransport.dynamicone.feature.common.currentLocale
import com.dynamictransport.dynamicone.feature.common.messageRes
import com.dynamictransport.dynamicone.feature.common.payrollTypeLabelRes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Clock
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

data class PayrollUiState(
    val month: YearMonth,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    /**
     * The month as the server answered the latest check from this screen; null while that check runs for a month not
     * yet confirmed here, and after a failed check (finance may have closed the month in the meantime).
     */
    val payroll: MonthlyPayroll? = null,
    val refreshing: Boolean = false,
    @param:StringRes val loadError: Int? = null,
    /** The connected source has no payroll (demo). */
    val unavailable: Boolean = false,
    val isDemoMode: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PayrollViewModel @Inject constructor(
    private val payrollRepository: PayrollRepository,
    clock: Clock,
    private val appInfo: AppInfo,
) : ViewModel() {

    private val latestMonth: YearMonth = YearMonth.from(clock.instant().atZone(ZoneId.systemDefault()))
    private val month = MutableStateFlow(latestMonth)
    private val refreshing = MutableStateFlow(false)

    /** Outcome of the latest server check per month on this screen. Only a successful one lets amounts show. */
    private val results = MutableStateFlow<Map<YearMonth, RefreshResult>>(emptyMap())
    private var refreshJob: Job? = null
    private var refreshToken = 0

    private val payroll = month.flatMapLatest { selected -> payrollRepository.observePayroll(selected).map { selected to it } }

    val uiState: StateFlow<PayrollUiState> = combine(payroll, refreshing, results) { (selected, data), busy, all ->
        val result = all[selected]
        PayrollUiState(
            month = selected,
            canGoBack = selected > EARLIEST_MONTH,
            canGoForward = selected < latestMonth,
            payroll = data.takeIf { result == RefreshResult.SUCCESS },
            refreshing = busy,
            loadError = result?.takeIf { it != RefreshResult.SUCCESS && it != RefreshResult.NOT_SUPPORTED }?.messageRes(),
            unavailable = result == RefreshResult.NOT_SUPPORTED,
            isDemoMode = appInfo.isDemoMode,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        PayrollUiState(month = latestMonth, canGoBack = true, canGoForward = false, isDemoMode = appInfo.isDemoMode),
    )

    /** Entering the screen and coming back to the foreground both ask the server again. */
    fun onResume() = refresh()

    fun onPreviousMonth() {
        if (month.value <= EARLIEST_MONTH) return
        showMonth(month.value.minusMonths(1))
    }

    fun onNextMonth() {
        if (month.value >= latestMonth) return
        showMonth(month.value.plusMonths(1))
    }

    /** A month read earlier stays hidden until the server confirms it again. */
    private fun showMonth(selected: YearMonth) {
        results.update { it - selected }
        month.value = selected
        refresh()
    }

    fun refresh() {
        val selected = month.value
        val token = ++refreshToken
        // Only the latest check counts: an older answer arriving late could show a month finance closed since.
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            refreshing.value = true
            try {
                val result = payrollRepository.refresh(selected)
                results.update { it + (selected to result) }
            } finally {
                if (token == refreshToken) refreshing.value = false
            }
        }
    }

    private companion object {
        /** The Driver API accepts years 2000–2100. */
        val EARLIEST_MONTH: YearMonth = YearMonth.of(2000, 1)
    }
}

@Composable
fun PayrollRoute(onBack: () -> Unit, viewModel: PayrollViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }
    PayrollScreen(
        state = state,
        onBack = onBack,
        onPreviousMonth = viewModel::onPreviousMonth,
        onNextMonth = viewModel::onNextMonth,
        onRefresh = viewModel::refresh,
    )
}

@Composable
fun PayrollScreen(
    state: PayrollUiState,
    onBack: () -> Unit,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onRefresh: () -> Unit,
) {
    val locale = currentLocale()
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.payroll_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
                actions = {
                    if (!state.unavailable) {
                        IconButton(onClick = onRefresh, enabled = !state.refreshing, modifier = Modifier.size(56.dp)) {
                            if (state.refreshing) {
                                CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.common_refresh))
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
        ) {
            MonthSelector(state, locale, onPreviousMonth, onNextMonth)
            val payroll = state.payroll
            val loadError = state.loadError
            when {
                state.unavailable -> EmptyState(
                    icon = Icons.Filled.CloudOff,
                    title = stringResource(if (state.isDemoMode) R.string.feature_demo_unavailable else R.string.feature_not_connected),
                    body = null,
                    modifier = Modifier.testTag("payroll_unavailable"),
                )
                payroll is MonthlyPayroll.Unpublished -> EmptyState(
                    icon = Icons.Filled.EventBusy,
                    title = stringResource(R.string.payroll_unpublished),
                    body = null,
                    modifier = Modifier.testTag("payroll_unpublished"),
                )
                payroll is MonthlyPayroll.Published -> PublishedPayroll(payroll, locale)
                loadError != null -> EmptyState(
                    icon = Icons.Filled.CloudOff,
                    title = stringResource(loadError),
                    body = null,
                    modifier = Modifier.testTag("payroll_error"),
                ) {
                    Spacer(Modifier.height(12.dp))
                    SecondaryActionButton(text = stringResource(R.string.common_retry), onClick = onRefresh, icon = Icons.Filled.Refresh)
                }
                else -> LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("payroll_loading"),
                )
            }
        }
    }
}

@Composable
private fun MonthSelector(state: PayrollUiState, locale: Locale, onPreviousMonth: () -> Unit, onNextMonth: () -> Unit) {
    val shape = RoundedCornerShape(Dimens.CardCorner)
    val border = DriverTheme.colors.cardBorder
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, shape)
            .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
            .padding(4.dp),
    ) {
        IconButton(onClick = onPreviousMonth, enabled = state.canGoBack, modifier = Modifier.size(56.dp).testTag("payroll_previous")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.payroll_previous_month))
        }
        Text(
            text = DriverFormats.month(state.month, locale).replaceFirstChar { it.titlecase(locale) },
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .weight(1f)
                .testTag("payroll_month"),
        )
        IconButton(onClick = onNextMonth, enabled = state.canGoForward, modifier = Modifier.size(56.dp).testTag("payroll_next")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.payroll_next_month))
        }
    }
}

@Composable
private fun PublishedPayroll(payroll: MonthlyPayroll.Published, locale: Locale) {
    payroll.publishedAt?.let {
        Text(
            text = stringResource(R.string.payroll_published_at, DriverFormats.dayTime(it, locale)),
            style = MaterialTheme.typography.bodyMedium,
            color = DriverTheme.colors.muted,
        )
    }
    if (payroll.currencies.isEmpty()) {
        EmptyState(icon = Icons.Filled.Info, title = stringResource(R.string.payroll_no_currency), body = null)
    }
    // Currencies stay separate: amounts in different currencies are never added together.
    payroll.currencies.forEach { CurrencyCard(it, locale) }
    payroll.finalized?.let { FinalizedCard(it, locale) }
    StatusBanner(stringResource(R.string.payroll_disclaimer), Icons.Filled.Info, StatusTone.Neutral)
}

@Composable
private fun CurrencyCard(currency: PayrollCurrency, locale: Locale) {
    val code = currency.currencyCode.takeIf { it.isNotBlank() }
    val key = code ?: "UNKNOWN"
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.CardGap), modifier = Modifier.testTag("payroll_currency_$key")) {
        CurrencySummary(currency, code, key, locale)
        SectionCard {
            SectionTitle(stringResource(R.string.payroll_earnings), AmountKind.EARNING)
            AmountRow(stringResource(R.string.payroll_base_gross), currency.baseGross, code, locale, kind = AmountKind.EARNING)
            LinesSection(stringResource(R.string.payroll_additions), currency.additions, AmountKind.EARNING, code, locale, "payroll_additions_$key")
            LabeledDivider()
            SectionTitle(stringResource(R.string.payroll_deductions), AmountKind.DEDUCTION)
            LinesSection(null, currency.deductions, AmountKind.DEDUCTION, code, locale, "payroll_deductions_$key")
        }
    }
}

/** The month at a glance on the dark card: the balance large, the two totals under it. */
@Composable
private fun CurrencySummary(currency: PayrollCurrency, code: String?, key: String, locale: Locale) {
    val colors = DriverTheme.colors
    val shape = RoundedCornerShape(Dimens.HeroCorner)
    Surface(
        shape = shape,
        color = colors.hero,
        contentColor = colors.onHero,
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(shape, elevation = 10.dp),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = stringResource(R.string.payroll_currency, code ?: stringResource(R.string.value_unknown)),
                style = MaterialTheme.typography.titleSmall,
                color = colors.onHeroMuted,
            )
            Spacer(Modifier.height(10.dp))
            // The final figure first and large. It is the balance before statutory deductions: never called net pay.
            Column(modifier = Modifier.fillMaxWidth().testTag("payroll_balance_$key")) {
                Text(stringResource(R.string.payroll_balance), style = MaterialTheme.typography.titleSmall, color = colors.onHeroMuted)
                Text(
                    text = signedMoney(currency.balanceBeforeStatutoryDeductions, AmountKind.NEUTRAL, code, locale),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(stringResource(R.string.payroll_balance_note), style = MaterialTheme.typography.bodySmall, color = colors.onHeroMuted)
            }
            Spacer(Modifier.height(14.dp))
            // One under the other: a large amount in a long currency format does not fit two to a row on a narrow phone.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SummaryFigure(
                    label = stringResource(R.string.payroll_gross_earnings),
                    text = signedMoney(currency.grossEarnings, AmountKind.EARNING, code, locale),
                    color = colors.onHeroEarning,
                    modifier = Modifier.testTag("payroll_earnings_total_$key"),
                )
                SummaryFigure(
                    label = stringResource(R.string.payroll_total_deductions),
                    text = signedMoney(currency.totalDeductions, AmountKind.DEDUCTION, code, locale),
                    color = colors.onHeroDeduction,
                    modifier = Modifier.testTag("payroll_deductions_total_$key"),
                )
            }
        }
    }
}

/**
 * How an amount is presented. Earnings are green with "+", deductions red with a minus sign (agreed exception to
 * CLAUDE.md section 7); the sign always comes with text, never colour alone.
 */
private enum class AmountKind { EARNING, DEDUCTION, NEUTRAL }

@Composable
private fun AmountKind.color() = when (this) {
    AmountKind.EARNING -> DriverTheme.colors.earning
    AmountKind.DEDUCTION -> DriverTheme.colors.deduction
    AmountKind.NEUTRAL -> MaterialTheme.colorScheme.onSurface
}

/**
 * The category sign in front of the amount as published. Amounts are never recalculated or re-signed: a zero or
 * negative amount is shown exactly as the server sent it.
 */
@Composable
private fun signedMoney(amount: BigDecimal?, kind: AmountKind, currency: String?, locale: Locale): String {
    if (amount == null) return stringResource(R.string.value_unknown)
    val formatted = DriverFormats.money(amount, currency, locale)
    if (amount.signum() <= 0) return formatted
    return when (kind) {
        AmountKind.EARNING -> "+$formatted"
        AmountKind.DEDUCTION -> "−$formatted"
        AmountKind.NEUTRAL -> formatted
    }
}

@Composable
private fun SummaryFigure(label: String, text: String, color: Color, modifier: Modifier) {
    val colors = DriverTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(colors.heroInset, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.onHeroMuted, modifier = Modifier.weight(1f))
        Text(text, style = MaterialTheme.typography.titleLarge, color = color)
    }
}

@Composable
private fun SectionTitle(title: String, kind: AmountKind) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = kind.color(), modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
}

/** Lines in the category the server put them in; their sign is never recalculated from the type. */
@Composable
private fun LinesSection(title: String?, lines: List<PayrollLine>, kind: AmountKind, currency: String?, locale: Locale, tag: String) {
    Column(modifier = Modifier.testTag(tag)) {
        title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        if (lines.isEmpty()) {
            Text(stringResource(R.string.payroll_none), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
        }
        lines.forEach { line ->
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 4.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        // An unknown type is shown as the server named it: the app does not invent a translation.
                        text = payrollTypeLabelRes(line.type)?.let { stringResource(it) } ?: line.type.ifBlank { stringResource(R.string.value_unknown) },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    line.effectiveFrom?.let {
                        Text(
                            text = stringResource(R.string.payroll_effective_from, DriverFormats.date(it, locale)),
                            style = MaterialTheme.typography.bodySmall,
                            color = DriverTheme.colors.muted,
                        )
                    }
                }
                Text(
                    text = signedMoney(line.amount, kind, currency, locale),
                    style = MaterialTheme.typography.titleSmall,
                    color = kind.color(),
                )
            }
        }
    }
}

@Composable
private fun FinalizedCard(finalized: FinalizedMonthlyPay, locale: Locale) {
    SectionCard(modifier = Modifier.testTag("payroll_finalized")) {
        Text(stringResource(R.string.payroll_finalized_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        finalized.baseGross?.let { AmountRow(stringResource(R.string.payroll_finalized_base), it, finalized.currency, locale) }
        finalized.overtimeGross?.let { AmountRow(stringResource(R.string.payroll_finalized_overtime), it, finalized.currency, locale) }
        finalized.overtimeHours?.let {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.payroll_finalized_hours), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(DriverFormats.decimal(it, locale), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun AmountRow(
    label: String,
    amount: BigDecimal?,
    currency: String?,
    locale: Locale,
    modifier: Modifier = Modifier,
    kind: AmountKind = AmountKind.NEUTRAL,
    emphasized: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (emphasized) FontWeight.Bold else null,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = signedMoney(amount, kind, currency, locale),
            style = MaterialTheme.typography.titleMedium,
            color = kind.color(),
        )
    }
}
