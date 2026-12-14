package com.dynamictransport.dynamicone.feature.leaveplans

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.StatusBanner
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.domain.model.LeavePlanOverview
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** What the home card asks of the employee; null: nothing to do. */
sealed interface LeavePlanNotice {
    /** The approver sent requests back. */
    data class ChangesRequested(val count: Int) : LeavePlanNotice

    /** HR opened planning and the employee has not entered anything for the year yet. */
    data class EnterDates(val year: Int, val deadline: LocalDate) : LeavePlanNotice
}

object LeavePlanNotices {
    fun of(overview: LeavePlanOverview?): LeavePlanNotice? {
        overview ?: return null
        val sentBack = overview.items.count { it.state == LeavePlanState.CHANGES_REQUESTED }
        if (sentBack > 0) return LeavePlanNotice.ChangesRequested(sentBack)
        val period = overview.period ?: return null
        return if (period.isOpen && !period.hasRequests) LeavePlanNotice.EnterDates(period.year, period.deadline) else null
    }
}

@HiltViewModel
class LeavePlanHomeViewModel @Inject constructor(
    private val repository: LeavePlanRepository,
) : ViewModel() {

    val notice: StateFlow<LeavePlanNotice?> = repository.observeOverview()
        .map(LeavePlanNotices::of)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun onResume() {
        viewModelScope.launch { repository.refresh() }
    }
}

/** On the home (drivers) and the attendance screen (office): shown only when the employee has something to do. */
@Composable
fun LeavePlanHomeBanner(onOpen: () -> Unit, viewModel: LeavePlanHomeViewModel = hiltViewModel()) {
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }
    notice?.let { LeavePlanNoticeCard(it, onOpen) }
}

@Composable
fun LeavePlanNoticeCard(notice: LeavePlanNotice, onOpen: () -> Unit) {
    when (notice) {
        is LeavePlanNotice.ChangesRequested -> StatusBanner(
            message = pluralStringResource(R.plurals.leave_banner_changes, notice.count, notice.count),
            icon = Icons.Filled.EditCalendar,
            tone = StatusTone.Warning,
            actionLabel = stringResource(R.string.leave_banner_open),
            onAction = onOpen,
            modifier = Modifier.testTag("leave_banner"),
        )
        is LeavePlanNotice.EnterDates -> StatusBanner(
            message = stringResource(R.string.leave_banner_enter, notice.year, DriverFormats.date(notice.deadline, currentLocale())),
            icon = Icons.Filled.CalendarMonth,
            tone = StatusTone.Info,
            actionLabel = stringResource(R.string.leave_banner_open),
            onAction = onOpen,
            modifier = Modifier.testTag("leave_banner"),
        )
    }
}
