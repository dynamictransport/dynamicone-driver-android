package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.mdm.managedDeviceKind
import com.dynamictransport.dynamicone.core.network.DriverHttpClients
import com.dynamictransport.dynamicone.core.network.MdmApi
import com.dynamictransport.dynamicone.core.network.MdmErrorCodes
import com.dynamictransport.dynamicone.core.network.MdmHttpClients
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.BeaconPosition
import com.dynamictransport.dynamicone.domain.model.BeaconReport
import com.dynamictransport.dynamicone.domain.model.BeaconSighting
import com.dynamictransport.dynamicone.domain.model.DeviceCommandResult
import com.dynamictransport.dynamicone.domain.model.DeviceCommandTypes
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.DeviceLocation
import com.dynamictransport.dynamicone.domain.model.DeviceManagedReport
import com.dynamictransport.dynamicone.domain.model.SimChanges
import com.dynamictransport.dynamicone.domain.model.SimEvent
import com.dynamictransport.dynamicone.domain.model.CellularConnection
import com.dynamictransport.dynamicone.domain.model.ConnectionOutage
import com.dynamictransport.dynamicone.domain.model.ConnectionReport
import com.dynamictransport.dynamicone.domain.model.ConnectionState
import com.dynamictransport.dynamicone.domain.model.ConnectionTransports
import com.dynamictransport.dynamicone.domain.model.OutageCauses
import com.dynamictransport.dynamicone.domain.model.SimReport
import com.dynamictransport.dynamicone.domain.model.SimSlot
import com.dynamictransport.dynamicone.domain.model.SimStates
import com.dynamictransport.dynamicone.domain.model.DeviceWallpaper
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_ID
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_SECRET
import com.dynamictransport.dynamicone.testing.TEST_JSON
import com.dynamictransport.dynamicone.testing.deviceStatus
import com.dynamictransport.dynamicone.testing.jsonResponse
import com.dynamictransport.dynamicone.testing.problemResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.time.Instant

/**
 * The MDM endpoints as docs/29 §3 describes them, through the production client stack: paths below
 * `/api/driver/v1/mdm/`, the request bodies, the device credential header and the error codes.
 */
class MdmApiContractTest {

