package com.dynamictransport.dynamicone.core.mdm

import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.RemoteException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** The mobile data quota of docs/29 §6.2 as plain arithmetic. */
object MobileDataRule {
    const val BYTES_PER_MB = 1_048_576L

    /** Whole megabytes, rounded down. */
    fun megabytes(bytes: Long): Long = bytes.coerceAtLeast(0) / BYTES_PER_MB

    /** `dataPeriodStart` as epoch milliseconds, or null when it is missing or not an ISO-8601 offset date-time. */
    fun periodStartMillis(dataPeriodStart: String?): Long? = try {
        dataPeriodStart?.let { OffsetDateTime.parse(it.trim()).toInstant().toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

    /**
     * Restricted when the office says so, or when the period's usage reached the limit. A usage the phone could not
     * read ([usedBytes] null) never restricts by itself.
     */
    fun isRestricted(restrictMobileData: Boolean, limitMb: Long?, usedBytes: Long?): Boolean =
        restrictMobileData || (limitMb != null && usedBytes != null && megabytes(usedBytes) >= limitMb)

    /**
     * The apps that lose mobile data: every app the driver can open, except this app (it must reach the office) and
     * the office's allowed list. Sorted, so the same set is always the same list.
     */
    fun disabledPackages(
        restricted: Boolean,
        launcherPackages: Collection<String>,
        ownPackage: String,
        allowedPackages: Collection<String>,
    ): List<String> = if (!restricted) emptyList() else (launcherPackages.toSet() - ownPackage - allowedPackages.toSet()).sorted()
}

/** Bytes received and sent over mobile networks (docs/29 §6.2). */
fun interface MobileDataUsage {
    /** Null when the phone does not tell. */
    fun bytesBetween(startMillis: Long, endMillis: Long): Long?
}

@Singleton
class AndroidMobileDataUsage @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : MobileDataUsage {

    /** A device owner may read the device summary without the usage-access permission. */
    @Suppress("DEPRECATION") // TYPE_MOBILE is still what NetworkStatsManager takes.
    override fun bytesBetween(startMillis: Long, endMillis: Long): Long? {
        // A period that starts in the future (wrong clock) has no usage yet.
        if (startMillis >= endMillis) return 0L
        return try {
            context.getSystemService(NetworkStatsManager::class.java)
                ?.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, startMillis, endMillis)
                ?.let { it.rxBytes + it.txBytes }
        } catch (_: SecurityException) {
            null
        } catch (_: RemoteException) {
            null
        }
    }
}

/** The apps on the phone the mobile data restriction is about (docs/29 §6.2). */
interface InstalledApps {
    val ownPackage: String

    /** Every installed package with a launcher activity. */
    fun launcherPackages(): Set<String>
}

@Singleton
class AndroidInstalledApps @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : InstalledApps {

    override val ownPackage: String get() = context.packageName

    /** Visible through the launcher `<queries>` entry of the manifest. */
    override fun launcherPackages(): Set<String> =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .mapNotNullTo(mutableSetOf()) { it.activityInfo?.packageName }
}
