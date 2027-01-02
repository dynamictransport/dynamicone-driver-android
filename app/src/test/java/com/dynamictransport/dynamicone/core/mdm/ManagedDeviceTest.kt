package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.domain.model.TetheringQuotaReasons
import com.dynamictransport.dynamicone.domain.model.DeviceWallpaper
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.TEST_NOW
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.time.Duration
import java.time.OffsetDateTime

/** docs/29 §6.2: megabytes, the quota and the list of apps that lose mobile data. */
class MobileDataRuleTest {

    @Test
    fun `megabytes are 1 048 576 bytes, rounded down`() {
        assertEquals(0, MobileDataRule.megabytes(0))
        assertEquals(0, MobileDataRule.megabytes(1_048_575))
        assertEquals(1, MobileDataRule.megabytes(1_048_576))
        assertEquals(1_234, MobileDataRule.megabytes(1_234L * 1_048_576 + 999_999))
        assertEquals(0, MobileDataRule.megabytes(-5))
    }

    @Test
    fun `the period start is an ISO-8601 offset date-time`() {
        assertEquals(
            OffsetDateTime.parse("2026-11-30T23:00:00Z").toInstant().toEpochMilli(),
            MobileDataRule.periodStartMillis("2026-12-01T00:00:00+01:00"),
        )
        assertNull(MobileDataRule.periodStartMillis(null))
        assertNull(MobileDataRule.periodStartMillis("2026-12-01"))
        assertNull(MobileDataRule.periodStartMillis(""))
    }

    @Test
    fun `mobile data is restricted by the office's switch or once the usage reaches the limit`() {
        val mb = MobileDataRule.BYTES_PER_MB
        assertFalse(MobileDataRule.isRestricted(restrictMobileData = false, limitMb = null, usedBytes = 900_000 * mb))
        assertFalse(MobileDataRule.isRestricted(restrictMobileData = false, limitMb = 5_000, usedBytes = 5_000 * mb - 1))
        assertTrue(MobileDataRule.isRestricted(restrictMobileData = false, limitMb = 5_000, usedBytes = 5_000 * mb))
        assertTrue(MobileDataRule.isRestricted(restrictMobileData = false, limitMb = 5_000, usedBytes = 7_000 * mb))
        assertTrue(MobileDataRule.isRestricted(restrictMobileData = true, limitMb = null, usedBytes = null))
        assertTrue(MobileDataRule.isRestricted(restrictMobileData = true, limitMb = 5_000, usedBytes = 0))
        // A counter the phone could not read never cuts the driver off.
        assertFalse(MobileDataRule.isRestricted(restrictMobileData = false, limitMb = 5_000, usedBytes = null))
    }

    @Test
    fun `at home the usage at home counts and abroad the usage abroad, each against its own allowance`() {
        val mb = MobileDataRule.BYTES_PER_MB
        fun block(used: Long?, roaming: Long?, abroad: Boolean?, limit: Long? = 100_000, roamingLimit: Long? = 50_000) =
            TetheringQuotaRule.block(limit, used?.times(mb), roamingLimit, roaming?.times(mb), abroad)

        // 99 999 MB at home and 49 999 MB abroad: both allowances still have room.
        assertNull(block(used = 149_998, roaming = 49_999, abroad = false))
        assertNull(block(used = 149_998, roaming = 49_999, abroad = true))
        assertEquals(TetheringQuotaReasons.HOME, block(used = 100_000, roaming = 0, abroad = false))
        // The usage abroad is not taken from the allowance at home.
        assertNull(block(used = 140_000, roaming = 45_000, abroad = false))
        assertEquals(TetheringQuotaReasons.HOME, block(used = 145_000, roaming = 45_000, abroad = false))
        // Across the border the other allowance counts.
        assertNull(block(used = 145_000, roaming = 45_000, abroad = true))
        assertEquals(TetheringQuotaReasons.ROAMING, block(used = 60_000, roaming = 50_000, abroad = true))
        assertNull(block(used = 60_000, roaming = 50_000, abroad = false))
        // A device that cannot tell where it is counts as at home.
        assertEquals(TetheringQuotaReasons.HOME, block(used = 100_000, roaming = 0, abroad = null))
        // A figure the phone could not read never blocks, and neither does a limit the office did not set.
        assertNull(block(used = null, roaming = null, abroad = true))
        assertNull(block(used = null, roaming = 10, abroad = false))
        assertNull(block(used = 900_000, roaming = 400_000, abroad = true, limit = null, roamingLimit = null))
        assertNull(block(used = 900_000, roaming = 400_000, abroad = false, limit = null, roamingLimit = null))
        // A usage abroad the phone could not read counts as used at home.
        assertEquals(TetheringQuotaReasons.HOME, block(used = 100_000, roaming = null, abroad = false))
        assertNull(block(used = 100_000, roaming = null, abroad = true))
    }

