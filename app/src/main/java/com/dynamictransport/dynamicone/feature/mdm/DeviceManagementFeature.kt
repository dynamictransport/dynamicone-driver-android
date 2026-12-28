package com.dynamictransport.dynamicone.feature.mdm

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhonelinkSetup
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.DriverTopBar
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SectionCard
import com.dynamictransport.dynamicone.core.design.component.StatusTone
import com.dynamictransport.dynamicone.core.design.component.toneContainer
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.core.mdm.DevicePolicyController
import com.dynamictransport.dynamicone.core.mdm.GoogleAccountAdder
import com.dynamictransport.dynamicone.core.mdm.PhoneAppCatalog
import com.dynamictransport.dynamicone.core.remote.RemoteControlAccess
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.EnrollmentCode
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import com.dynamictransport.dynamicone.feature.common.DriverFormats
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.common.SingleFlight
import com.dynamictransport.dynamicone.feature.common.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.Instant
import javax.inject.Inject

/** An app of the set-up that a person opens once to finish it (docs/29 §13.3). */
data class SetupAppUi(val packageName: String, val label: String, val installed: Boolean)

/** The set-up steps that need a person (docs/29 §13.3). */
data class PhoneSetupUi(
    val expectedGoogleAccount: String?,
    val addedGoogleAccount: String?,
    val apps: List<SetupAppUi>,
) {
    /** The Google step is shown when the office expects an account or one was added here. */
    val hasGoogleStep: Boolean get() = expectedGoogleAccount != null || addedGoogleAccount != null
}

data class DeviceManagementUiState(
    val enrolled: Boolean = false,
    val deviceOwner: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    /** False on a device whose Android cannot perform the office's touches (before Android 7). */
    val remoteTouchSupported: Boolean = true,
    val lastCheckInAt: Instant? = null,
    /** The office's policy has the phone send its position (docs/29 §6.4): the driver is told. */
    val locationShared: Boolean = false,
    /** Null: the office asks for no set-up steps, or the phone is not enrolled. */
    val setup: PhoneSetupUi? = null,
    val code: String = "",
    val busy: Boolean = false,
    @param:StringRes val error: Int? = null,
) {
    /** The whole code is typed (docs/29 §3.1: 8 characters, the dash does not count). */
    val canEnrol: Boolean get() = !busy && EnrollmentCode.normalize(code) != null
}

