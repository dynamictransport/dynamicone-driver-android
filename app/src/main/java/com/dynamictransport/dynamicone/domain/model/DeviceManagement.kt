package com.dynamictransport.dynamicone.domain.model

import java.time.Instant

/**
 * The managed device's own credential (docs/29 §2). It belongs to the phone, not to an account, and is never logged.
 */
class DeviceCredential(val deviceId: String, val deviceSecret: String) {

    /** `Device {deviceId as 32 hex digits}.{deviceSecret}`. */
    val authorization: String
        get() = "Device ${deviceId.filter { it != '-' }.lowercase()}.$deviceSecret"

    override fun toString(): String = "DeviceCredential(deviceId=$deviceId)"
}

/** What the phone reports about itself at enrolment and at every check-in (docs/29 §3.1, §3.2). */
data class DeviceStatus(
    val appVersion: String,
    val appVersionCode: Int,
    val osVersion: String,
    val sdkInt: Int,
    val securityPatch: String?,
    val isDeviceOwner: Boolean,
    val accessibilityEnabled: Boolean,
    val batteryPercent: Int?,
    val isCharging: Boolean,
    /** `wifi`, `cellular` or `none`. */
    val networkType: String,
    val storageFreeMb: Long,
    val storageTotalMb: Long,
    val locale: String,
    val manufacturer: String,
    val model: String,
    /** Readable by the device owner only. */
    val serialNumber: String?,
    /**
     * [DeviceKinds.PHONE] or [DeviceKinds.TABLET] (docs/29 §3.1). The server treats a device that names no kind as a
     * phone, and a phone gets the shared phone app list at enrolment: a truck tablet would lose its navigation.
     */
    val deviceKind: String = DeviceKinds.PHONE,
)

/** The kinds of managed device this app runs on, in the server's spelling. */
object DeviceKinds {
    const val PHONE = "phone"
    const val TABLET = "tablet"
}

/**
 * What the office wants on this phone: the restrictions of docs/29 §3.5 and the fields of §6.1. An older server
 * sends none of the §6 fields: they keep their defaults and nothing of §6 happens.
 */
data class DevicePolicy(
    val version: Int,
    val blockFactoryReset: Boolean,
    val blockUnknownSources: Boolean,
    val blockUsbFileTransfer: Boolean,
    val blockSafeBoot: Boolean,
    val blockAddUser: Boolean,
    val blockDataRoaming: Boolean = false,
    /** In force once the company wallpaper is on the phone (docs/29 §6.3). */
    val blockWallpaperChange: Boolean = false,
    val restrictMobileData: Boolean = false,
    val mobileDataLimitMb: Long? = null,
    /** ISO-8601 offset date-time, kept as the server wrote it: it is echoed back unchanged (docs/29 §6.5). */
    val dataPeriodStart: String? = null,
    val dataAllowedPackages: List<String> = emptyList(),
    val trackLocation: Boolean = false,
    /** Null: the wallpaper is left alone. */
    val wallpaper: DeviceWallpaper? = null,
    /**
     * docs/29 §8. Null: app control is off and every app this app hid is shown again. Otherwise only these packages
     * (and the protected ones) stay visible among the apps with a home-screen icon.
     */
    val visiblePackages: Set<String>? = null,
    /** docs/29 §9.1: listen for the Bluetooth tags on trailers. */
    val beaconScan: Boolean = false,
    /** docs/29 §10: nothing can be installed, whatever the source; the app's own update is the exception. */
    val blockAppInstall: Boolean = false,
    /** docs/29 §14: no hotspot and no USB or Bluetooth internet sharing. */
    val blockTethering: Boolean = false,
    /**
     * docs/29 §17: the hotspot is switched off once the period's mobile data used in the SIM's own country reached
     * this many megabytes, although [blockTethering] allows it; in force only while the phone is there. Null: no such
     * limit.
     */
    val tetheringDataLimitMb: Long? = null,
    /** docs/29 §17: the same for the data used abroad; in force only while the phone roams. Null: no such limit. */
    val tetheringRoamingDataLimitMb: Long? = null,
    /** docs/29 §16: no developer options and no USB debugging. */
    val blockDebugging: Boolean = false,
    /** docs/29 §22: the driver's wake-up alarm at the end of the daily rest rings on this device. Off unless said. */
    val restAlarm: Boolean = false,
    /** docs/29 §24: the app keeps Bluetooth on. On unless the office said off. */
    val keepBluetoothOn: Boolean = true,
    /** docs/29 §13.3. Null: the office asks for no set-up steps on this phone. */
    val setup: DeviceSetup? = null,
    /**
     * docs/29 §13.6: the office's default contacts. Null: the office does not manage contacts and the phone's are left
     * alone; an empty list removes the ones the app wrote earlier.
     */
    val contacts: List<DeviceContact>? = null,
)

