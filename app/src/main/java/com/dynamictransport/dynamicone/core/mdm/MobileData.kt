package com.dynamictransport.dynamicone.core.mdm

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.RemoteException
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.TetheringQuotaReasons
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

/** The hotspot's share of the data allowance (docs/29 §17) as plain arithmetic. */
object TetheringQuotaRule {
    /**
     * Which limit keeps the hotspot off, or null when none does. The SIM has two allowances: one for its own country
     * and one for abroad. At home the usage at home counts ([usedBytes] without [roamingBytes]), abroad
     * ([roamingNow]) the usage abroad; so a phone that used up one of them gets its hotspot back across the border.
     * A figure the phone could not read (null) never blocks by itself; a usage abroad it could not read counts as
     * used at home.
     */
    fun block(
        limitMb: Long?,
        usedBytes: Long?,
        roamingLimitMb: Long?,
        roamingBytes: Long?,
        roamingNow: Boolean?,
    ): String? = if (roamingNow == true) {
        TetheringQuotaReasons.ROAMING.takeIf { roamingLimitMb != null && roamingBytes != null && MobileDataRule.megabytes(roamingBytes) >= roamingLimitMb }
    } else {
        TetheringQuotaReasons.HOME.takeIf { limitMb != null && usedBytes != null && MobileDataRule.megabytes(usedBytes - (roamingBytes ?: 0L)) >= limitMb }
    }
}

/** Mobile data abroad (docs/29 §17). */
interface MobileRoaming {
    /** Bytes received and sent while roaming; null when the phone does not tell. */
    fun bytesBetween(startMillis: Long, endMillis: Long): Long?

    /** Whether the SIM that carries the data is on a foreign network now; null on a device without telephony. */
    fun isRoamingNow(): Boolean?
}

@Singleton
class AndroidMobileRoaming @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : MobileRoaming {

    /**
     * The per-app summary is the one Android keeps apart by roaming; the hotspot's traffic is in it under its own
     * entry. A device owner may read it without the usage-access permission.
     */
    @Suppress("DEPRECATION") // TYPE_MOBILE is still what NetworkStatsManager takes.
    override fun bytesBetween(startMillis: Long, endMillis: Long): Long? {
        if (startMillis >= endMillis) return 0L
        return try {
            val stats = context.getSystemService(NetworkStatsManager::class.java)
                ?.querySummary(ConnectivityManager.TYPE_MOBILE, null, startMillis, endMillis)
                ?: return null
            try {
                val bucket = NetworkStats.Bucket()
                var bytes = 0L
                while (stats.hasNextBucket()) {
                    if (stats.getNextBucket(bucket) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && bucket.roaming == NetworkStats.Bucket.ROAMING_YES) bytes += bucket.rxBytes + bucket.txBytes
                }
                bytes
            } finally {
                stats.close()
            }
        } catch (_: SecurityException) {
            null
        } catch (_: RemoteException) {
            null
        }
    }

    override fun isRoamingNow(): Boolean? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
        // Android 6 cannot ask for the data SIM alone.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return telephony.isNetworkRoaming
        val dataSim = SubscriptionManager.getDefaultDataSubscriptionId()
        val forData = if (dataSim != SubscriptionManager.INVALID_SUBSCRIPTION_ID) telephony.createForSubscriptionId(dataSim) else telephony
        return forData.isNetworkRoaming
    }
}

/** Tells the driver why the hotspot went off (docs/29 §17). */
fun interface TetheringQuotaNotice {
    /** [reason] is one of [TetheringQuotaReasons]. */
    fun show(reason: String)
}

@Singleton
class AndroidTetheringQuotaNotice @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alerts: DeviceAlerts,
) : TetheringQuotaNotice {

    /** One notification, whatever the reason: a newer one replaces the older. */
    override fun show(reason: String) {
        val body = if (reason == TetheringQuotaReasons.ROAMING) R.string.mdm_hotspot_quota_roaming else R.string.mdm_hotspot_quota_home
        alerts.showMessage(NOTIFICATION_TAG, context.getString(R.string.mdm_hotspot_quota_title), context.getString(body))
    }

    private companion object {
        const val NOTIFICATION_TAG = "hotspot-quota"
    }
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
