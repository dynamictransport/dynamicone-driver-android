package com.dynamictransport.dynamicone.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.dynamictransport.dynamicone.app.navigation.DynamicOneApp
import com.dynamictransport.dynamicone.core.alarm.RestAlarmController
import com.dynamictransport.dynamicone.core.alarm.RestAlarmIntents.rest
import com.dynamictransport.dynamicone.core.design.layout.applyScreenOrientationPolicy
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.core.push.NotificationNavigation
import com.dynamictransport.dynamicone.feature.mdm.RemoteControlGateHost
import com.dynamictransport.dynamicone.feature.snapshot.SnapshotCaptureHost
import com.dynamictransport.dynamicone.domain.model.SessionState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    private val appViewModel: AppViewModel by viewModels()

    @Inject
    lateinit var notificationNavigation: NotificationNavigation

    @Inject
    lateinit var restAlarm: RestAlarmController

    @Inject
    lateinit var appLanguage: AppLanguageController

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        // AppCompat reads the per-app language only once an activity exists (docs/30).
        appLanguage.start()
        // Phones stay upright; tablets turn freely (mounted landscape in the truck).
        applyScreenOrientationPolicy()
        // Short splash: only until the local session check is done (no network wait).
        splashScreen.setKeepOnScreenCondition { appViewModel.sessionState.value is SessionState.Loading }
        enableEdgeToEdge()
        // A tapped notification opens its conversation; a recreated activity does not open it again.
        if (savedInstanceState == null) handle(intent)
        setContent {
            DynamicOneTheme {
                // An enrolled device keeps remote help on (docs/29 §4.3); nothing to show otherwise.
                RemoteControlGateHost { DynamicOneApp(appViewModel) }
                // Takes the planner's road photo over whatever screen is open (docs/24); nothing to show otherwise.
                SnapshotCaptureHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        // The driver answered the wake-up alarm by opening the shift start: the ringing stops.
        if (notificationNavigation.handle(intent)) lifecycleScope.launch { restAlarm.stop(intent?.rest()) }
    }
}