/** Which limit of docs/29 §17 keeps the hotspot off, in the server's spelling. */
object TetheringQuotaReasons {
    /** The data used in the SIM's own country reached `tetheringDataLimitMb` and the phone is there now. */
    const val HOME = "home"

    /** The data used abroad reached `tetheringRoamingDataLimitMb` and the phone is abroad now. */
    const val ROAMING = "roaming"
}

/** One default contact (docs/29 §13.6). Personal data: never logged. */
data class DeviceContact(val id: String, val name: String, val phone: String) {
    override fun toString(): String = "DeviceContact(id=$id)"

    companion object {
        const val MAX_CONTACTS = 50
        const val MAX_ID_LENGTH = 64
        const val MAX_NAME_LENGTH = 100
        const val MAX_PHONE_LENGTH = 30
    }
}

/**
 * The steps of a phone's set-up that need a person (docs/29 §13.3): the Google account the office expects on the
 * phone, and the apps somebody has to open once to finish them (a phone number to confirm, a sign-in).
 */
data class DeviceSetup(val googleAccount: String?, val apps: List<String>) {
    companion object {
        const val MAX_APPS = 20
        const val MAX_ACCOUNT_LENGTH = 254
    }
}

/** The set-up steps as the phone holds them: what the office asked for and what was done on this phone. */
data class PhoneSetup(
    val expectedGoogleAccount: String?,
    /** The account that was added with the app's own button; null when none was, or it was added elsewhere. */
    val addedGoogleAccount: String?,
    val apps: List<String>,
)

/** An app with a home-screen icon, as reported to the office (docs/29 §8.2). */
class PhoneApp(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val hidden: Boolean,
    val protected: Boolean,
    /** Small PNG, or null when the phone could not draw the icon. */
    val iconPng: ByteArray?,
)

/** The company wallpaper (docs/29 §6.3). [sha256] is 64 hex digits, lower case. */
data class DeviceWallpaper(val id: String, val sha256: String, val sizeBytes: Long)

/** A position of the phone (docs/29 §6.4, §6.5). [speedKmh] is known for a fix read while moving; only trailer tags use it (§9). */
data class DeviceLocation(val lat: Double, val lon: Double, val accuracyM: Double?, val at: Instant, val speedKmh: Double? = null)

/** A trailer tag the phone heard (docs/29 §9.2). [data] is the raw advertisement and scan response as hex. */
data class BeaconSighting(val mac: String, val rssi: Int, val at: Instant, val data: String?)

/** Where the phone was while it listened. */
data class BeaconPosition(val lat: Double, val lon: Double, val accuracyM: Double?, val speedKmh: Double?, val at: Instant)

/** One listening window: the tags heard and the phone's position then. */
data class BeaconReport(val position: BeaconPosition?, val sightings: List<BeaconSighting>)

/**
 * The check-in fields of docs/29 §6.5. Everything is null on a phone that is not device owner: it reports nothing
 * for them.
 */
data class DeviceManagedReport(
    val mobileDataPeriodMb: Long? = null,
    val mobileDataPeriodStart: String? = null,
    val mobileDataRestricted: Boolean? = null,
    /** docs/29 §17: the part of [mobileDataPeriodMb] used abroad; null when the phone cannot tell. */
    val mobileDataRoamingPeriodMb: Long? = null,
    /** docs/29 §17: why the phone keeps its hotspot off although the office allows it ([TetheringQuotaReasons]); null when it does not. */
    val tetheringQuotaBlock: String? = null,
    val wallpaperIdApplied: String? = null,
    val location: DeviceLocation? = null,
    /** docs/29 §8.1: fingerprint of the app list; the server asks for the list when it does not know it. */
    val appsHash: String? = null,
    /** docs/34 §2: whether an account is signed in to the app; null from a build that reports no accounts. */
    val accountSignedIn: Boolean? = null,
    val accountUserId: String? = null,
    val accountDisplayName: String? = null,
    /** docs/29 §13.3: the Google account that was added with the app's set-up step; null when none was. */
    val googleAccountAdded: String? = null,
    /** docs/29 §15: the SIM slots and the changes the office has not heard of; null from a device without a SIM slot. */
    val sim: SimReport? = null,
    /** docs/29 §19: the connection now and the times without internet the office has not heard of. */
    val connection: ConnectionReport? = null,
    /** docs/29 §24: whether Bluetooth is on now; null on a device without Bluetooth. Sent by every enrolled device. */
    val bluetoothOn: Boolean? = null,
) {
    companion object {
        val NONE = DeviceManagedReport()
    }
}

