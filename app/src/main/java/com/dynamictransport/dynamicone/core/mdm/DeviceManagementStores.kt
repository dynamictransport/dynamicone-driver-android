package com.dynamictransport.dynamicone.core.mdm

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dynamictransport.dynamicone.core.network.DeviceAuthorizationSource
import com.dynamictransport.dynamicone.core.security.CryptoBox
import com.dynamictransport.dynamicone.domain.model.ConnectionOutage
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandStatus
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.DeviceSetup
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.domain.model.SimEvent
import com.dynamictransport.dynamicone.domain.model.SimSlot
import com.dynamictransport.dynamicone.domain.repository.RestAlarmSwitch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

/** The device management file: the encrypted credential and what the phone remembers between check-ins. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DeviceManagementDataStore

/**
 * `deviceId` and `deviceSecret` (docs/29 §2), encrypted with the Keystore key like the session tokens and kept in a
 * file of their own: signing out never touches it.
 */
@Singleton
class DeviceCredentialStore @Inject constructor(
    @param:DeviceManagementDataStore private val dataStore: DataStore<Preferences>,
    private val cryptoBox: CryptoBox,
) : DeviceAuthorizationSource {

    @Serializable
    private data class Stored(val deviceId: String, val deviceSecret: String)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    private var cached: DeviceCredential? = null

    val enrolled: Flow<Boolean> = dataStore.data.map { it[CREDENTIAL] != null }.distinctUntilChanged()

    suspend fun read(): DeviceCredential? {
        if (loaded) return cached
        val stored = dataStore.data.first()[CREDENTIAL]?.let { encrypted ->
            runCatching {
                val plain = cryptoBox.decrypt(Base64.getDecoder().decode(encrypted)).decodeToString()
                json.decodeFromString(Stored.serializer(), plain).let { DeviceCredential(it.deviceId, it.deviceSecret) }
            }.getOrNull()
        }
        synchronized(lock) {
            if (!loaded) {
                cached = stored
                loaded = true
            }
        }
        // A value the Keystore can no longer read is useless: the device enrols again with a new code.
        if (stored == null) dataStore.edit { it.remove(CREDENTIAL) }
        return cached
    }

    suspend fun write(credential: DeviceCredential) {
        val plain = json.encodeToString(Stored.serializer(), Stored(credential.deviceId, credential.deviceSecret)).encodeToByteArray()
        val encrypted = Base64.getEncoder().encodeToString(cryptoBox.encrypt(plain))
        synchronized(lock) {
            cached = credential
            loaded = true
        }
        dataStore.edit { it[CREDENTIAL] = encrypted }
    }

    suspend fun clear() {
        synchronized(lock) {
            cached = null
            loaded = true
        }
        dataStore.edit { it.remove(CREDENTIAL) }
    }

    /** Called from OkHttp threads only. */
    override fun currentAuthorization(): String? = (if (loaded) cached else runBlocking { read() })?.authorization

    private companion object {
        val CREDENTIAL = stringPreferencesKey("device_credential")
    }
}

/** The office's switch for the wake-up alarm, as the last policy set it (docs/29 §22). */
@Singleton
class PolicyRestAlarmSwitch @Inject constructor(private val state: DeviceManagementStateStore) : RestAlarmSwitch {
    override val enabled: Flow<Boolean> get() = state.restAlarm

    override suspend fun current(): Boolean = state.restAlarm()
}