    private val server = MockWebServer()
    private var credential: DeviceCredential? = DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET)
    private lateinit var gateway: ApiDeviceManagementGateway

    @Before
    fun setUp() {
        server.start()
        val client = MdmHttpClients.device(DriverHttpClients.base(appVersion = "0.3.0", logRequests = false)) { credential?.authorization }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/api/driver/v1/mdm/"))
            .client(client)
            .addConverterFactory(TEST_JSON.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MdmApi::class.java)
        gateway = ApiDeviceManagementGateway(api)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun RecordedRequest.json(): JsonObject = TEST_JSON.parseToJsonElement(body.readUtf8()).jsonObject

    @Test
    fun `the check-in names the signed-in account and leaves the fields out when the build reports none`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))

        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport(accountSignedIn = true, accountUserId = "user-7", accountDisplayName = "Anna Nowak"))
        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport.NONE)

        val named = server.takeRequest().json()
        assertTrue(named.getValue("accountSignedIn").jsonPrimitive.boolean)
        assertEquals("user-7", named.getValue("accountUserId").jsonPrimitive.content)
        assertEquals("Anna Nowak", named.getValue("accountDisplayName").jsonPrimitive.content)
        val silent = server.takeRequest().json()
        assertFalse("accountSignedIn" in silent)
        assertFalse("accountUserId" in silent)
    }

    @Test
    fun `enrolment sends the code and the device facts without any credential`() = runBlocking {
        server.enqueue(jsonResponse("""{"deviceId":"$TEST_DEVICE_ID","deviceSecret":"$TEST_DEVICE_SECRET","checkInSeconds":900}"""))

        val enrollment = gateway.enroll("K7Q2-M9XD", "install-1", deviceStatus())

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/driver/v1/mdm/enroll", request.requestUrl?.encodedPath)
        assertNull("enrolment must not carry a credential", request.getHeader("Authorization"))
        val body = request.json()
        assertEquals("K7Q2-M9XD", body.getValue("enrollmentCode").jsonPrimitive.content)
        assertEquals("install-1", body.getValue("installationId").jsonPrimitive.content)
        assertEquals("HAMMER", body.getValue("manufacturer").jsonPrimitive.content)
        assertEquals("Iron 5", body.getValue("model").jsonPrimitive.content)
        assertEquals("SN-0001", body.getValue("serialNumber").jsonPrimitive.content)
        assertEquals("14", body.getValue("osVersion").jsonPrimitive.content)
        assertEquals(34, body.getValue("sdkInt").jsonPrimitive.int)
        assertEquals("0.3.0", body.getValue("appVersion").jsonPrimitive.content)
        assertEquals(4, body.getValue("appVersionCode").jsonPrimitive.int)
        assertTrue(body.getValue("isDeviceOwner").jsonPrimitive.boolean)
        assertEquals(TEST_DEVICE_ID, enrollment.credential.deviceId)
        assertEquals(TEST_DEVICE_SECRET, enrollment.credential.deviceSecret)
        assertEquals(900L, enrollment.checkInSeconds)
    }

    @Test
    fun `a tablet names itself at enrolment and at every check-in so the server does not treat it as a phone`() = runBlocking {
        server.enqueue(jsonResponse("""{"deviceId":"$TEST_DEVICE_ID","deviceSecret":"$TEST_DEVICE_SECRET","checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"deviceId":"$TEST_DEVICE_ID","deviceSecret":"$TEST_DEVICE_SECRET","checkInSeconds":900}"""))

        gateway.enroll("K7Q2-M9XD", "install-1", deviceStatus(deviceKind = "tablet"))
        gateway.checkIn(deviceStatus(deviceKind = "tablet"), null, null)
        gateway.enroll("K7Q2-M9XD", "install-2", deviceStatus())

        assertEquals("tablet", server.takeRequest().json().getValue("deviceKind").jsonPrimitive.content)
        assertEquals("tablet", server.takeRequest().json().getValue("deviceKind").jsonPrimitive.content)
        assertEquals("phone", server.takeRequest().json().getValue("deviceKind").jsonPrimitive.content)
    }

    @Test
    fun `the wide truck screen is a tablet for device management and everything else a phone`() {
        assertEquals("tablet", managedDeviceKind("vehicleTablet"))
        assertEquals("phone", managedDeviceKind("phone"))
        assertEquals("phone", managedDeviceKind("something new"))
    }

    @Test
    fun `a phone that is not device owner enrols without a serial number`() = runBlocking {
        server.enqueue(jsonResponse("""{"deviceId":"$TEST_DEVICE_ID","deviceSecret":"$TEST_DEVICE_SECRET","checkInSeconds":900}"""))

        gateway.enroll("K7Q2-M9XD", "install-1", deviceStatus(isDeviceOwner = false, serialNumber = null))

        val body = server.takeRequest().json()
        assertFalse(body.getValue("isDeviceOwner").jsonPrimitive.boolean)
        assertFalse("serialNumber" in body)
    }

    @Test
    fun `an unknown code is a 404 with enrollment_code_invalid`() = runBlocking {
        server.enqueue(problemResponse(404, MdmErrorCodes.ENROLLMENT_CODE_INVALID))

        try {
            gateway.enroll("K7Q2-M9XD", "install-1", deviceStatus())
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals(MdmErrorCodes.ENROLLMENT_CODE_INVALID, e.problem?.code)
        }
    }

    @Test
    fun `the credential header is Device with the id as 32 hex digits and the secret`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900,"commands":[]}"""))

        gateway.checkIn(deviceStatus(), pushToken = "fcm-1", policyVersionApplied = 3)

        val request = server.takeRequest()
        assertEquals("Device 6f1d2c3b4a594e6f8a7b9c0d1e2f3a4b.$TEST_DEVICE_SECRET", request.getHeader("Authorization"))
        assertEquals("android", request.getHeader("X-Platform"))
    }

    @Test
    fun `check-in reports the device state and reads the policy and the commands`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """
                {
                  "checkInSeconds": 1800,
                  "policy": {"version": 3, "blockFactoryReset": true, "blockUnknownSources": true, "blockUsbFileTransfer": false,
                             "blockSafeBoot": true, "blockAddUser": true},
                  "commands": [
                    {"id": "c-1", "type": "ring", "payload": {"seconds": 60}, "expiresAt": "2026-11-11T12:00:00Z"},
                    {"id": "c-2", "type": "remoteSession.request",
                     "payload": {"sessionId": "s-1", "requestedBy": "Erkan Barlaz", "expiresAt": "2026-11-11T12:01:30Z"},
                     "expiresAt": "2026-11-11T12:01:30Z"},
                    {"id": "c-3", "type": "sync", "payload": {}, "expiresAt": null},
                    {"type": "lock"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val reply = gateway.checkIn(deviceStatus(), pushToken = "fcm-1", policyVersionApplied = 3)

        val request = server.takeRequest()
        assertEquals("/api/driver/v1/mdm/check-in", request.requestUrl?.encodedPath)
        val body = request.json()
        assertEquals("0.3.0", body.getValue("appVersion").jsonPrimitive.content)
        assertEquals(4, body.getValue("appVersionCode").jsonPrimitive.int)
        assertEquals("2026-08-05", body.getValue("securityPatch").jsonPrimitive.content)
        assertTrue(body.getValue("isDeviceOwner").jsonPrimitive.boolean)
        assertFalse(body.getValue("accessibilityEnabled").jsonPrimitive.boolean)
        assertEquals(81, body.getValue("batteryPercent").jsonPrimitive.int)
        assertFalse(body.getValue("isCharging").jsonPrimitive.boolean)
        assertEquals("wifi", body.getValue("networkType").jsonPrimitive.content)
        assertEquals(41_200L, body.getValue("storageFreeMb").jsonPrimitive.long)
        assertEquals(118_000L, body.getValue("storageTotalMb").jsonPrimitive.long)
        assertEquals("fcm-1", body.getValue("pushToken").jsonPrimitive.content)
        assertEquals("tr-TR", body.getValue("locale").jsonPrimitive.content)
        assertEquals(3, body.getValue("policyVersionApplied").jsonPrimitive.int)

        assertEquals(1_800L, reply.checkInSeconds)
        val policy = reply.policy!!
        assertEquals(3, policy.version)
        assertTrue(policy.blockFactoryReset && policy.blockUnknownSources && policy.blockSafeBoot && policy.blockAddUser)
        assertFalse(policy.blockUsbFileTransfer)
        // A command without an id cannot be answered: it is dropped.
        assertEquals(listOf("c-1", "c-2", "c-3"), reply.commands.map { it.id })
        assertEquals(DeviceCommandTypes.RING, reply.commands[0].type)
        assertEquals("60", reply.commands[0].payload["seconds"])
        assertEquals(Instant.parse("2026-11-11T12:00:00Z"), reply.commands[0].expiresAt)
        assertEquals("Erkan Barlaz", reply.commands[1].payload["requestedBy"])
        assertEquals("s-1", reply.commands[1].payload["sessionId"])
        assertNull(reply.commands[2].expiresAt)
    }

    @Test
    fun `check-in reports mobile data, wallpaper and location and reads the fields of the new policy`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """
                {
                  "checkInSeconds": 900,
                  "policy": {"version": 4, "blockFactoryReset": true,
                             "blockDataRoaming": true, "blockWallpaperChange": true, "restrictMobileData": false,
                             "blockAppInstall": true,
                             "blockTethering": true,
                             "tetheringDataLimitMb": 102400, "tetheringRoamingDataLimitMb": 51200,
                             "blockDebugging": true,
                             "restAlarm": true,
                             "bluetoothOn": false,
                             "mobileDataLimitMb": 5000, "dataPeriodStart": "2026-12-01T00:00:00+01:00",
                             "dataAllowedPackages": ["com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.maps"],
                             "trackLocation": true,
                             "wallpaper": {"id": "3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61",
                                           "sha256": "AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12AB12", "sizeBytes": 412345}},
                  "commands": [{"id": "c-1", "type": "locate", "expiresAt": "2026-12-03T14:10:00Z"}]
                }
                """.trimIndent(),
            ),
        )

        val reply = gateway.checkIn(
            deviceStatus(),
            pushToken = "fcm-1",
            policyVersionApplied = 3,
            managed = DeviceManagedReport(
                mobileDataPeriodMb = 1_234,
                mobileDataPeriodStart = "2026-12-01T00:00:00+01:00",
                mobileDataRestricted = false,
                mobileDataRoamingPeriodMb = 321,
                tetheringQuotaBlock = "roaming",
                bluetoothOn = false,
                wallpaperIdApplied = "3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61",
                location = DeviceLocation(54.5189, 18.5305, 12.5, Instant.parse("2026-12-03T14:05:00Z")),
            ),
        )

        val body = server.takeRequest().json()
        assertEquals(1_234L, body.getValue("mobileDataPeriodMb").jsonPrimitive.long)
        assertEquals("2026-12-01T00:00:00+01:00", body.getValue("mobileDataPeriodStart").jsonPrimitive.content)
        assertFalse(body.getValue("mobileDataRestricted").jsonPrimitive.boolean)
        assertEquals(321L, body.getValue("mobileDataRoamingPeriodMb").jsonPrimitive.long)
        assertEquals("roaming", body.getValue("tetheringQuotaBlock").jsonPrimitive.content)
        assertEquals("false", body.getValue("bluetoothOn").jsonPrimitive.content)
        assertEquals("3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", body.getValue("wallpaperIdApplied").jsonPrimitive.content)
        val location = body.getValue("location").jsonObject
        assertEquals(54.5189, location.getValue("lat").jsonPrimitive.double, 0.0)
        assertEquals(18.5305, location.getValue("lon").jsonPrimitive.double, 0.0)
        assertEquals(12.5, location.getValue("accuracyM").jsonPrimitive.double, 0.0)
        assertEquals("2026-12-03T14:05:00Z", location.getValue("at").jsonPrimitive.content)

        val policy = reply.policy!!
        assertTrue(policy.blockDataRoaming && policy.blockWallpaperChange && policy.trackLocation)
        assertTrue(policy.blockAppInstall)
        assertTrue(policy.blockTethering)
        assertEquals(102_400L, policy.tetheringDataLimitMb)
        assertEquals(51_200L, policy.tetheringRoamingDataLimitMb)
        assertTrue(policy.blockDebugging)
        assertTrue(policy.restAlarm)
        assertFalse(policy.keepBluetoothOn)
        assertFalse(policy.restrictMobileData)
        assertEquals(5_000L, policy.mobileDataLimitMb)
        assertEquals("2026-12-01T00:00:00+01:00", policy.dataPeriodStart)
        assertEquals(listOf("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.maps"), policy.dataAllowedPackages)
        assertEquals(
            DeviceWallpaper("3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", "ab12".repeat(16), 412_345),
            policy.wallpaper,
        )
        assertEquals(DeviceCommandTypes.LOCATE, reply.commands.single().type)
    }

    @Test
    fun `the trailer tags heard go to mdm beacons with the position of the hearing`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        val heardAt = Instant.parse("2026-12-17T10:15:28Z")

        gateway.reportBeacons(
            BeaconReport(
                BeaconPosition(52.1935, 20.93887, 8.0, 43.2, Instant.parse("2026-12-17T10:15:30Z")),
                listOf(BeaconSighting("7C:D9:F4:16:CB:4F", -58, heardAt, "0201060C094D50315F31323334353637")),
            ),
        )
        gateway.reportBeacons(BeaconReport(null, listOf(BeaconSighting("7C:D9:F4:0B:B6:96", -91, heardAt, null))))

        val request = server.takeRequest()
        assertEquals("/api/driver/v1/mdm/beacons", request.path)
        assertEquals("POST", request.method)
        assertTrue(request.getHeader("Authorization")!!.startsWith("Device "))
        val body = request.json()
        val position = body.getValue("position").jsonObject
        assertEquals(52.1935, position.getValue("lat").jsonPrimitive.double, 0.0)
        assertEquals(20.93887, position.getValue("lon").jsonPrimitive.double, 0.0)
        assertEquals(8.0, position.getValue("accuracyM").jsonPrimitive.double, 0.0)
        assertEquals(43.2, position.getValue("speedKmh").jsonPrimitive.double, 0.0)
        assertEquals("2026-12-17T10:15:30Z", position.getValue("at").jsonPrimitive.content)
        val sighting = body.getValue("sightings").jsonArray.single().jsonObject
        assertEquals("7C:D9:F4:16:CB:4F", sighting.getValue("mac").jsonPrimitive.content)
        assertEquals(-58, sighting.getValue("rssi").jsonPrimitive.int)
        assertEquals("2026-12-17T10:15:28Z", sighting.getValue("at").jsonPrimitive.content)
        assertEquals("0201060C094D50315F31323334353637", sighting.getValue("data").jsonPrimitive.content)

        // A phone the office does not track sends no position.
        val bare = server.takeRequest().json()
        assertFalse(bare["position"] is JsonObject)
        assertEquals(1, bare.getValue("sightings").jsonArray.size)
    }

    @Test
    fun `the policy says whether the phone listens for trailer tags`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 4, "beaconScan": true}}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 4}}"""))

        assertTrue(gateway.checkIn(deviceStatus(), null, null).policy!!.beaconScan)
        // An older server knows nothing of it: the phone does not listen.
        assertFalse(gateway.checkIn(deviceStatus(), null, null).policy!!.beaconScan)
    }

    @Test
    fun `an older server and a phone that is not device owner know nothing of the new fields`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900,"policy":{"version":3,"blockFactoryReset":true},"commands":[]}"""))
        server.enqueue(
            jsonResponse(
                """{"policy":{"version":3,"mobileDataLimitMb":null,"dataPeriodStart":null,"dataAllowedPackages":null,
                   "wallpaper":{"id":"../enroll","sha256":"xyz","sizeBytes":10}}}""",
            ),
        )

        val old = gateway.checkIn(deviceStatus(isDeviceOwner = false), pushToken = null, policyVersionApplied = null).policy!!

        val body = server.takeRequest().json()
        for (field in listOf("mobileDataPeriodMb", "mobileDataPeriodStart", "mobileDataRestricted", "wallpaperIdApplied", "location")) {
            assertFalse(field, field in body)
        }
        assertFalse(old.blockDataRoaming || old.blockWallpaperChange || old.restrictMobileData || old.trackLocation)
        assertFalse(old.blockAppInstall)
        assertFalse(old.blockTethering)
        assertNull(old.tetheringDataLimitMb)
        assertNull(old.tetheringRoamingDataLimitMb)
        assertFalse(old.blockDebugging)
        // docs/29 §22: a server that does not know the switch leaves the wake-up alarm off.
        assertFalse(old.restAlarm)
        // docs/29 §24: a server that does not know the switch gets Bluetooth kept on.
        assertTrue(old.keepBluetoothOn)
        assertNull(old.mobileDataLimitMb)
        assertNull(old.dataPeriodStart)
        assertTrue(old.dataAllowedPackages.isEmpty())
        assertNull(old.wallpaper)

        // Nulls are as good as missing; a wallpaper the phone could not check is no wallpaper.
        val nulls = gateway.checkIn(deviceStatus(), pushToken = null, policyVersionApplied = null).policy!!
        assertNull(nulls.mobileDataLimitMb)
        assertTrue(nulls.dataAllowedPackages.isEmpty())
        assertNull(nulls.wallpaper)
    }

    @Test
    fun `a wallpaper is downloaded as a stream with the device credential`() = runBlocking {
        val image = ByteArray(50_000) { (it % 251).toByte() }
        server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(image)))
        server.enqueue(problemResponse(404, MdmErrorCodes.WALLPAPER_NOT_FOUND))
        val target = File.createTempFile("wallpaper", ".img").apply { deleteOnExit() }

        gateway.downloadWallpaper("3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", target, maxBytes = image.size + 1L)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/driver/v1/mdm/wallpapers/3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", request.requestUrl?.encodedPath)
        assertEquals("Device 6f1d2c3b4a594e6f8a7b9c0d1e2f3a4b.$TEST_DEVICE_SECRET", request.getHeader("Authorization"))
        assertArrayEquals(image, target.readBytes())

        try {
            gateway.downloadWallpaper("3c0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", target, maxBytes = 100)
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals(MdmErrorCodes.WALLPAPER_NOT_FOUND, e.problem?.code)
        }
    }

    @Test
    fun `a retired device gets 401 device_not_enrolled`() = runBlocking {
        server.enqueue(problemResponse(401, MdmErrorCodes.DEVICE_NOT_ENROLLED))

        try {
            gateway.checkIn(deviceStatus(), pushToken = null, policyVersionApplied = null)
            fail("expected Unauthorized")
        } catch (e: RemoteException.Unauthorized) {
            assertEquals(MdmErrorCodes.DEVICE_NOT_ENROLLED, e.problem?.code)
        }
        // No token refresh, no second attempt: this client knows nothing about the account session.
        assertEquals(1, server.requestCount)
        val body = server.takeRequest().json()
        assertFalse("pushToken" in body)
        assertFalse("policyVersionApplied" in body)
    }

    @Test
    fun `a command result is posted to its command with status and detail`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))

        gateway.postCommandResult("c-1", DeviceCommandResult.unsupported("not_device_owner"))
        gateway.postCommandResult("c-2", DeviceCommandResult.succeeded())

        val first = server.takeRequest()
        assertEquals("POST", first.method)
        assertEquals("/api/driver/v1/mdm/commands/c-1/result", first.requestUrl?.encodedPath)
        assertTrue(first.getHeader("Authorization")!!.startsWith("Device "))
        val body = first.json()
        assertEquals("unsupported", body.getValue("status").jsonPrimitive.content)
        assertEquals("not_device_owner", body.getValue("detail").jsonPrimitive.content)
        val second = server.takeRequest().json()
        assertEquals("succeeded", second.getValue("status").jsonPrimitive.content)
        assertFalse("detail" in second)
    }

    @Test
    fun `a result for a command of another device is a 404 with command_not_found`() = runBlocking {
        server.enqueue(problemResponse(404, MdmErrorCodes.COMMAND_NOT_FOUND))

        try {
            gateway.postCommandResult("c-9", DeviceCommandResult.succeeded())
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals(MdmErrorCodes.COMMAND_NOT_FOUND, e.problem?.code)
        }
    }

    @Test
    fun `declining a remote session posts to the session`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        gateway.declineRemoteSession("s-1")

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/driver/v1/mdm/remote-sessions/s-1/decline", request.requestUrl?.encodedPath)
        assertTrue(request.getHeader("Authorization")!!.startsWith("Device "))
    }

    @Test
    fun `an app release is downloaded as a stream into the file with the device credential`() = runBlocking {
        val apk = ByteArray(200_000) { (it % 251).toByte() }
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody(Buffer().write(apk)),
        )
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }

        gateway.downloadAppRelease("0b0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", target, maxBytes = apk.size + 1L)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/driver/v1/mdm/app-releases/0b0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61/download", request.requestUrl?.encodedPath)
        assertEquals("Device 6f1d2c3b4a594e6f8a7b9c0d1e2f3a4b.$TEST_DEVICE_SECRET", request.getHeader("Authorization"))
        assertArrayEquals(apk, target.readBytes())
    }

    @Test
    fun `a download never writes more than the announced size`() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(50_000))))
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }

        gateway.downloadAppRelease("r-1", target, maxBytes = 10_001)

        assertEquals(10_001L, target.length())
    }

    @Test
    fun `a removed release is a 404 with app_release_not_found and a retired device a 401`() = runBlocking {
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }
        server.enqueue(problemResponse(404, MdmErrorCodes.APP_RELEASE_NOT_FOUND))
        server.enqueue(problemResponse(401, MdmErrorCodes.DEVICE_NOT_ENROLLED))

        try {
            gateway.downloadAppRelease("r-1", target, maxBytes = 100)
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals("app_release_not_found", e.problem?.code)
        }
        try {
            gateway.downloadAppRelease("r-1", target, maxBytes = 100)
            fail("expected Unauthorized")
        } catch (e: RemoteException.Unauthorized) {
            assertEquals(MdmErrorCodes.DEVICE_NOT_ENROLLED, e.problem?.code)
        }
        assertEquals(0L, target.length())
    }

    @Test
    fun `a download that breaks off is a failure, never a short file taken for the whole`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(Buffer().write(ByteArray(50_000)))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }

        try {
            gateway.downloadAppRelease("r-1", target, maxBytes = 50_001)
            fail("expected Offline")
        } catch (_: RemoteException.Offline) {
            // The caller keeps the part or deletes the file.
        }
    }

    @Test
    fun `a part of an app release is continued - the rest is asked for and appended`() = runBlocking {
        val apk = ByteArray(60_000) { (it % 251).toByte() }
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }
        target.writeBytes(apk.copyOf(25_000))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 25000-59999/60000")
                .setBody(Buffer().write(apk.copyOfRange(25_000, 60_000))),
        )

        gateway.downloadAppRelease("r-1", target, maxBytes = apk.size + 1L)

        assertEquals("bytes=25000-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(apk, target.readBytes())
    }

    @Test
    fun `an empty file is asked for whole, without a range`() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(1_000))))
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }

        gateway.downloadAppRelease("r-1", target, maxBytes = 1_001)

        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `a server that does not know ranges sends the whole file and the part is written over`() = runBlocking {
        val apk = ByteArray(60_000) { (it % 251).toByte() }
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }
        target.writeBytes(ByteArray(25_000) { 7 })
        server.enqueue(MockResponse().setBody(Buffer().write(apk)))

        gateway.downloadAppRelease("r-1", target, maxBytes = apk.size + 1L)

        assertArrayEquals(apk, target.readBytes())
    }

    @Test
    fun `another range than the one asked for is refused and the part is left as it was`() = runBlocking {
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }
        target.writeBytes(ByteArray(25_000) { 7 })
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-59999/60000")
                .setBody(Buffer().write(ByteArray(60_000))),
        )

        try {
            gateway.downloadAppRelease("r-1", target, maxBytes = 60_001)
            fail("expected InvalidResponse")
        } catch (_: RemoteException.InvalidResponse) {
            assertEquals(25_000L, target.length())
        }
    }

    @Test
    fun `a part the server calls out of range is replaced by the whole file`() = runBlocking {
        val apk = ByteArray(20_000) { (it % 251).toByte() }
        val target = File.createTempFile("release", ".apk").apply { deleteOnExit() }
        target.writeBytes(ByteArray(25_000) { 7 })
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */20000"))
        server.enqueue(MockResponse().setBody(Buffer().write(apk)))

        gateway.downloadAppRelease("r-1", target, maxBytes = 30_000)

        assertEquals("bytes=25000-", server.takeRequest().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))
        assertArrayEquals(apk, target.readBytes())
    }

    @Test
    fun `the APK of another app and the wallpaper are never continued`() = runBlocking {
        val target = File.createTempFile("package", ".apk").apply { deleteOnExit() }
        target.writeBytes(ByteArray(500) { 7 })
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(1_000))))

        gateway.downloadAppPackage("0b0f4c1e-52a8-4f0e-9a43-7d1c5e8f2a61", target, maxBytes = 1_001)

        assertNull(server.takeRequest().getHeader("Range"))
        assertArrayEquals(ByteArray(1_000), target.readBytes())
    }

    @Test
    fun `without a stored credential no authorization is invented`() = runBlocking {
        credential = null
        server.enqueue(problemResponse(401, MdmErrorCodes.DEVICE_NOT_ENROLLED))

        try {
            gateway.checkIn(deviceStatus(), pushToken = null, policyVersionApplied = null)
            fail("expected Unauthorized")
        } catch (_: RemoteException.Unauthorized) {
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `the policy carries the set-up steps, and an older server or an empty set-up asks for none`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"checkInSeconds": 900, "policy": {"version": 5, "setup": {"googleAccount": " dyna16.dynamic@example.com ",
                    "apps": ["com.whatsapp", "not a package", "com.whatsapp", "de.example.conroo"]}}}""",
            ),
        )
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 5, "setup": {"googleAccount": "", "apps": []}}}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 5}}"""))

        val setup = gateway.checkIn(deviceStatus(), null, null).policy!!.setup!!
        assertEquals("dyna16.dynamic@example.com", setup.googleAccount)
        assertEquals(listOf("com.whatsapp", "de.example.conroo"), setup.apps)
        assertNull(gateway.checkIn(deviceStatus(), null, null).policy!!.setup)
        assertNull(gateway.checkIn(deviceStatus(), null, null).policy!!.setup)
    }

    @Test
    fun `the policy carries the default contacts, and an older server manages none`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"checkInSeconds": 900, "policy": {"version": 5, "contacts": [
                    {"id": "c1", "name": " Office ", "phone": "+48 600 100 200"},
                    {"id": "c1", "name": "Twice", "phone": "+48600100201"},
                    {"id": "c2", "name": "No number", "phone": "call me"},
                    {"id": "", "name": "No id", "phone": "+48600100202"},
                    {"id": "c3", "name": "", "phone": "+48600100203"}]}}""",
            ),
        )
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 5, "contacts": []}}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds": 900, "policy": {"version": 5}}"""))

        val contacts = gateway.checkIn(deviceStatus(), null, null).policy!!.contacts!!
        assertEquals(listOf(Triple("c1", "Office", "+48 600 100 200")), contacts.map { Triple(it.id, it.name, it.phone) })
        assertEquals(emptyList<Any>(), gateway.checkIn(deviceStatus(), null, null).policy!!.contacts)
        assertNull(gateway.checkIn(deviceStatus(), null, null).policy!!.contacts)
    }

    @Test
    fun `the check-in carries the SIM slots and the unsent changes, and leaves the field out without a SIM slot`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        val sim = SimReport(
            slots = listOf(SimSlot(0, SimStates.PRESENT, "Play", "8948069876543210987"), SimSlot(1, SimStates.ABSENT)),
            events = listOf(
                SimEvent("e1", 0, SimChanges.REMOVED, Instant.parse("2026-12-27T10:15:00Z")),
                SimEvent("e2", 0, SimChanges.INSERTED, Instant.parse("2026-12-27T10:42:10Z"), "Play", "8948069876543210987"),
            ),
        )

        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport(sim = sim))
        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport.NONE)

        val sent = server.takeRequest().json().getValue("sim").jsonObject
        assertEquals(
            TEST_JSON.parseToJsonElement(
                """[{"slot":0,"state":"present","carrier":"Play","iccid":"8948069876543210987"},{"slot":1,"state":"absent"}]""",
            ),
            sent.getValue("slots"),
        )
        assertEquals(
            TEST_JSON.parseToJsonElement(
                """[{"id":"e1","slot":0,"change":"removed","at":"2026-12-27T10:15:00Z"},
                    {"id":"e2","slot":0,"change":"inserted","at":"2026-12-27T10:42:10Z","carrier":"Play","iccid":"8948069876543210987"}]""",
            ),
            sent.getValue("events"),
        )
        assertFalse("sim" in server.takeRequest().json())
    }

    @Test
    fun `the check-in carries the connection and the unsent outages, and leaves the field out without them`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        val cellular = CellularConnection("Telekom.de", "4g", 3, roaming = false, dataEnabled = true, dataRoamingEnabled = true, simPresent = true)
        val connection = ConnectionReport(
            state = ConnectionState(ConnectionTransports.CELLULAR, validated = true, airplaneMode = false, cellular = cellular),
            roundTripMs = 412,
            outages = listOf(ConnectionOutage("o1", Instant.parse("2026-12-28T10:15:00Z"), Instant.parse("2026-12-28T10:42:10Z"), OutageCauses.NO_SIGNAL)),
        )
        // A Wi-Fi tablet in its first check-in: no SIM, no time measured, nothing to tell.
        val tablet = ConnectionReport(ConnectionState(ConnectionTransports.WIFI, validated = true), roundTripMs = null, outages = emptyList())

        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport(connection = connection))
        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport(connection = tablet))
        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport.NONE)

        assertEquals(
            TEST_JSON.parseToJsonElement(
                """{"transport":"cellular","validated":true,"airplaneMode":false,
                    "cellular":{"operator":"Telekom.de","generation":"4g","signalLevel":3,"roaming":false,"dataEnabled":true,"dataRoamingEnabled":true},
                    "roundTripMs":412,
                    "outages":[{"id":"o1","from":"2026-12-28T10:15:00Z","to":"2026-12-28T10:42:10Z","cause":"no_signal"}]}""",
            ),
            server.takeRequest().json().getValue("connection"),
        )
        assertEquals(
            TEST_JSON.parseToJsonElement("""{"transport":"wifi","validated":true,"airplaneMode":false,"outages":[]}"""),
            server.takeRequest().json().getValue("connection"),
        )
        assertFalse("connection" in server.takeRequest().json())
    }

    @Test
    fun `the check-in names the Google account that was added on the phone and leaves the field out before`() = runBlocking {
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))
        server.enqueue(jsonResponse("""{"checkInSeconds":900}"""))

        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport(googleAccountAdded = "dyna16.dynamic@example.com"))
        gateway.checkIn(deviceStatus(), null, null, DeviceManagedReport.NONE)

        assertEquals("dyna16.dynamic@example.com", server.takeRequest().json().getValue("googleAccountAdded").jsonPrimitive.content)
        assertFalse("googleAccountAdded" in server.takeRequest().json())
    }

    @Test
    fun `another app is downloaded from app-packages as a stream with the device credential`() = runBlocking {
        val apk = ByteArray(120_000) { (it % 251).toByte() }
        server.enqueue(MockResponse().setHeader("Content-Type", "application/vnd.android.package-archive").setBody(Buffer().write(apk)))
        server.enqueue(problemResponse(404, MdmErrorCodes.APP_PACKAGE_NOT_FOUND))
        val target = File.createTempFile("package", ".apk").apply { deleteOnExit() }

        gateway.downloadAppPackage("3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0", target, maxBytes = apk.size + 1L)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/driver/v1/mdm/app-packages/3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0/download", request.requestUrl?.encodedPath)
        assertEquals("Device 6f1d2c3b4a594e6f8a7b9c0d1e2f3a4b.$TEST_DEVICE_SECRET", request.getHeader("Authorization"))
        assertArrayEquals(apk, target.readBytes())
        try {
            gateway.downloadAppPackage("3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0", target, maxBytes = 100)
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals("app_package_not_found", e.problem?.code)
        }
    }

    @Test
    fun `the office's PDF is downloaded from print-documents as a stream with the device credential`() = runBlocking {
        val pdf = ByteArray(90_000) { (it % 241).toByte() }
        server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(pdf)))
        server.enqueue(problemResponse(404, "print_document_not_found"))
        val target = File.createTempFile("document", ".pdf").apply { deleteOnExit() }

        gateway.downloadPrintDocument("7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", target, maxBytes = pdf.size + 1L)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/driver/v1/mdm/print-documents/7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f/download", request.requestUrl?.encodedPath)
        assertEquals("Device 6f1d2c3b4a594e6f8a7b9c0d1e2f3a4b.$TEST_DEVICE_SECRET", request.getHeader("Authorization"))
        assertNull(request.getHeader("Range"))
        assertArrayEquals(pdf, target.readBytes())
        try {
            gateway.downloadPrintDocument("7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f", target, maxBytes = 100)
            fail("expected NotFound")
        } catch (e: RemoteException.NotFound) {
            assertEquals("print_document_not_found", e.problem?.code)
        }
    }
}