    @Test
    fun `a restricted phone keeps mobile data for this app and the allowed apps only`() {
        val launchers = listOf("com.whatsapp", "com.dynamictransport.dynamicone", "com.android.chrome", "com.google.android.youtube")

        assertEquals(
            listOf("com.android.chrome", "com.google.android.youtube"),
            MobileDataRule.disabledPackages(true, launchers, "com.dynamictransport.dynamicone", listOf("com.whatsapp", "com.whatsapp.w4b")),
        )
        assertEquals(emptyList<String>(), MobileDataRule.disabledPackages(false, launchers, "com.dynamictransport.dynamicone", emptyList()))
    }
}

/** docs/29 §6.3: the image is decoded no larger than twice the screen's longest side. */
class WallpaperSamplingTest {

    @Test
    fun `an image is sampled down by powers of two until it fits twice the screen`() {
        assertEquals(1, WallpaperSampling.sampleSize(1080, 2400, screenLongestSide = 2400))
        assertEquals(1, WallpaperSampling.sampleSize(4800, 2000, screenLongestSide = 2400))
        assertEquals(2, WallpaperSampling.sampleSize(4801, 2000, screenLongestSide = 2400))
        assertEquals(2, WallpaperSampling.sampleSize(6000, 8000, screenLongestSide = 2400))
        assertEquals(4, WallpaperSampling.sampleSize(12_000, 9_000, screenLongestSide = 1600))
        assertEquals(8, WallpaperSampling.sampleSize(20_000, 100, screenLongestSide = 1600))
    }

    @Test
    fun `bounds the decoder could not read never loop`() {
        assertEquals(1, WallpaperSampling.sampleSize(-1, -1, screenLongestSide = 2400))
        assertEquals(1, WallpaperSampling.sampleSize(0, 0, screenLongestSide = 0))
        assertTrue(WallpaperSampling.sampleSize(Int.MAX_VALUE, Int.MAX_VALUE, screenLongestSide = 0) > 1)
    }
}

