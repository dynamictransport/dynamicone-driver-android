package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.core.design.layout.applyScreenOrientationPolicy
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * docs/29 §5.4: a device that is not device owner cannot install its own update, so the system's installer asks the
 * driver. The driver sees a full screen with one action ("Update now") and "Later"; after "Later" the screen comes
 * back every [REMIND_AFTER_MILLIS] while the update waits. One notification stays as well: it opens the same screen,
 * and it is all the driver gets where Android does not let the screen open from the background.
 */
@Singleton
class AndroidAppUpdatePrompt @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alerts: DeviceAlerts,
    private val logger: AppLogger,
    @param:ApplicationScope private val scope: CoroutineScope,
) : AppUpdatePrompt {

    private val manager = NotificationManagerCompat.from(context)
    private val lock = Any()

    /** The installer's question for the session that waits now; gone with the process. */
    private var confirm: Intent? = null

    /** The driver tapped while no question was at hand (the process had died): the next one opens at once. */
    private var openUntilElapsedMillis = 0L

    private var reminder: Job? = null

    private val _waiting = MutableStateFlow(false)

    /** An update waits for the driver in this process: the screen closes when it no longer does. */
    val waiting: StateFlow<Boolean> = _waiting.asStateFlow()

    @SuppressLint("MissingPermission") // canNotify() checks the permission right before posting.
    override fun show(commandId: String, confirm: Intent) {
        val openNow = synchronized(lock) {
            this.confirm = confirm
            reminder?.cancel()
            reminder = null
            (SystemClock.elapsedRealtime() < openUntilElapsedMillis).also { openUntilElapsedMillis = 0 }
        }
        _waiting.value = true
        if (canNotify()) {
            alerts.ensureChannels()
            manager.notify(NOTIFICATION_ID, notification())
        }
        // The driver already said "Update now" to a process that is gone: the installer's question, not ours again.
        if (openNow) open() else openScreen()
    }

    override fun dismiss() {
        synchronized(lock) {
            confirm = null
            reminder?.cancel()
            reminder = null
        }
        _waiting.value = false
        manager.cancel(NOTIFICATION_ID)
    }

    /**
     * Opens the installer's question.
     * @return false when there is none in this process.
     */
    fun open(): Boolean {
        val question = synchronized(lock) { confirm } ?: return false
        return start(Intent(question), "app update question")
    }

    /** The driver tapped the notification of a process that is gone: the question opens as soon as it is back. */
    fun openWhenReady() {
        synchronized(lock) { openUntilElapsedMillis = SystemClock.elapsedRealtime() + OPEN_WHEN_READY_MILLIS }
    }

    /** "Later": the screen comes back after [REMIND_AFTER_MILLIS] if the update still waits then. */
    fun later() {
        synchronized(lock) {
            if (confirm == null) return
            reminder?.cancel()
            reminder = scope.launch {
                delay(REMIND_AFTER_MILLIS)
                val waits = synchronized(lock) { confirm != null }
                if (waits) openScreen()
            }
        }
    }

    /** Before Android 10 this opens over whatever is on the screen; later only where Android allows it. */
    private fun openScreen() {
        start(Intent(context, AppUpdateConfirmActivity::class.java), "app update screen")
    }

    private fun start(intent: Intent, what: String): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        logger.warn(what, e)
        false
    } catch (e: SecurityException) {
        logger.warn(what, e)
        false
    }

    private fun notification() = NotificationCompat.Builder(context, AndroidDeviceAlerts.MESSAGE_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.mdm_update_ready_title))
        .setContentText(context.getString(R.string.mdm_update_ready_text))
        .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.mdm_update_ready_text)))
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(
                context,
                REQUEST_OPEN,
                Intent(context, AppUpdateConfirmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private fun canNotify(): Boolean = manager.areNotificationsEnabled() &&
        (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )

    companion object {
        const val NOTIFICATION_ID = 4_906
        private const val REQUEST_OPEN = 4_907
        private const val OPEN_WHEN_READY_MILLIS = 2 * 60 * 1000L

        /** How long "Later" keeps the screen away. */
        const val REMIND_AFTER_MILLIS = 30 * 60 * 1000L
    }
}

/**
 * The full-screen "Update ready" question (docs/29 §5.4). "Update now" opens the system installer's question;
 * "Later" closes the screen until the reminder. Opened by a process that no longer has the installer's question
 * (a tap on a notification that outlived it), it has no screen: it asks for a check-in that brings the question back.
 */
@AndroidEntryPoint
class AppUpdateConfirmActivity : ComponentActivity() {

    @Inject
    lateinit var prompt: AndroidAppUpdatePrompt

    @Inject
    lateinit var scheduler: DeviceCheckInScheduler

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!prompt.waiting.value) {
            prompt.openWhenReady()
            scheduler.requestCheckIn()
            finish()
            return
        }
        applyScreenOrientationPolicy()
        enableEdgeToEdge()
        setContent {
            DynamicOneTheme {
                AppUpdateReadyScreen(
                    onUpdateNow = {
                        if (!prompt.open()) {
                            prompt.openWhenReady()
                            scheduler.requestCheckIn()
                        }
                        finish()
                    },
                    onLater = ::later,
                )
            }
        }
        onBackPressedDispatcher.addCallback(this) { later() }
        // Installed, declined in the installer or timed out: nothing is left to ask.
        lifecycleScope.launch {
            prompt.waiting.collect { waits -> if (!waits) finish() }
        }
    }

    private fun later() {
        prompt.later()
        finish()
    }
}
