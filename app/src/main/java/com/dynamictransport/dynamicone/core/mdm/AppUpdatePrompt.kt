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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.common.AppLogger
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * docs/29 §5.4: a device that is not device owner cannot install its own update, so the system's installer asks the
 * driver. The driver sees one notification that stays until the question is answered; a tap opens the question.
 * Nothing opens by itself: the driver may be driving.
 */
@Singleton
class AndroidAppUpdatePrompt @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alerts: DeviceAlerts,
    private val logger: AppLogger,
) : AppUpdatePrompt {

    private val manager = NotificationManagerCompat.from(context)
    private val lock = Any()

    /** The installer's question for the session that waits now; gone with the process. */
    private var confirm: Intent? = null

    /** The driver tapped while no question was at hand (the process had died): the next one opens at once. */
    private var openUntilElapsedMillis = 0L

    @SuppressLint("MissingPermission") // canNotify() checks the permission right before posting.
    override fun show(commandId: String, confirm: Intent) {
        val openNow = synchronized(lock) {
            this.confirm = confirm
            (SystemClock.elapsedRealtime() < openUntilElapsedMillis).also { openUntilElapsedMillis = 0 }
        }
        if (canNotify()) {
            alerts.ensureChannels()
            manager.notify(NOTIFICATION_ID, notification())
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // No notification can be shown, and before Android 10 the question may open from the background:
            // otherwise the driver would never see the update.
            open()
            return
        }
        if (openNow) open()
    }

    override fun dismiss() {
        synchronized(lock) { confirm = null }
        manager.cancel(NOTIFICATION_ID)
    }

    /**
     * Opens the installer's question.
     * @return false when there is none in this process.
     */
    fun open(): Boolean {
        val question = synchronized(lock) { confirm } ?: return false
        return try {
            context.startActivity(Intent(question).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: ActivityNotFoundException) {
            logger.warn("app update question", e)
            false
        } catch (e: SecurityException) {
            logger.warn("app update question", e)
            false
        }
    }

    /** The driver tapped the notification of a process that is gone: the question opens as soon as it is back. */
    fun openWhenReady() {
        synchronized(lock) { openUntilElapsedMillis = SystemClock.elapsedRealtime() + OPEN_WHEN_READY_MILLIS }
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
    }
}

/**
 * The tap on the "update ready" notification (docs/29 §5.4). It has no screen of its own: it opens the system
 * installer's question, or asks for a check-in that brings the question back when the process that had it is gone.
 */
@AndroidEntryPoint
class AppUpdateConfirmActivity : ComponentActivity() {

    @Inject
    lateinit var prompt: AndroidAppUpdatePrompt

    @Inject
    lateinit var scheduler: DeviceCheckInScheduler

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!prompt.open()) {
            prompt.openWhenReady()
            scheduler.requestCheckIn()
        }
        finish()
    }
}