/** What a SIM slot holds (docs/29 §15.1), in the server's spelling. */
object SimStates {
    const val PRESENT = "present"
    const val ABSENT = "absent"

    /** A card is in the slot but cannot be used: PIN, PUK, a network lock, a broken or disabled card. */
    const val LOCKED = "locked"
}

/** What happened in a SIM slot (docs/29 §15.2), in the server's spelling. */
object SimChanges {
    const val REMOVED = "removed"
    const val INSERTED = "inserted"

    /** Another card is in the slot and the phone did not see the slot empty in between (it was off, or not running). */
    const val CHANGED = "changed"
}

/**
 * One SIM slot (docs/29 §15.1). [iccid] is the card's own number, readable by the device owner only; [carrier] is the
 * operator's name as the card gives it. An identifier: never logged.
 */
data class SimSlot(val slot: Int, val state: String, val carrier: String? = null, val iccid: String? = null) {
    override fun toString(): String = "SimSlot(slot=$slot, state=$state)"
}

/**
 * A change in a SIM slot (docs/29 §15.2). [id] is made on the phone and repeated until a check-in delivered it: the
 * server keeps an id once. [carrier] and [iccid] describe the card that is in the slot after the change.
 */
data class SimEvent(
    val id: String,
    val slot: Int,
    val change: String,
    val at: Instant,
    val carrier: String? = null,
    val iccid: String? = null,
) {
    override fun toString(): String = "SimEvent(id=$id, slot=$slot, change=$change)"
}

data class SimReport(val slots: List<SimSlot>, val events: List<SimEvent>)

/** What carries the device's traffic (docs/29 §19.1), in the server's spelling. */
object ConnectionTransports {
    const val WIFI = "wifi"
    const val CELLULAR = "cellular"

    /** A cable or a VPN. */
    const val OTHER = "other"
    const val NONE = "none"
}

/** Why the device had no internet (docs/29 §19.2), in the server's spelling. */
object OutageCauses {
    const val AIRPLANE_MODE = "airplane_mode"
    const val NO_SIM = "no_sim"
    const val MOBILE_DATA_OFF = "mobile_data_off"

    /** The phone was on a foreign network with its "data roaming" switch off. */
    const val DATA_ROAMING_OFF = "data_roaming_off"
    const val NO_SIGNAL = "no_signal"
    const val NO_NETWORK = "no_network"

    /** A network was connected, but there was no internet behind it. */
    const val NO_INTERNET = "no_internet"

    /** The device's internet worked and the check-in still failed. */
    const val SERVER_UNREACHABLE = "server_unreachable"
}

/**
 * The SIM that carries the mobile data (docs/29 §19.1). Every field is null when the device cannot tell.
 * [simPresent] stays on the device: the office reads the slots from the SIM report (§15).
 */
data class CellularConnection(
    val operator: String? = null,
    val generation: String? = null,
    val signalLevel: Int? = null,
    val roaming: Boolean? = null,
    val dataEnabled: Boolean? = null,
    /** The phone's "data roaming" switch (docs/29 §20). */
    val dataRoamingEnabled: Boolean? = null,
    val simPresent: Boolean? = null,
) {
    companion object {
        const val MAX_OPERATOR_LENGTH = 100
    }
}

/** The connection at one moment (docs/29 §19.1). [cellular] is null on a device without a SIM slot. */
data class ConnectionState(
    val transport: String,
    val validated: Boolean,
    val airplaneMode: Boolean = false,
    val cellular: CellularConnection? = null,
) {
    /** Android's own test says the internet is reachable. */
    val online: Boolean get() = transport != ConnectionTransports.NONE && validated
}

