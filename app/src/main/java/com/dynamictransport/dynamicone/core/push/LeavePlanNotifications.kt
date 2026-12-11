package com.dynamictransport.dynamicone.core.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The approver decided a leave request, or HR reminds the employee to enter the year's dates (docs/31 §5). */
const val TYPE_LEAVE_PLAN = "leave.plan"
const val EXTRA_LEAVE_EVENT = "event"

/** The tag the backend's system notification uses too, so the app replaces it instead of showing it twice. */
fun leavePlanTag(requestId: String?): String = "leave-plan-${requestId?.takeIf { it.isNotBlank() } ?: "reminder"}"

enum class LeavePlanNotice(val wireName: String) {
    APPROVED("Approved"),
    CHANGES_REQUESTED("ChangesRequested"),
    REJECTED("Rejected"),
    REMINDER("Reminder"),
    ;

    companion object {
        fun fromWire(value: String?): LeavePlanNotice? = entries.firstOrNull { it.wireName == value }
    }
}

interface LeavePlanNotifier {
    fun ensureChannel()

    fun show(requestId: String?, notice: LeavePlanNotice)
}

@Singleton
class AndroidLeavePlanNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : LeavePlanNotifier {

    private val manager = NotificationManagerCompat.from(context)

    override fun ensureChannel() {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.notification_channel_leave_plans))
                .build(),
        )
    }

    @SuppressLint("MissingPermission") // canNotify() checks the permission right before posting.
    override fun show(requestId: String?, notice: LeavePlanNotice) {
        if (!canNotify()) return
        val (title, body) = when (notice) {
            LeavePlanNotice.APPROVED -> R.string.push_leave_plan_approved_title to R.string.push_leave_plan_approved_body
            LeavePlanNotice.CHANGES_REQUESTED -> R.string.push_leave_plan_changes_requested_title to R.string.push_leave_plan_changes_requested_body
            LeavePlanNotice.REJECTED -> R.string.push_leave_plan_rejected_title to R.string.push_leave_plan_rejected_body
            LeavePlanNotice.REMINDER -> R.string.push_leave_plan_reminder_title to R.string.push_leave_plan_reminder_body
        }
        // The same texts as the backend's system notification: no dates, reason or note on the lock screen.
        val posted = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(title))
            .setContentText(context.getString(body))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openLeavePlans(requestId))
            .build()
        manager.notify(leavePlanTag(requestId), AndroidMessageNotifier.NOTIFICATION_ID, posted)
    }

    private fun canNotify(): Boolean = manager.areNotificationsEnabled() &&
        (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )

    private fun openLeavePlans(requestId: String?): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(context.packageName)
        val intent = launch
            .putExtra(EXTRA_TYPE, TYPE_LEAVE_PLAN)
            .putExtra(EXTRA_REQUEST_ID, requestId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            leavePlanTag(requestId).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        /** Also the `channel_id` of the backend's push (docs/31 §5). */
        const val CHANNEL_ID = "leave_plans"
    }
}

/** A push only says that something changed (docs/06): the list is read again, then the employee is told. */
@Singleton
class LeavePlanSignalHandler @Inject constructor(
    private val repository: LeavePlanRepository,
    private val notifier: LeavePlanNotifier,
) {
    suspend fun onSignal(requestId: String?, event: String?) {
        repository.refresh()
        LeavePlanNotice.fromWire(event)?.let { notifier.show(requestId, it) }
    }
}