/** What the phone remembers between check-ins; no credentials. */
@Singleton
class DeviceManagementStateStore @Inject constructor(
    @param:DeviceManagementDataStore private val dataStore: DataStore<Preferences>,
) {
    val lastCheckInAt: Flow<Instant?> = dataStore.data.map { it[LAST_CHECK_IN]?.let(Instant::ofEpochMilli) }.distinctUntilChanged()

    suspend fun setLastCheckIn(at: Instant) {
        dataStore.edit { it[LAST_CHECK_IN] = at.toEpochMilli() }
    }

    suspend fun checkInSeconds(): Long = (dataStore.data.first()[CHECK_IN_SECONDS] ?: MIN_CHECK_IN_SECONDS).coerceAtLeast(MIN_CHECK_IN_SECONDS)

    suspend fun setCheckInSeconds(seconds: Long) {
        dataStore.edit { it[CHECK_IN_SECONDS] = seconds.coerceAtLeast(MIN_CHECK_IN_SECONDS) }
    }

    suspend fun policyVersionApplied(): Int? = dataStore.data.first()[POLICY_VERSION]

    suspend fun setPolicyVersionApplied(version: Int) {
        dataStore.edit { it[POLICY_VERSION] = version }
    }

    /**
     * True while the push token of this phone is registered for a signed-in account. Only then must the token be
     * replaced at sign-out; a managed phone nobody is signed in to keeps its token for `device.command`.
     */
    suspend fun accountPushActive(): Boolean = dataStore.data.first()[ACCOUNT_PUSH_ACTIVE] ?: false

    suspend fun setAccountPushActive(active: Boolean) {
        dataStore.edit { it[ACCOUNT_PUSH_ACTIVE] = active }
    }

    /**
     * The push token the last check-in could read (docs/29 §3.2). A check-in that cannot read it now sends this one:
     * the server forgets the phone's token when a check-in carries none, and then no command reaches the phone before
     * its next check-in. An address, not a credential; never logged.
     */
    suspend fun lastPushToken(): String? = dataStore.data.first()[LAST_PUSH_TOKEN]

    suspend fun setLastPushToken(token: String) {
        if (dataStore.data.first()[LAST_PUSH_TOKEN] != token) dataStore.edit { it[LAST_PUSH_TOKEN] = token }
    }

    /** `dataPeriodStart` of the last policy the phone holds, as the server wrote it (docs/29 §6.5). */
    suspend fun dataPeriodStart(): String? = dataStore.data.first()[DATA_PERIOD_START]

    /** `trackLocation` of the last policy the phone holds (docs/29 §6.4). */
    suspend fun tracksLocation(): Boolean = dataStore.data.first()[TRACK_LOCATION] ?: false

    val locationShared: Flow<Boolean> = dataStore.data.map { it[TRACK_LOCATION] ?: false }.distinctUntilChanged()

    /** What the next check-in needs of the policy before the server's answer is there. */
    suspend fun setHeldPolicy(dataPeriodStart: String?, trackLocation: Boolean) {
        dataStore.edit {
            if (dataPeriodStart == null) it.remove(DATA_PERIOD_START) else it[DATA_PERIOD_START] = dataPeriodStart
            it[TRACK_LOCATION] = trackLocation
        }
    }

    /** `beaconScan` of the last policy the phone holds (docs/29 §9.1): the scan is started again after a restart. */
    suspend fun beaconScan(): Boolean = dataStore.data.first()[BEACON_SCAN] ?: false

    suspend fun setBeaconScan(enabled: Boolean) {
        if (beaconScan() != enabled) dataStore.edit { it[BEACON_SCAN] = enabled }
    }

    /**
     * `restAlarm` of the last policy the phone holds (docs/29 §22): the driver's wake-up alarm is on only while this
     * is true. Nothing stored (not enrolled, retired, an older server) = off.
     */
    val restAlarm: Flow<Boolean> = dataStore.data.map { it[REST_ALARM] ?: false }.distinctUntilChanged()

    suspend fun restAlarm(): Boolean = dataStore.data.first()[REST_ALARM] ?: false

    suspend fun setRestAlarm(enabled: Boolean) {
        if (restAlarm() != enabled) dataStore.edit { it[REST_ALARM] = enabled }
    }

    /**
     * `bluetoothOn` of the last policy the device holds (docs/29 §24): true = the app keeps Bluetooth on, false = the
     * office switched it off. Null (not enrolled, retired, no check-in yet) = the switch is left alone.
     */
    suspend fun bluetoothWanted(): Boolean? = dataStore.data.first()[BLUETOOTH_WANTED]

    suspend fun setBluetoothWanted(wanted: Boolean?) {
        if (bluetoothWanted() != wanted) dataStore.edit { if (wanted == null) it.remove(BLUETOOTH_WANTED) else it[BLUETOOTH_WANTED] = wanted }
    }

    /**
     * The apps kept off mobile data by the last call that worked (docs/29 §6.2): the system is told again only when
     * the list changes. It describes the phone, not the enrolment, and outlives [clearEnrolment].
     */
    suspend fun meteredDataDisabledPackages(): List<String> =
        dataStore.data.first()[METERED_PACKAGES]?.split(PACKAGE_SEPARATOR)?.filter { it.isNotEmpty() }.orEmpty()

    suspend fun mobileDataRestricted(): Boolean = dataStore.data.first()[MOBILE_DATA_RESTRICTED] ?: false

    suspend fun setMobileData(restricted: Boolean, disabledPackages: List<String>) {
        dataStore.edit {
            it[MOBILE_DATA_RESTRICTED] = restricted
            it[METERED_PACKAGES] = disabledPackages.joinToString(PACKAGE_SEPARATOR)
        }
    }

    /**
     * Which limit of docs/29 §17 keeps the hotspot off since the last check-in ([TetheringQuotaReasons]); null when
     * none does. It describes the phone and outlives [clearEnrolment]: retiring lifts the restriction itself.
     */
    suspend fun tetheringQuotaBlock(): String? = dataStore.data.first()[TETHERING_QUOTA_BLOCK]

    suspend fun setTetheringQuotaBlock(reason: String?) {
        dataStore.edit { if (reason == null) it.remove(TETHERING_QUOTA_BLOCK) else it[TETHERING_QUOTA_BLOCK] = reason }
    }

    /** The id of the company wallpaper on the phone (docs/29 §6.3); like the list above it describes the phone. */
    suspend fun wallpaperIdApplied(): String? = dataStore.data.first()[WALLPAPER_ID]

    suspend fun setWallpaperIdApplied(id: String) {
        dataStore.edit { it[WALLPAPER_ID] = id }
    }

    /**
     * The apps this app hid (docs/29 §8): a hidden app no longer shows up among the launcher apps, so this list is how
     * the phone finds them again to show them. Like the lists above it describes the phone and outlives the enrolment.
     */
    suspend fun hiddenPackages(): Set<String> =
        dataStore.data.first()[HIDDEN_PACKAGES]?.split(PACKAGE_SEPARATOR)?.filterTo(mutableSetOf()) { it.isNotEmpty() }.orEmpty()

    suspend fun setHiddenPackages(packages: Set<String>) {
        dataStore.edit { it[HIDDEN_PACKAGES] = packages.sorted().joinToString(PACKAGE_SEPARATOR) }
    }

    /**
     * The set-up steps of the last policy (docs/29 §13.3) with what was done on this phone; null when the office asks
     * for none.
     */
    val setup: Flow<PhoneSetup?> = dataStore.data.map { prefs ->
        val expected = prefs[SETUP_GOOGLE_ACCOUNT]
        val apps = prefs[SETUP_APPS]?.split(PACKAGE_SEPARATOR)?.filter { it.isNotEmpty() }.orEmpty()
        if (expected == null && apps.isEmpty()) null else PhoneSetup(expected, prefs[GOOGLE_ACCOUNT_ADDED], apps)
    }.distinctUntilChanged()

    suspend fun setSetup(setup: DeviceSetup?) {
        dataStore.edit {
            if (setup?.googleAccount == null) it.remove(SETUP_GOOGLE_ACCOUNT) else it[SETUP_GOOGLE_ACCOUNT] = setup.googleAccount
            if (setup == null || setup.apps.isEmpty()) it.remove(SETUP_APPS) else it[SETUP_APPS] = setup.apps.joinToString(PACKAGE_SEPARATOR)
        }
    }

    /**
     * The Google account added with the app's set-up step (docs/29 §13.3). It describes the phone, not the enrolment,
     * and outlives [clearEnrolment]. An account name, never a password; never logged.
     */
    suspend fun googleAccountAdded(): String? = dataStore.data.first()[GOOGLE_ACCOUNT_ADDED]

    suspend fun setGoogleAccountAdded(accountName: String) {
        dataStore.edit { it[GOOGLE_ACCOUNT_ADDED] = accountName }
    }

    /**
     * The default contacts this app wrote to the phone (docs/29 §13.6): server id, row id, fingerprint. No name and no
     * number. It describes the phone and outlives [clearEnrolment]; retiring empties it by removing the contacts.
     */
    suspend fun managedContacts(): List<ManagedContact> = dataStore.data.first()[MANAGED_CONTACTS].orEmpty().lines().mapNotNull { line ->
        val parts = line.split(CONTACT_SEPARATOR)
        if (parts.size != 3) return@mapNotNull null
        ManagedContact(parts[0], parts[1].toLongOrNull() ?: return@mapNotNull null, parts[2].toIntOrNull() ?: return@mapNotNull null)
    }

    suspend fun setManagedContacts(contacts: List<ManagedContact>) {
        dataStore.edit { prefs ->
            if (contacts.isEmpty()) prefs.remove(MANAGED_CONTACTS)
            else prefs[MANAGED_CONTACTS] = contacts.joinToString("\n") { "${it.id}$CONTACT_SEPARATOR${it.rawContactId}$CONTACT_SEPARATOR${it.fingerprint}" }
        }
    }

    /**
     * The SIM slots as last seen and the changes no check-in delivered yet (docs/29 §15); null before the first look.
     * Card numbers: never logged.
     */
    suspend fun simWatch(): SimWatchState? = dataStore.data.first()[SIM_WATCH]?.let { text ->
        runCatching { simJson.decodeFromString(StoredSimWatch.serializer(), text) }.getOrNull()?.let { stored ->
            SimWatchState(
                slots = stored.slots.map { SimSlot(it.slot, it.state, it.carrier, it.iccid) },
                events = stored.events.map { SimEvent(it.id, it.slot, it.change, Instant.ofEpochMilli(it.atEpochMillis), it.carrier, it.iccid) },
            )
        }
    }

    suspend fun setSimWatch(watch: SimWatchState) {
        val stored = StoredSimWatch(
            slots = watch.slots.map { StoredSimSlot(it.slot, it.state, it.carrier, it.iccid) },
            events = watch.events.map { StoredSimEvent(it.id, it.slot, it.change, it.at.toEpochMilli(), it.carrier, it.iccid) },
        )
        dataStore.edit { it[SIM_WATCH] = simJson.encodeToString(StoredSimWatch.serializer(), stored) }
    }

    @Serializable
    private data class StoredSimWatch(val slots: List<StoredSimSlot> = emptyList(), val events: List<StoredSimEvent> = emptyList())

    @Serializable
    private data class StoredSimSlot(val slot: Int, val state: String, val carrier: String? = null, val iccid: String? = null)

    @Serializable
    private data class StoredSimEvent(
        val id: String,
        val slot: Int,
        val change: String,
        val atEpochMillis: Long,
        val carrier: String? = null,
        val iccid: String? = null,
    )

    private val simJson = Json { ignoreUnknownKeys = true }

    /** The outage that is running and the ended ones no check-in delivered yet (docs/29 §19.2). */
    suspend fun connectionWatch(): ConnectionWatchState = dataStore.data.first()[CONNECTION_WATCH]?.let { text ->
        runCatching { simJson.decodeFromString(StoredConnectionWatch.serializer(), text) }.getOrNull()?.let { stored ->
            ConnectionWatchState(
                open = stored.open?.let { OpenOutage(Instant.ofEpochMilli(it.fromEpochMillis), it.cause) },
                ended = stored.ended.map { ConnectionOutage(it.id, Instant.ofEpochMilli(it.fromEpochMillis), Instant.ofEpochMilli(it.toEpochMillis), it.cause) },
            )
        }
    } ?: ConnectionWatchState()

    suspend fun setConnectionWatch(watch: ConnectionWatchState) {
        val stored = StoredConnectionWatch(
            open = watch.open?.let { StoredOpenOutage(it.from.toEpochMilli(), it.cause) },
            ended = watch.ended.map { StoredOutage(it.id, it.from.toEpochMilli(), it.to.toEpochMilli(), it.cause) },
        )
        dataStore.edit { it[CONNECTION_WATCH] = simJson.encodeToString(StoredConnectionWatch.serializer(), stored) }
    }

    @Serializable
    private data class StoredConnectionWatch(val open: StoredOpenOutage? = null, val ended: List<StoredOutage> = emptyList())

    @Serializable
    private data class StoredOpenOutage(val fromEpochMillis: Long, val cause: String)

    @Serializable
    private data class StoredOutage(val id: String, val fromEpochMillis: Long, val toEpochMillis: Long, val cause: String)

    /** The office wants the data roaming switch on (docs/29 §20): the policy does not block roaming. */
    suspend fun dataRoamingWanted(): Boolean = dataStore.data.first()[DATA_ROAMING_WANTED] ?: false

    suspend fun setDataRoamingWanted(wanted: Boolean) {
        dataStore.edit { it[DATA_ROAMING_WANTED] = wanted }
    }

    /** The device is managed as device owner, so its mobile data switch is kept on (docs/29 §20). */
    suspend fun mobileDataWanted(): Boolean = dataStore.data.first()[MOBILE_DATA_WANTED] ?: false

    suspend fun setMobileDataWanted(wanted: Boolean) {
        dataStore.edit { it[MOBILE_DATA_WANTED] = wanted }
    }

    /** When the app last failed to switch mobile data or data roaming on in the phone's settings; null after a success. */
    suspend fun dataRoamingFailedAt(): Instant? = dataStore.data.first()[DATA_ROAMING_FAILED_AT]?.let(Instant::ofEpochMilli)

    suspend fun setDataRoamingFailedAt(at: Instant?) {
        dataStore.edit { if (at == null) it.remove(DATA_ROAMING_FAILED_AT) else it[DATA_ROAMING_FAILED_AT] = at.toEpochMilli() }
    }

    /** The device was retired: nothing of the old enrolment is kept. */
    suspend fun clearEnrolment() {
        dataStore.edit {
            it.remove(DATA_ROAMING_WANTED)
            it.remove(MOBILE_DATA_WANTED)
            it.remove(DATA_ROAMING_FAILED_AT)
            it.remove(SIM_WATCH)
            it.remove(CONNECTION_WATCH)
            it.remove(SETUP_GOOGLE_ACCOUNT)
            it.remove(SETUP_APPS)
            it.remove(LAST_CHECK_IN)
            it.remove(CHECK_IN_SECONDS)
            it.remove(POLICY_VERSION)
            it.remove(DATA_PERIOD_START)
            it.remove(TRACK_LOCATION)
            it.remove(BEACON_SCAN)
            it.remove(REST_ALARM)
            it.remove(BLUETOOTH_WANTED)
            it.remove(LAST_PUSH_TOKEN)
        }
    }

    companion object {
        /** WorkManager's shortest period, and the contract's minimum (docs/29 §3.2). */
        const val MIN_CHECK_IN_SECONDS = 900L

        private val LAST_CHECK_IN = longPreferencesKey("last_check_in")
        private val CHECK_IN_SECONDS = longPreferencesKey("check_in_seconds")
        private val POLICY_VERSION = intPreferencesKey("policy_version_applied")
        private val ACCOUNT_PUSH_ACTIVE = booleanPreferencesKey("account_push_active")
        private val DATA_PERIOD_START = stringPreferencesKey("data_period_start")
        private val TRACK_LOCATION = booleanPreferencesKey("track_location")
        private val BEACON_SCAN = booleanPreferencesKey("beacon_scan")
        private val REST_ALARM = booleanPreferencesKey("rest_alarm")
        private val BLUETOOTH_WANTED = booleanPreferencesKey("bluetooth_wanted")
        private val METERED_PACKAGES = stringPreferencesKey("metered_data_disabled_packages")
        private val MOBILE_DATA_RESTRICTED = booleanPreferencesKey("mobile_data_restricted")
        private val TETHERING_QUOTA_BLOCK = stringPreferencesKey("tethering_quota_block")
        private val LAST_PUSH_TOKEN = stringPreferencesKey("last_push_token")
        private val WALLPAPER_ID = stringPreferencesKey("wallpaper_id_applied")
        private val HIDDEN_PACKAGES = stringPreferencesKey("hidden_packages")
        private val SETUP_GOOGLE_ACCOUNT = stringPreferencesKey("setup_google_account")
        private val SETUP_APPS = stringPreferencesKey("setup_apps")
        private val GOOGLE_ACCOUNT_ADDED = stringPreferencesKey("google_account_added")
        private val MANAGED_CONTACTS = stringPreferencesKey("managed_contacts")
        private val SIM_WATCH = stringPreferencesKey("sim_watch")
        private val CONNECTION_WATCH = stringPreferencesKey("connection_watch")
        private val DATA_ROAMING_WANTED = booleanPreferencesKey("data_roaming_wanted")
        private val MOBILE_DATA_WANTED = booleanPreferencesKey("mobile_data_wanted")
        private val DATA_ROAMING_FAILED_AT = longPreferencesKey("data_roaming_failed_at")
        private const val PACKAGE_SEPARATOR = "\n"
        private const val CONTACT_SEPARATOR = "\t"
    }
}