/**
 * A time without working internet that has ended (docs/29 §19.2). [id] is made on the device and repeated until a
 * check-in delivered it: the server keeps an id once.
 */
data class ConnectionOutage(val id: String, val from: Instant, val to: Instant, val cause: String)

/** [roundTripMs]: how long the previous check-in took; null in the first one of a process. */
data class ConnectionReport(val state: ConnectionState, val roundTripMs: Long?, val outages: List<ConnectionOutage>)

/** A command of the office (docs/29 §3.4). [payload] holds the payload's plain values as text. */
data class DeviceCommand(
    val id: String,
    val type: String,
    val payload: Map<String, String> = emptyMap(),
    val expiresAt: Instant? = null,
)

enum class DeviceCommandStatus(val wireName: String) {
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    UNSUPPORTED("unsupported"),
    ;

    companion object {
        fun fromWire(value: String?): DeviceCommandStatus? = entries.firstOrNull { it.wireName == value }
    }
}

data class DeviceCommandResult(val status: DeviceCommandStatus, val detail: String? = null) {
    companion object {
        const val MAX_DETAIL_LENGTH = 500

        fun succeeded(detail: String? = null) = DeviceCommandResult(DeviceCommandStatus.SUCCEEDED, detail)

        fun failed(detail: String? = null) = DeviceCommandResult(DeviceCommandStatus.FAILED, detail)

        fun unsupported(detail: String? = null) = DeviceCommandResult(DeviceCommandStatus.UNSUPPORTED, detail)
    }
}

/** Wire names of docs/29 (case-sensitive text). */
object DeviceCommandTypes {
    const val SYNC = "sync"
    const val RING = "ring"
    const val MESSAGE = "message"
    const val LOCK = "lock"
    const val REBOOT = "reboot"
    const val WIPE = "wipe"
    const val REMOTE_SESSION_REQUEST = "remoteSession.request"
    const val REMOTE_SESSION_END = "remoteSession.end"

    /** docs/29 §5.1. */
    const val APP_UPDATE = "app.update"

    /** docs/29 §11. */
    const val APP_UNINSTALL = "app.uninstall"

    /** docs/29 §13.1. */
    const val APP_INSTALL = "app.install"

    /** docs/29 §13.2. */
    const val APPS_REMOVE_UNLISTED = "apps.removeUnlisted"

    /** docs/29 §6.4. */
    const val LOCATE = "locate"

    /** docs/29 §23. */
    const val PRINT_DOCUMENT = "print.document"
    const val PRINT_TEST = "print.test"

    /** docs/34 §3. */
    const val ACCOUNT_SIGN_IN = "account.signIn"
    const val ACCOUNT_SIGN_OUT = "account.signOut"
}

data class DeviceEnrollment(val credential: DeviceCredential, val checkInSeconds: Long?)

data class DeviceCheckIn(
    val checkInSeconds: Long?,
    val policy: DevicePolicy?,
    val commands: List<DeviceCommand>,
    /** docs/29 §8.1: the server wants the app list (`mdm/apps`). */
    val reportApps: Boolean = false,
)

enum class EnrollResult {
    ENROLLED,

    /** Unknown, used, expired or mistyped code. */
    INVALID_CODE,
    OFFLINE,
    FAILED,
}

enum class CheckInResult {
    DONE,
    NOT_ENROLLED,

    /** The server retired the device: the credential is gone and the restrictions are lifted. */
    RETIRED,
    OFFLINE,
    FAILED,
}

/** The office asks to see this phone's screen (docs/29 §4); the driver answers on the phone. */
data class RemoteSessionRequest(
    val commandId: String,
    val sessionId: String,
    val requestedBy: String?,
    val expiresAt: Instant,
)

/** The 8-character enrolment code (docs/29 §3.1): dash, spaces and letter case do not matter. */
object EnrollmentCode {
    const val LENGTH = 8
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    /** `K7Q2-M9XD`, or null when the text cannot be a code. */
    fun normalize(input: String): String? {
        val letters = input.uppercase().filter { it != '-' && !it.isWhitespace() }
        if (letters.length != LENGTH || letters.any { it !in ALPHABET }) return null
        return letters.substring(0, LENGTH / 2) + "-" + letters.substring(LENGTH / 2)
    }
}
