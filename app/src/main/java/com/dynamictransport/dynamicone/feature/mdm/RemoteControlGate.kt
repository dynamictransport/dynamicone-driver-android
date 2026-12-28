package com.dynamictransport.dynamicone.feature.mdm

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.component.PrimaryActionButton
import com.dynamictransport.dynamicone.core.design.component.SecondaryActionButton
import com.dynamictransport.dynamicone.core.design.layout.readableWidth
import com.dynamictransport.dynamicone.core.design.theme.Dimens
import com.dynamictransport.dynamicone.core.design.theme.DriverTheme
import com.dynamictransport.dynamicone.core.remote.RemoteControlGate
import com.dynamictransport.dynamicone.core.remote.RemoteControlGuard
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class RemoteControlGateViewModel @Inject constructor(private val guard: RemoteControlGuard) : ViewModel() {
    val gate: StateFlow<RemoteControlGate> = guard.gate

    fun refresh() = guard.refresh()

    /** @return false when the system settings have to be opened. */
    fun onTurnOn(): Boolean = guard.onTurnOn()

    fun onPostpone() = guard.onPostpone()
}

/**
 * Lies over the whole app while an enrolled device has remote help switched off (docs/29 §4.3). The app below keeps
 * its place and is back the moment the service is on.
 */
@Composable
fun RemoteControlGateHost(viewModel: RemoteControlGateViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    val gate by viewModel.gate.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize()) {
        content()
        if (gate.visible) {
            // Back leaves nothing: the step is not skipped with it.
            BackHandler { }
            RemoteControlGateScreen(
                canPostpone = gate.canPostpone,
                onTurnOn = { if (!viewModel.onTurnOn()) openAccessibilitySettings(context) },
                onPostpone = viewModel::onPostpone,
            )
        }
    }
}

/**
 * The languages of the phone itself. The app can run in another one (docs/30), and the system settings name the
 * service in the phone's language, not in the app's.
 */
internal fun systemLocales(context: Context): LocaleListCompat {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.getSystemService(LocaleManager::class.java)?.systemLocales?.let { return LocaleListCompat.wrap(it) }
    }
    // Before Android 13 the app's own language is laid over the activity only; the system's resources keep the phone's.
    return ConfigurationCompat.getLocales(Resources.getSystem().configuration)
}

/** A text of the app as the system shows it for [locales], whatever language the app itself runs in. */
internal fun stringFor(context: Context, locales: LocaleListCompat, @StringRes id: Int): String {
    if (locales.isEmpty) return context.getString(id)
    val configuration = Configuration(context.resources.configuration)
    ConfigurationCompat.setLocales(configuration, locales)
    return context.createConfigurationContext(configuration).getString(id)
}

/** [serviceName]: the service as the system's accessibility settings list it; the phone's language by default. */
@Composable
fun RemoteControlGateScreen(canPostpone: Boolean, onTurnOn: () -> Unit, onPostpone: () -> Unit, serviceName: String? = null) {
    val context = LocalContext.current
    val listedAs = serviceName ?: remember(context) { stringFor(context, systemLocales(context), R.string.remote_control_service_label) }
    // A surface takes the touches, so nothing of the app below can be reached.
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("remote_control_gate"),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.ScreenPadding, vertical = 24.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.TouchApp,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp),
            )
            Text(
                text = stringResource(R.string.mdm_gate_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.mdm_gate_body, listedAs),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.mdm_accessibility_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = DriverTheme.colors.muted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.size(4.dp))
            PrimaryActionButton(
                text = stringResource(R.string.mdm_accessibility_open),
                onClick = onTurnOn,
                icon = Icons.Filled.TouchApp,
                modifier = Modifier.testTag(PRIMARY_ACTION_TAG),
            )
            if (canPostpone) {
                SecondaryActionButton(
                    text = stringResource(R.string.mdm_gate_later),
                    onClick = onPostpone,
                    modifier = Modifier.testTag("remote_control_gate_later"),
                )
            }
        }
    }
}