/** Device management (docs/29): enrolment with the office's code and the state of this phone. No account is needed. */
@HiltViewModel
class DeviceManagementViewModel @Inject constructor(
    private val repository: DeviceManagementRepository,
    private val policy: DevicePolicyController,
    private val remoteControl: RemoteControlAccess,
    private val catalog: PhoneAppCatalog,
    private val googleAccounts: GoogleAccountAdder,
) : ViewModel() {

    private data class Form(val code: String = "", @param:StringRes val error: Int? = null)

    private data class Facts(
        val deviceOwner: Boolean = false,
        val accessibilityEnabled: Boolean = false,
        val remoteTouchSupported: Boolean = true,
        /** The apps with a home-screen icon on the phone, by package, with their names. */
        val installedApps: Map<String, String> = emptyMap(),
    )

    private val form = MutableStateFlow(Form())
    private val facts = MutableStateFlow(readFacts())
    private val singleFlight = SingleFlight()

    private data class Office(val enrolled: Boolean, val lastCheckInAt: Instant?, val locationShared: Boolean, val setup: PhoneSetup?)

    val uiState: StateFlow<DeviceManagementUiState> = combine(
        combine(repository.enrolled, repository.lastCheckInAt, repository.locationShared, repository.setup, ::Office),
        form,
        facts,
        singleFlight.busy,
    ) { office, form, facts, busy ->
        DeviceManagementUiState(
            enrolled = office.enrolled,
            deviceOwner = facts.deviceOwner,
            accessibilityEnabled = facts.accessibilityEnabled,
            remoteTouchSupported = facts.remoteTouchSupported,
            lastCheckInAt = office.lastCheckInAt,
            // Only a device owner sends its position, whatever the stored policy says.
            locationShared = office.enrolled && facts.deviceOwner && office.locationShared,
            setup = office.setup?.takeIf { office.enrolled }?.let { setup ->
                PhoneSetupUi(
                    expectedGoogleAccount = setup.expectedGoogleAccount,
                    addedGoogleAccount = setup.addedGoogleAccount,
                    apps = setup.apps.map { SetupAppUi(it, facts.installedApps[it] ?: it, installed = it in facts.installedApps) },
                )
            },
            code = form.code,
            busy = busy,
            error = form.error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceManagementUiState())

    fun onCodeChanged(value: String) = form.update { Form(code = value.uppercase().filter { it.isLetterOrDigit() || it == '-' }.take(MAX_CODE_INPUT)) }

    fun onEnrol() {
        val code = form.value.code
        if (EnrollmentCode.normalize(code) == null) {
            form.update { it.copy(error = R.string.mdm_error_code) }
            return
        }
        singleFlight.launch(viewModelScope) {
            form.update { it.copy(error = null) }
            val error = when (repository.enroll(code)) {
                EnrollResult.ENROLLED -> null
                EnrollResult.INVALID_CODE -> R.string.mdm_error_code
                EnrollResult.OFFLINE -> R.string.mdm_error_offline
                EnrollResult.FAILED -> R.string.mdm_error_failed
            }
            form.update { if (error == null) Form() else it.copy(error = error) }
            refresh()
        }
    }

    fun onCheckInNow() {
        singleFlight.launch(viewModelScope) {
            val error = when (repository.checkIn()) {
                CheckInResult.OFFLINE -> R.string.mdm_error_offline
                CheckInResult.FAILED -> R.string.mdm_error_failed
                else -> null
            }
            form.update { it.copy(error = error) }
            refresh()
        }
    }

    /**
     * The service is switched on by the app itself where the phone allows it (docs/29 §4.2).
     * @return false when the driver has to do it in the system settings.
     */
    fun onEnableAccessibility(): Boolean {
        val enabled = remoteControl.selfEnable()
        refresh()
        return enabled
    }

    /**
     * The Google account step (docs/29 §13.3). [add] opens the system's screens with the adder it is given and returns
     * the name of the added account; the password is typed there and never reaches the app.
     */
    fun onAddGoogleAccount(add: suspend (GoogleAccountAdder) -> String?) {
        singleFlight.launch(viewModelScope) {
            add(googleAccounts)?.let { repository.onGoogleAccountAdded(it) }
            refresh()
        }
    }

    /** Back from the system settings: read what is switched on now. */
    fun refresh() {
        facts.value = readFacts()
    }

    private fun readFacts() = Facts(
        deviceOwner = policy.isDeviceOwner,
        accessibilityEnabled = remoteControl.isEnabled,
        remoteTouchSupported = remoteControl.isSupported,
        installedApps = try {
            catalog.launcherApps(emptySet()).associate { it.packageName to it.label.trim().ifEmpty { it.packageName } }
        } catch (_: RuntimeException) {
            // A vendor's package manager that refuses: the steps are shown as not installed yet.
            emptyMap()
        },
    )

    private companion object {
        const val MAX_CODE_INPUT = 12
    }
}

@Composable
fun DeviceManagementRoute(onBack: () -> Unit, viewModel: DeviceManagementViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    DeviceManagementScreen(
        state = state,
        onBack = onBack,
        onCodeChanged = viewModel::onCodeChanged,
        onEnrol = viewModel::onEnrol,
        onCheckInNow = viewModel::onCheckInNow,
        onEnableAccessibility = { if (!viewModel.onEnableAccessibility()) openAccessibilitySettings(context) },
        onAddGoogleAccount = { context.findActivity()?.let { activity -> viewModel.onAddGoogleAccount { it.add(activity) } } },
        onOpenApp = { openApp(context, it) },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** docs/29 §13.3: the app's own first screen, where its set-up is finished by hand. */
private fun openApp(context: Context, packageName: String) {
    val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Removed or hidden meanwhile: the row is right again after the next look.
    }
}

internal fun openAccessibilitySettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // A phone without that settings screen: the office switches the service on over adb.
    }
}

