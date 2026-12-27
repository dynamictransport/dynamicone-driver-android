package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.ApplicationScope
import com.dynamictransport.dynamicone.domain.model.SimChanges
import com.dynamictransport.dynamicone.domain.model.SimEvent
import com.dynamictransport.dynamicone.domain.model.SimReport
import com.dynamictransport.dynamicone.domain.model.SimSlot
import com.dynamictransport.dynamicone.domain.model.SimStates
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementRepository
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The SIM slots as the phone sees them now (docs/29 §15.1). A slot the phone cannot tell about at this moment (it is
 * still starting, the card is being read) is left out; null when the device has no SIM slot at all.
 */
fun interface SimCardReader {
    fun read(): List<SimSlot>?
}

/** The SIM part of a check-in (docs/29 §15). */
interface SimReports {
    /** The slots and the changes no check-in has delivered yet; null from a device without a SIM slot. */
    suspend fun pending(): SimReport?

    /** The check-in with [report] reached the server: its changes are not sent again. */
    suspend fun onDelivered(report: SimReport?)

    object None : SimReports {
        override suspend fun pending(): SimReport? = null
        override suspend fun onDelivered(report: SimReport?) = Unit
    }
}

/** What the phone remembers about its SIM slots between two looks: the slots as last seen and the unsent changes. */
data class SimWatchState(val slots: List<SimSlot>, val events: List<SimEvent>)

/** The rule of docs/29 §15.2, without Android. */
object SimChangeRule {

    /** [seen] laid over [held]: a slot the phone cannot tell about now keeps what was last known of it. */
    fun merge(held: List<SimSlot>, seen: List<SimSlot>): List<SimSlot> {
        val bySlot = held.associateBy { it.slot } + seen.associateBy { it.slot }
        return bySlot.values.sortedBy { it.slot }
    }

    /** The changes from [held] to [now]. A slot seen for the first time is where the watch starts: no change. */
    fun changes(held: List<SimSlot>, now: List<SimSlot>, at: Instant, newId: () -> String): List<SimEvent> {
        val before = held.associateBy { it.slot }
        return now.mapNotNull { slot ->
            val old = before[slot.slot] ?: return@mapNotNull null
            val change = change(old, slot) ?: return@mapNotNull null
            SimEvent(newId(), slot.slot, change, at, slot.carrier, slot.iccid)
        }
    }

    private fun change(old: SimSlot, now: SimSlot): String? {
        val had = old.state != SimStates.ABSENT
        val has = now.state != SimStates.ABSENT
        return when {
            had && !has -> SimChanges.REMOVED
            !had && has -> SimChanges.INSERTED
            // Only the card's own number tells two cards apart: the operator's name also changes abroad.
            had && old.iccid != null && now.iccid != null && old.iccid != now.iccid -> SimChanges.CHANGED
            else -> null
        }
    }
}

/**
 * Watches the SIM slots of an enrolled device (docs/29 §15). A change is written down on the phone first and sent with
 * the next check-in that gets through: a phone without its SIM usually has no network to report with.
 */
@Singleton
class SimWatch internal constructor(
    private val reader: SimCardReader,
    private val state: DeviceManagementStateStore,
    private val clock: Clock,
    private val logger: AppLogger,
    private val newId: () -> String,
) : SimReports {

    @Inject
    constructor(reader: SimCardReader, state: DeviceManagementStateStore, clock: Clock, logger: AppLogger) :
        this(reader, state, clock, logger, { UUID.randomUUID().toString() })

    private val mutex = Mutex()

    /**
     * Looks at the slots and writes down what changed since the last look.
     * @return true when there is a new change for the office.
     */
    suspend fun observe(): Boolean = mutex.withLock { look() }

    override suspend fun pending(): SimReport? = mutex.withLock {
        look()
        state.simWatch()?.let { SimReport(it.slots, it.events) }
    }

    override suspend fun onDelivered(report: SimReport?) {
        val sent = report?.events?.mapTo(mutableSetOf()) { it.id }.orEmpty()
        if (sent.isEmpty()) return
        mutex.withLock {
            val held = state.simWatch() ?: return
            state.setSimWatch(held.copy(events = held.events.filterNot { it.id in sent }))
        }
    }

    private suspend fun look(): Boolean {
        val seen = try {
            reader.read()
        } catch (e: RuntimeException) {
            // A vendor's telephony service that refuses: reported, never fatal.
            logger.warn("sim read", e)
            null
        } ?: return false
        val held = state.simWatch()
        if (held == null) {
            // The first look is where the watch starts.
            if (seen.isNotEmpty()) state.setSimWatch(SimWatchState(seen, emptyList()))
            return false
        }
        val now = SimChangeRule.merge(held.slots, seen)
        if (now == held.slots) return false
        val changes = SimChangeRule.changes(held.slots, now, clock.instant(), newId)
        state.setSimWatch(SimWatchState(now, (held.events + changes).takeLast(MAX_PENDING_EVENTS)))
        changes.forEach { logger.event("device_sim", mapOf("slot" to it.slot.toString(), "change" to it.change)) }
        return changes.isNotEmpty()
    }

    companion object {
        /** A phone that stays offline for weeks keeps the newest changes. */
        const val MAX_PENDING_EVENTS = 50
    }
}