/** A command this phone has started; [result] is null until it is known. */
data class HandledCommand(val id: String, val result: DeviceCommandResult?)

/**
 * The ids of the commands this phone has handled (docs/29 §3.2): a command comes back with every check-in until its
 * result reaches the server, and must run only once. An id is stored before the command runs, so a command that
 * ended the process (a reboot) is not run again either.
 */
@Singleton
class DeviceCommandLedger @Inject constructor(
    @param:DeviceManagementDataStore private val dataStore: DataStore<Preferences>,
    private val clock: Clock,
) {
    @Serializable
    private data class Entry(
        val id: String,
        val status: String? = null,
        val detail: String? = null,
        val keepUntilEpochMillis: Long,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Entry.serializer())

    suspend fun find(id: String): HandledCommand? = entries(dataStore.data.first()).firstOrNull { it.id == id }?.let { entry ->
        HandledCommand(entry.id, DeviceCommandStatus.fromWire(entry.status)?.let { DeviceCommandResult(it, entry.detail) })
    }

    /** Remembers [id] before the command runs. */
    suspend fun begin(id: String, expiresAt: Instant?) = update { entries ->
        if (entries.any { it.id == id }) entries else entries + Entry(id = id, keepUntilEpochMillis = keepUntil(expiresAt))
    }

    suspend fun finish(id: String, result: DeviceCommandResult) = update { entries ->
        val known = entries.firstOrNull { it.id == id }
        entries.filterNot { it.id == id } + Entry(
            id = id,
            status = result.status.wireName,
            detail = result.detail,
            keepUntilEpochMillis = known?.keepUntilEpochMillis ?: keepUntil(null),
        )
    }

    /** A command that was stopped before it did anything lasting: it runs again when it comes back. */
    suspend fun forget(id: String) = update { entries -> entries.filterNot { it.id == id && it.status == null } }

    suspend fun clear() {
        dataStore.edit { it.remove(HANDLED) }
    }

    private suspend fun update(change: (List<Entry>) -> List<Entry>) {
        val now = clock.millis()
        dataStore.edit { prefs ->
            val kept = change(entries(prefs)).filter { it.keepUntilEpochMillis > now }.takeLast(MAX_ENTRIES)
            prefs[HANDLED] = json.encodeToString(serializer, kept)
        }
    }

    private fun entries(prefs: Preferences): List<Entry> =
        prefs[HANDLED]?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    /** The server stops returning a command at its expiry; the id is kept a while longer for a slow clock. */
    private fun keepUntil(expiresAt: Instant?): Long =
        maxOf(expiresAt ?: Instant.EPOCH, clock.instant()).plus(KEEP_AFTER_EXPIRY).toEpochMilli()

    private companion object {
        val HANDLED = stringPreferencesKey("handled_commands")
        val KEEP_AFTER_EXPIRY: Duration = Duration.ofDays(7)
        const val MAX_ENTRIES = 200
    }
}