/** docs/29 §6: mobile data, wallpaper and location of a device owner, looked at with every check-in. */
class ManagedDeviceSettingsTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val controller = FakeDevicePolicyController()
    private val gateway = FakeDeviceManagementGateway()
    private val clock = MutableClock()
    private val phone = ManagedDeviceHarness(state, controller, gateway, clock)
    private val settings = phone.settings

    private val mb = MobileDataRule.BYTES_PER_MB
    private val periodStart = "2026-09-01T00:00:00+02:00"
    private val image = ByteArray(3_000) { (it % 97).toByte() }
    private val wallpaper = DeviceWallpaper(WALLPAPER_ID, sha256(image), image.size.toLong())
    private val fix = DeviceLocation(54.5189, 18.5305, 12.5, TEST_NOW.minusSeconds(3))

    private fun policy(
        restrictMobileData: Boolean = false,
        mobileDataLimitMb: Long? = null,
        dataPeriodStart: String? = periodStart,
        dataAllowedPackages: List<String> = listOf("com.whatsapp"),
        trackLocation: Boolean = false,
        wallpaper: DeviceWallpaper? = null,
        blockWallpaperChange: Boolean = false,
        blockTethering: Boolean = false,
        tetheringDataLimitMb: Long? = null,
        tetheringRoamingDataLimitMb: Long? = null,
    ) = DevicePolicy(
        version = 3,
        blockFactoryReset = true,
        blockUnknownSources = true,
        blockUsbFileTransfer = false,
        blockSafeBoot = true,
        blockAddUser = true,
        blockWallpaperChange = blockWallpaperChange,
        restrictMobileData = restrictMobileData,
        mobileDataLimitMb = mobileDataLimitMb,
        dataPeriodStart = dataPeriodStart,
        dataAllowedPackages = dataAllowedPackages,
        trackLocation = trackLocation,
        wallpaper = wallpaper,
        blockTethering = blockTethering,
        tetheringDataLimitMb = tetheringDataLimitMb,
        tetheringRoamingDataLimitMb = tetheringRoamingDataLimitMb,
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // --- §6.5 report -------------------------------------------------------------------------------------------

    @Test
    fun `a phone that is not device owner reports nothing and applies nothing but the wallpaper`() = runBlocking {
        controller.isDeviceOwner = false
        phone.location.freshFix = fix

        settings.apply(policy(restrictMobileData = true, trackLocation = true, blockWallpaperChange = true))

        assertEquals(DeviceManagedReport.NONE.copy(bluetoothOn = true), settings.report())
        assertTrue(controller.meteredDataCalls.isEmpty())
        assertTrue(controller.restrictions.isEmpty())
        assertTrue(controller.grantedPermissions.isEmpty())
        assertTrue(phone.wallpaperSetter.images.isEmpty())
        assertTrue(phone.location.freshReads.isEmpty())
        assertFalse(settings.tracksLocation())
    }

    @Test
    fun `a phone that is not device owner gets the company wallpaper once, without the block`() = runBlocking {
        controller.isDeviceOwner = false
        gateway.wallpapers[WALLPAPER_ID] = image

        settings.apply(policy(restrictMobileData = true, trackLocation = true, wallpaper = wallpaper, blockWallpaperChange = true))
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))

        assertEquals(listOf("wallpaper:$WALLPAPER_ID"), gateway.calls)
        assertArrayEquals(image, phone.wallpaperSetter.images.single())
        // The id is the only field such a phone reports.
        assertEquals(DeviceManagedReport.NONE.copy(wallpaperIdApplied = WALLPAPER_ID, bluetoothOn = true), settings.report())
        // Nothing that needs the role is asked of the system.
        assertTrue(controller.restrictions.isEmpty())
        assertTrue(controller.meteredDataCalls.isEmpty())
        assertTrue(controller.grantedPermissions.isEmpty())
        assertTrue(phone.cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a phone that is not device owner takes a new wallpaper from the office and retries a failed one`() = runBlocking {
        controller.isDeviceOwner = false
        settings.apply(policy(wallpaper = wallpaper))
        assertTrue(phone.wallpaperSetter.images.isEmpty())
        assertNull(settings.report().wallpaperIdApplied)

        gateway.wallpapers[WALLPAPER_ID] = image
        settings.apply(policy(wallpaper = wallpaper))
        val nextImage = ByteArray(500) { 7 }
        val next = DeviceWallpaper(OTHER_WALLPAPER_ID, sha256(nextImage), nextImage.size.toLong())
        gateway.wallpapers[OTHER_WALLPAPER_ID] = nextImage
        settings.apply(policy(wallpaper = next))

        assertEquals(2, phone.wallpaperSetter.images.size)
        assertEquals(OTHER_WALLPAPER_ID, settings.report().wallpaperIdApplied)
        assertTrue(controller.restrictions.isEmpty())
    }

    @Test
    fun `usage and period start are null until a policy with a period start arrived`() = runBlocking {
        phone.usage.bytes = 77 * mb

        val before = settings.report()
        assertNull(before.mobileDataPeriodMb)
        assertNull(before.mobileDataPeriodStart)
        assertEquals(false, before.mobileDataRestricted)
        assertNull(before.wallpaperIdApplied)
        assertNull(before.location)

        settings.apply(policy(dataPeriodStart = null))
        assertNull(settings.report().mobileDataPeriodMb)
        assertNull(settings.report().mobileDataPeriodStart)
    }

    @Test
    fun `the usage since the period start is reported in whole megabytes with the start echoed unchanged`() = runBlocking {
        settings.apply(policy())
        phone.usage.bytes = 1_234 * mb + 1_048_575

        val report = settings.report()

        assertEquals(1_234L, report.mobileDataPeriodMb)
        assertEquals(periodStart, report.mobileDataPeriodStart)
        assertEquals(OffsetDateTime.parse(periodStart).toInstant().toEpochMilli(), phone.usage.starts.last())
    }

    @Test
    fun `a counter the phone cannot read is reported as unknown, with no period`() = runBlocking {
        settings.apply(policy(mobileDataLimitMb = 10))
        phone.usage.bytes = null

        assertNull(settings.report().mobileDataPeriodMb)
        assertNull(settings.report().mobileDataPeriodStart)
        assertTrue(controller.meteredDataCalls.isEmpty())
    }

    // --- §6.2 mobile data --------------------------------------------------------------------------------------

    @Test
    fun `reaching the limit takes mobile data from every launcher app but this one and the allowed ones`() = runBlocking {
        phone.usage.bytes = 4_999 * mb
        settings.apply(policy(mobileDataLimitMb = 5_000))
        assertTrue(controller.meteredDataCalls.isEmpty())
        assertEquals(false, settings.report().mobileDataRestricted)

        phone.usage.bytes = 5_000 * mb
        settings.apply(policy(mobileDataLimitMb = 5_000))

        assertEquals(listOf(listOf("com.android.chrome", "com.google.android.youtube")), controller.meteredDataCalls)
        assertEquals(true, settings.report().mobileDataRestricted)
    }

    @Test
    fun `the system is told again only when the list of apps changes`() = runBlocking {
        val restricted = policy(restrictMobileData = true)
        settings.apply(restricted)
        settings.apply(restricted)
        settings.apply(restricted)
        assertEquals(1, controller.meteredDataCalls.size)

        // The driver installed an app; the office allowed another one.
        phone.apps.launchers = phone.apps.launchers + "com.tiktok"
        settings.apply(restricted)
        settings.apply(restricted.copy(dataAllowedPackages = listOf("com.whatsapp", "com.android.chrome")))
        settings.apply(restricted.copy(dataAllowedPackages = listOf("com.android.chrome", "com.whatsapp")))

        assertEquals(
            listOf(
                listOf("com.android.chrome", "com.google.android.youtube"),
                listOf("com.android.chrome", "com.google.android.youtube", "com.tiktok"),
                listOf("com.google.android.youtube", "com.tiktok"),
            ),
            controller.meteredDataCalls,
        )
    }

    @Test
    fun `a new period or a lifted switch gives every app its mobile data back, once`() = runBlocking {
        phone.usage.bytes = 6_000 * mb
        settings.apply(policy(mobileDataLimitMb = 5_000))

        phone.usage.bytes = 3 * mb
        settings.apply(policy(mobileDataLimitMb = 5_000, dataPeriodStart = "2026-10-01T00:00:00+02:00"))
        settings.apply(policy(mobileDataLimitMb = 5_000, dataPeriodStart = "2026-10-01T00:00:00+02:00"))

        assertEquals(listOf(listOf("com.android.chrome", "com.google.android.youtube"), emptyList()), controller.meteredDataCalls)
        assertEquals(false, settings.report().mobileDataRestricted)
        assertEquals("2026-10-01T00:00:00+02:00", settings.report().mobileDataPeriodStart)
    }

    @Test
    fun `a call the phone refuses is made again at the next check-in and nothing false is reported`() = runBlocking {
        controller.failure = SecurityException("refused")
        settings.apply(policy(restrictMobileData = true))
        assertEquals(false, settings.report().mobileDataRestricted)

        controller.failure = null
        settings.apply(policy(restrictMobileData = true))

        assertEquals(1, controller.meteredDataCalls.size)
        assertEquals(true, settings.report().mobileDataRestricted)
    }

    @Test
    fun `a phone below Android 9 cannot restrict and says so`() = runBlocking {
        controller.canRestrictMeteredData = false

        settings.apply(policy(restrictMobileData = true))

        assertTrue(controller.meteredDataCalls.isEmpty())
        assertEquals(false, settings.report().mobileDataRestricted)
    }

    @Test
    fun `a retired phone gets its mobile data back`() = runBlocking {
        settings.apply(policy(restrictMobileData = true))

        settings.clear()
        settings.clear()

        assertEquals(listOf(listOf("com.android.chrome", "com.google.android.youtube"), emptyList()), controller.meteredDataCalls)
        assertFalse(state.mobileDataRestricted())
    }

    // --- §6.3 wallpaper ----------------------------------------------------------------------------------------

    // --- §17 hotspot and the data allowance --------------------------------------------------------------------

    private val quota = policy(tetheringDataLimitMb = 100_000, tetheringRoamingDataLimitMb = 50_000)

    @Test
    fun `below both limits the hotspot stays allowed and the usage abroad is reported`() = runBlocking {
        phone.usage.bytes = 40_000 * mb
        phone.roaming.bytes = 12_345 * mb + 7
        phone.roaming.roamingNow = true

        assertNull(settings.tetheringQuotaBlock(quota))
        settings.apply(quota)

        val report = settings.report()
        assertEquals(12_345L, report.mobileDataRoamingPeriodMb)
        assertNull(report.tetheringQuotaBlock)
        assertTrue(phone.quotaNotice.shown.isEmpty())
    }

    @Test
    fun `the allowance at home used up keeps the hotspot off and the driver is told once`() = runBlocking {
        phone.usage.bytes = 100_000 * mb

        assertEquals(TetheringQuotaReasons.HOME, settings.tetheringQuotaBlock(quota))
        assertEquals(TetheringQuotaReasons.HOME, settings.tetheringQuotaBlock(quota))
        settings.apply(quota)

        assertEquals(listOf(TetheringQuotaReasons.HOME), phone.quotaNotice.shown)
        assertEquals(TetheringQuotaReasons.HOME, settings.report().tetheringQuotaBlock)
    }

    @Test
    fun `the allowance abroad keeps the hotspot off abroad and gives it back at home`() = runBlocking {
        phone.usage.bytes = 70_000 * mb
        phone.roaming.bytes = 50_000 * mb
        phone.roaming.roamingNow = true
        assertEquals(TetheringQuotaReasons.ROAMING, settings.tetheringQuotaBlock(quota))
        assertEquals(listOf(TetheringQuotaReasons.ROAMING), phone.quotaNotice.shown)

        // 20 000 MB of the 70 000 were used at home: the allowance there has room.
        phone.roaming.roamingNow = false
        assertNull(settings.tetheringQuotaBlock(quota))
        assertNull(settings.report().tetheringQuotaBlock)

        // Abroad again: the driver is told again.
        phone.roaming.roamingNow = true
        assertEquals(TetheringQuotaReasons.ROAMING, settings.tetheringQuotaBlock(quota))
        assertEquals(2, phone.quotaNotice.shown.size)
    }

    @Test
    fun `a new period gives the hotspot back`() = runBlocking {
        phone.usage.bytes = 100_000 * mb
        assertEquals(TetheringQuotaReasons.HOME, settings.tetheringQuotaBlock(quota))

        phone.usage.bytes = 3 * mb
        assertNull(settings.tetheringQuotaBlock(quota.copy(dataPeriodStart = "2026-10-01T00:00:00+02:00")))
        assertNull(state.tetheringQuotaBlock())
    }

    @Test
    fun `a hotspot the office blocks anyway brings no notice, and without limits nothing is measured against`() = runBlocking {
        phone.usage.bytes = 500_000 * mb

        assertNull(settings.tetheringQuotaBlock(policy()))
        assertEquals(TetheringQuotaReasons.HOME, settings.tetheringQuotaBlock(quota.copy(blockTethering = true)))
        assertTrue(phone.quotaNotice.shown.isEmpty())
    }

    @Test
    fun `counters the phone cannot read never switch the hotspot off`() = runBlocking {
        phone.usage.bytes = null
        phone.roaming.bytes = null
        phone.roaming.roamingNow = true

        assertNull(settings.tetheringQuotaBlock(quota))
        settings.apply(quota)
        assertNull(settings.report().mobileDataRoamingPeriodMb)
    }

    @Test
    fun `a phone that is not device owner has no hotspot allowance`() = runBlocking {
        controller.isDeviceOwner = false
        phone.usage.bytes = 500_000 * mb

        assertNull(settings.tetheringQuotaBlock(quota))
        assertNull(state.tetheringQuotaBlock())
    }

    @Test
    fun `a new wallpaper id is downloaded, checked and applied once`() = runBlocking {
        gateway.wallpapers[WALLPAPER_ID] = image

        settings.apply(policy(wallpaper = wallpaper))
        settings.apply(policy(wallpaper = wallpaper))

        assertEquals(listOf("wallpaper:$WALLPAPER_ID"), gateway.calls)
        assertEquals(1, phone.wallpaperSetter.images.size)
        assertArrayEquals(image, phone.wallpaperSetter.images.single())
        assertEquals(WALLPAPER_ID, settings.report().wallpaperIdApplied)
        // The downloaded file does not stay behind.
        assertTrue(phone.cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an image that is not the announced one is never applied and is tried again`() = runBlocking {
        gateway.wallpapers[WALLPAPER_ID] = image.copyOf().also { it[10] = 1 }
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))
        gateway.wallpapers[WALLPAPER_ID] = image + 0
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))
        gateway.wallpapers.clear()
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))

        assertTrue(phone.wallpaperSetter.images.isEmpty())
        assertNull(settings.report().wallpaperIdApplied)
        // No company wallpaper on the phone yet: the driver's own is not locked in.
        assertNull(controller.restrictions[DeviceRestriction.SET_WALLPAPER])
        assertTrue(phone.cacheDir.listFiles().orEmpty().isEmpty())

        gateway.wallpapers[WALLPAPER_ID] = image
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))

        assertEquals(WALLPAPER_ID, settings.report().wallpaperIdApplied)
        assertEquals(true, controller.restrictions[DeviceRestriction.SET_WALLPAPER])
    }

    @Test
    fun `the block on changing the wallpaper is set after the apply and lifted while a new one is set`() = runBlocking {
        gateway.wallpapers[WALLPAPER_ID] = image
        settings.apply(policy(wallpaper = wallpaper, blockWallpaperChange = true))
        assertEquals(true, controller.restrictions[DeviceRestriction.SET_WALLPAPER])

        val nextImage = ByteArray(500) { 7 }
        val next = DeviceWallpaper(OTHER_WALLPAPER_ID, sha256(nextImage), nextImage.size.toLong())
        gateway.wallpapers[OTHER_WALLPAPER_ID] = nextImage
        settings.apply(policy(wallpaper = next, blockWallpaperChange = true))

        // Lifted for the app's own call both times, in force again afterwards.
        assertEquals(listOf<Boolean?>(false, false), phone.wallpaperSetter.blockedWhileSetting)
        assertEquals(true, controller.restrictions[DeviceRestriction.SET_WALLPAPER])
        assertEquals(OTHER_WALLPAPER_ID, settings.report().wallpaperIdApplied)

        settings.apply(policy(wallpaper = next, blockWallpaperChange = false))
        assertEquals(false, controller.restrictions[DeviceRestriction.SET_WALLPAPER])
    }

    @Test
    fun `a wallpaper the phone does not take is tried again at the next check-in`() = runBlocking {
        gateway.wallpapers[WALLPAPER_ID] = image
        phone.wallpaperSetter.works = false
        settings.apply(policy(wallpaper = wallpaper))
        assertNull(settings.report().wallpaperIdApplied)

        phone.wallpaperSetter.works = true
        settings.apply(policy(wallpaper = wallpaper))

        assertEquals(WALLPAPER_ID, settings.report().wallpaperIdApplied)
        assertEquals(2, gateway.calls.size)
    }

    @Test
    fun `no wallpaper in the policy leaves the wallpaper alone`() = runBlocking {
        settings.apply(policy(wallpaper = null, blockWallpaperChange = true))

        assertTrue(gateway.calls.isEmpty())
        assertTrue(phone.wallpaperSetter.images.isEmpty())
        // Nothing to wait for: the office only wants the wallpaper left as it is.
        assertEquals(true, controller.restrictions[DeviceRestriction.SET_WALLPAPER])
    }

    // --- §6.4 location -----------------------------------------------------------------------------------------

    @Test
    fun `without tracking no position is read or sent`() = runBlocking {
        phone.location.freshFix = fix
        phone.location.lastKnownFix = fix
        settings.apply(policy(trackLocation = false))

        assertNull(settings.report().location)
        assertNull(settings.locateIfTracking())
        assertTrue(phone.location.freshReads.isEmpty())
        assertEquals(0, phone.location.lastKnownReads)
        assertTrue(controller.grantedPermissions.isEmpty())
        assertEquals(0, controller.locationEnabled)
        assertFalse(state.locationShared.first())
    }

    private suspend fun ManagedDeviceSettings.locateIfTracking(): DeviceLocation? = if (tracksLocation()) locate() else null

    @Test
    fun `with tracking the app grants itself the permissions, turns location on and sends a position`() = runBlocking {
        phone.location.freshFix = fix
        settings.apply(policy(trackLocation = true))

        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ),
            controller.grantedPermissions.distinct(),
        )
        assertTrue(controller.locationEnabled > 0)
        assertTrue(state.locationShared.first())
        assertEquals(fix, settings.report().location)
        assertEquals(listOf(DeviceLocator.CHECK_IN_TIMEOUT_MILLIS), phone.location.freshReads)
    }

    @Test
    fun `without a new fix the newest position the phone remembers is sent`() = runBlocking {
        phone.location.lastKnownFix = fix.copy(at = TEST_NOW.minusSeconds(3_600))
        settings.apply(policy(trackLocation = true))

        assertEquals(TEST_NOW.minusSeconds(3_600), settings.report().location?.at)

        phone.location.lastKnownFix = null
        clock.now = TEST_NOW.plus(Duration.ofMinutes(15))
        assertNull(settings.report().location)
    }

    @Test
    fun `the check-ins of one contact share a fix, the next contact reads a new one`() = runBlocking {
        phone.location.freshFix = fix
        settings.apply(policy(trackLocation = true))

        settings.report()
        clock.now = TEST_NOW.plusSeconds(20)
        settings.report()
        assertEquals(1, phone.location.freshReads.size)

        clock.now = TEST_NOW.plus(Duration.ofMinutes(15))
        phone.location.freshFix = fix.copy(lat = 54.6)
        assertEquals(54.6, settings.report().location!!.lat, 0.0)
        assertEquals(2, phone.location.freshReads.size)
    }

    @Test
    fun `tracking switched off forgets what was read`() = runBlocking {
        phone.location.freshFix = fix
        settings.apply(policy(trackLocation = true))
        assertEquals(fix, settings.report().location)

        settings.apply(policy(trackLocation = false))

        assertNull(settings.report().location)
        assertFalse(settings.tracksLocation())
    }

    private companion object {
        const val WALLPAPER_ID = "3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61"
        const val OTHER_WALLPAPER_ID = "4d0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a62"
    }
}