@Singleton
class AndroidSimCardReader @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : SimCardReader {

    override fun read(): List<SimSlot>? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
        val slots = slotCount(telephony)
        if (slots <= 0) return null
        val cards = cards()
        return (0 until slots).mapNotNull { slot ->
            val state = state(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) telephony.getSimState(slot) else TelephonyManager.SIM_STATE_UNKNOWN) ?: return@mapNotNull null
            if (state == SimStates.ABSENT) return@mapNotNull SimSlot(slot, state)
            val card = cards[slot]
            SimSlot(
                slot = slot,
                state = state,
                carrier = card?.carrierName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    // Without the permission only the phone's one card names its operator.
                    ?: telephony.simOperatorName?.trim()?.takeIf { slots == 1 && it.isNotEmpty() },
                iccid = card?.let(::iccid),
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun slotCount(telephony: TelephonyManager): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) telephony.activeModemCount else telephony.phoneCount

    /** Unknown and not-ready are what a slot shows while the phone starts or reads a card: not an answer yet. */
    private fun state(simState: Int): String? = when (simState) {
        TelephonyManager.SIM_STATE_ABSENT -> SimStates.ABSENT
        TelephonyManager.SIM_STATE_READY -> SimStates.PRESENT
        TelephonyManager.SIM_STATE_PIN_REQUIRED,
        TelephonyManager.SIM_STATE_PUK_REQUIRED,
        TelephonyManager.SIM_STATE_NETWORK_LOCKED,
        TelephonyManager.SIM_STATE_PERM_DISABLED,
        TelephonyManager.SIM_STATE_CARD_IO_ERROR,
        TelephonyManager.SIM_STATE_CARD_RESTRICTED,
        -> SimStates.LOCKED
        else -> null
    }

    /** The cards by slot. Needs READ_PHONE_STATE, which only a device owner gives itself ([DevicePolicyApplier]). */
    @SuppressLint("MissingPermission")
    private fun cards(): Map<Int, SubscriptionInfo> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyMap()
        return try {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty().associateBy { it.simSlotIndex }
        } catch (_: SecurityException) {
            emptyMap()
        }
    }

    /** Android gives the card's number to the device owner only; everybody else gets an empty text. */
    private fun iccid(card: SubscriptionInfo): String? = try {
        card.iccId?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: SecurityException) {
        null
    }
}

/**
 * The system says a SIM slot changed (docs/29 §15.3). The phone looks again once the slot has settled; a new change
 * asks for a check-in, which waits for a network.
 */
@AndroidEntryPoint
class SimStateReceiver : BroadcastReceiver() {

    @Inject
    lateinit var repository: DeviceManagementRepository

    @Inject
    lateinit var watch: SimWatch

    @Inject
    lateinit var scheduler: DeviceCheckInScheduler

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val pending = goAsync()
        scope.launch {
            try {
                if (!repository.isEnrolled()) return@launch
                // A slot goes through "unknown" and "not ready" while a card is taken out or read.
                delay(SETTLE_MILLIS)
                if (watch.observe()) scheduler.requestCheckIn()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** `TelephonyManager.ACTION_SIM_CARD_STATE_CHANGED` (API 29), the older broadcast, and the operator settings that are loaded again with every card. */
        val ACTIONS = setOf(
            "android.telephony.action.SIM_CARD_STATE_CHANGED",
            "android.intent.action.SIM_STATE_CHANGED",
            "android.telephony.action.CARRIER_CONFIG_CHANGED",
        )
        private const val SETTLE_MILLIS = 3_000L
    }
}
