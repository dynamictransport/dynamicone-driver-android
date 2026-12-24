package com.dynamictransport.dynamicone.core.mdm

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.EnrollmentCode
import com.dynamictransport.dynamicone.domain.repository.AppInfo
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the office's QR code hands to the app while Android sets the phone up (docs/29 §10): the admin extras bundle
 * of the provisioning intent.
 */
object ProvisioningExtras {
    /** The one-time enrolment code of docs/29 §3.1; the phone enrols with it by itself. */
    const val ENROLLMENT_CODE = "enrollmentCode"

    /** Null when the intent carries no usable code: the phone is then enrolled by hand, as before. */
    fun enrollmentCode(intent: Intent?): String? = enrollmentCode(adminExtras(intent)?.getString(ENROLLMENT_CODE))

    fun enrollmentCode(raw: String?): String? = raw?.let(EnrollmentCode::normalize)

    fun adminExtras(intent: Intent?): PersistableBundle? {
        intent ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        }
    }
}

/**
 * The enrolment code a QR set-up brought, until the phone is enrolled with it. Kept in the device management file:
 * the set-up wizard may end the app's process before the server answered.
 */
@Singleton
class PendingEnrollmentStore @Inject constructor(
    @param:DeviceManagementDataStore private val dataStore: DataStore<Preferences>,
) {
    data class Pending(val code: String, val since: Instant)

    suspend fun read(): Pending? {
        val preferences = dataStore.data.first()
        val code = preferences[CODE] ?: return null
        return Pending(code, Instant.ofEpochMilli(preferences[SINCE] ?: 0L))
    }

    suspend fun write(code: String, at: Instant) {
        dataStore.edit {
            it[CODE] = code
            it[SINCE] = at.toEpochMilli()
        }
    }

    suspend fun clear() {
        dataStore.edit {
            it.remove(CODE)
            it.remove(SINCE)
        }
    }

    private companion object {
        val CODE = stringPreferencesKey("pending_enrollment_code")
        val SINCE = longPreferencesKey("pending_enrollment_since")
    }
}

/** Tries the pending enrolment again when the phone has a network. */
fun interface ProvisioningEnrollScheduler {
    fun schedule()
}

enum class ProvisioningEnrollOutcome {
    /** No code is waiting. */
    NONE,
    ENROLLED,

    /** No answer from the server yet: the code is kept and tried again. */
    WAITING,

    /** The server refused the code or it is too old: the phone is enrolled by hand (docs/29 §3.1). */
    GIVEN_UP,
}

/**
 * Enrols a phone that was set up with the office's QR code (docs/29 §10), without anybody typing the code. The same
 * enrolment as by hand; only where the code comes from differs.
 */
@Singleton
class ProvisioningEnrollment @Inject constructor(
    private val store: PendingEnrollmentStore,
    private val repository: DeviceManagementRepository,
    private val scheduler: ProvisioningEnrollScheduler,
    private val appInfo: AppInfo,
    private val clock: Clock,
    private val logger: AppLogger,
) {
    /** Remembers the code of a set-up; false when [rawCode] is not a code or device management is off. */
    suspend fun accept(rawCode: String?): Boolean {
        if (!appInfo.isDeviceManagementEnabled) return false
        val code = ProvisioningExtras.enrollmentCode(rawCode) ?: return false
        store.write(code, clock.instant())
        logger.event("device_provisioning_code")
        return true
    }

    suspend fun hasPending(): Boolean = store.read() != null

    /**
     * One attempt. While the outcome is [ProvisioningEnrollOutcome.WAITING] the worker is asked to try again, unless
     * the caller is that worker ([fromWorker]) and retries by itself.
     */
    suspend fun enroll(fromWorker: Boolean = false): ProvisioningEnrollOutcome {
        val pending = store.read() ?: return ProvisioningEnrollOutcome.NONE
        if (repository.isEnrolled()) {
            store.clear()
            return ProvisioningEnrollOutcome.ENROLLED
        }
        if (Duration.between(pending.since, clock.instant()) > CODE_LIFETIME) {
            store.clear()
            logger.event("device_provisioning_expired")
            return ProvisioningEnrollOutcome.GIVEN_UP
        }
        return when (repository.enroll(pending.code)) {
            EnrollResult.ENROLLED -> {
                store.clear()
                ProvisioningEnrollOutcome.ENROLLED
            }
            EnrollResult.INVALID_CODE -> {
                store.clear()
                logger.event("device_provisioning_refused")
                ProvisioningEnrollOutcome.GIVEN_UP
            }
            EnrollResult.OFFLINE, EnrollResult.FAILED -> {
                if (!fromWorker) scheduler.schedule()
                ProvisioningEnrollOutcome.WAITING
            }
        }
    }

    private companion object {
        /** The server keeps a code for 60 minutes (docs/29 §3.1); after that asking again is pointless. */
        val CODE_LIFETIME: Duration = Duration.ofMinutes(60)
    }
}

@Singleton
class WorkManagerProvisioningEnrollScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : ProvisioningEnrollScheduler {

    override fun schedule() {
        val request = OneTimeWorkRequestBuilder<ProvisioningEnrollWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val WORK_NAME = "device-provisioning-enrol"
        const val BACKOFF_SECONDS = 30L
    }
}

@HiltWorker
class ProvisioningEnrollWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val enrollment: ProvisioningEnrollment,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        if (enrollment.enroll(fromWorker = true) == ProvisioningEnrollOutcome.WAITING) Result.retry() else Result.success()
}