@Composable
fun DeviceManagementScreen(
    state: DeviceManagementUiState,
    onBack: () -> Unit,
    onCodeChanged: (String) -> Unit,
    onEnrol: () -> Unit,
    onCheckInNow: () -> Unit,
    onEnableAccessibility: () -> Unit,
    onAddGoogleAccount: () -> Unit = {},
    onOpenApp: (String) -> Unit = {},
) {
    val locale = currentLocale()
    Scaffold(
        topBar = {
            DriverTopBar(
                title = stringResource(R.string.mdm_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.common_back),
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
        ) {
            Text(stringResource(R.string.mdm_intro), style = MaterialTheme.typography.bodyLarge)
            SectionCard(modifier = Modifier.testTag("mdm_status")) {
                Text(stringResource(R.string.mdm_status_title), style = MaterialTheme.typography.titleMedium)
                StateRow(
                    label = stringResource(R.string.mdm_status_enrolled),
                    value = stringResource(if (state.enrolled) R.string.mdm_status_enrolled_yes else R.string.mdm_status_enrolled_no),
                    ok = state.enrolled,
                    tag = "mdm_enrolled",
                )
                StateRow(
                    label = stringResource(R.string.mdm_status_owner),
                    value = stringResource(if (state.deviceOwner) R.string.mdm_status_owner_yes else R.string.mdm_status_owner_no),
                    ok = state.deviceOwner,
                    tag = "mdm_owner",
                )
                StateRow(
                    label = stringResource(R.string.mdm_status_accessibility),
                    value = stringResource(if (state.accessibilityEnabled) R.string.mdm_status_on else R.string.mdm_status_off),
                    ok = state.accessibilityEnabled,
                    tag = "mdm_accessibility",
                )
                if (state.locationShared) {
                    StateRow(
                        label = stringResource(R.string.mdm_status_location),
                        value = stringResource(R.string.mdm_status_location_shared),
                        ok = false,
                        tag = "mdm_location",
                    )
                }
                if (state.enrolled) {
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = state.lastCheckInAt
                            ?.let { stringResource(R.string.mdm_last_check_in, DriverFormats.dayTime(it, locale)) }
                            ?: stringResource(R.string.mdm_last_check_in_never),
                        style = MaterialTheme.typography.bodySmall,
                        color = DriverTheme.colors.muted,
                        modifier = Modifier.testTag("mdm_last_check_in"),
                    )
                }
            }
            state.error?.let {
                Text(
                    text = stringResource(it),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("mdm_error"),
                )
            }
            if (!state.enrolled) {
                SectionCard(modifier = Modifier.testTag("mdm_enrol")) {
                    Text(stringResource(R.string.mdm_enrol_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.mdm_enrol_hint), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                    Spacer(Modifier.size(8.dp))
                    OutlinedTextField(
                        value = state.code,
                        onValueChange = onCodeChanged,
                        label = { Text(stringResource(R.string.mdm_enrol_code)) },
                        singleLine = true,
                        enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (state.canEnrol) onEnrol() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mdm_code"),
                    )
                    Spacer(Modifier.size(12.dp))
                    PrimaryActionButton(
                        text = stringResource(R.string.mdm_enrol_submit),
                        onClick = onEnrol,
                        icon = Icons.Filled.PhonelinkSetup,
                        enabled = state.canEnrol,
                        loading = state.busy,
                        modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
                    )
                }
            } else {
                SecondaryActionButton(
                    text = stringResource(R.string.mdm_check_in_now),
                    onClick = onCheckInNow,
                    icon = Icons.Filled.Sync,
                    enabled = !state.busy,
                    modifier = Modifier.testTag("mdm_check_in_now"),
                )
            }
            state.setup?.let { setup -> PhoneSetupCard(setup, busy = state.busy, onAddGoogleAccount = onAddGoogleAccount, onOpenApp = onOpenApp) }
            if (!state.accessibilityEnabled && state.remoteTouchSupported) {
                SectionCard(modifier = Modifier.testTag("mdm_accessibility_card")) {
                    Text(stringResource(R.string.mdm_accessibility_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.mdm_accessibility_hint), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                    Spacer(Modifier.size(12.dp))
                    SecondaryActionButton(
                        text = stringResource(R.string.mdm_accessibility_open),
                        onClick = onEnableAccessibility,
                        icon = Icons.Filled.TouchApp,
                        modifier = Modifier.testTag("mdm_accessibility_open"),
                    )
                }
            }
        }
    }
}

/**
 * The steps of the phone's set-up that need a person (docs/29 §13.3). The apps come by themselves; the Google
 * account's password and an app's own sign-in are typed by hand.
 */
@Composable
private fun PhoneSetupCard(setup: PhoneSetupUi, busy: Boolean, onAddGoogleAccount: () -> Unit, onOpenApp: (String) -> Unit) {
    SectionCard(modifier = Modifier.testTag("mdm_setup")) {
        Text(stringResource(R.string.mdm_setup_title), style = MaterialTheme.typography.titleMedium)
        if (setup.hasGoogleStep) {
            val added = setup.addedGoogleAccount
            StateRow(
                label = stringResource(R.string.mdm_setup_google),
                value = when {
                    added != null -> stringResource(R.string.mdm_setup_google_added, added)
                    setup.expectedGoogleAccount != null -> stringResource(R.string.mdm_setup_google_expected, setup.expectedGoogleAccount)
                    else -> stringResource(R.string.mdm_setup_google_missing)
                },
                ok = added != null,
                tag = "mdm_setup_google",
            )
            if (added == null) {
                Text(stringResource(R.string.mdm_setup_google_hint), style = MaterialTheme.typography.bodyMedium, color = DriverTheme.colors.muted)
                Spacer(Modifier.size(8.dp))
                SecondaryActionButton(
                    text = stringResource(R.string.mdm_setup_google_add),
                    onClick = onAddGoogleAccount,
                    icon = Icons.Filled.AccountCircle,
                    enabled = !busy,
                    modifier = Modifier.testTag("mdm_setup_google_add"),
                )
            }
        }
        setup.apps.forEach { app ->
            StateRow(
                label = app.label,
                value = stringResource(if (app.installed) R.string.mdm_setup_app_installed else R.string.mdm_setup_app_missing),
                ok = app.installed,
                tag = "mdm_setup_app_${app.packageName}",
            )
            if (app.installed) {
                SecondaryActionButton(
                    text = stringResource(R.string.mdm_setup_app_open, app.label),
                    onClick = { onOpenApp(app.packageName) },
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    modifier = Modifier.testTag("mdm_setup_open_${app.packageName}"),
                )
            }
        }
    }
}

/** State by icon and words, never by colour alone. */
@Composable
private fun StateRow(label: String, value: String, ok: Boolean, tag: String) {
    val colors = toneContainer(if (ok) StatusTone.Positive else StatusTone.Info)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(tag),
    ) {
        Icon(
            imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.Info,
            contentDescription = null,
            tint = colors.content,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodySmall, color = DriverTheme.colors.muted)
        }
    }
}
