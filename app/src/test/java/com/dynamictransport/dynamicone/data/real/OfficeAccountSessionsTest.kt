package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.mdm.AccountSignInOutcome
import com.dynamictransport.dynamicone.core.mdm.DeviceAccountReport
import com.dynamictransport.dynamicone.core.mdm.DeviceManagementStateStore
import com.dynamictransport.dynamicone.core.network.DriverHttpClients
import com.dynamictransport.dynamicone.core.network.MdmApi
import com.dynamictransport.dynamicone.core.network.MdmHttpClients
import com.dynamictransport.dynamicone.domain.model.DeviceCredential
import com.dynamictransport.dynamicone.domain.model.SessionState
import com.dynamictransport.dynamicone.testing.DriverApiJson
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.RealApiHarness
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_ID
import com.dynamictransport.dynamicone.testing.TEST_DEVICE_SECRET
import com.dynamictransport.dynamicone.testing.TEST_JSON
import com.dynamictransport.dynamicone.testing.drainRequests
import com.dynamictransport.dynamicone.testing.jsonResponse
import com.dynamictransport.dynamicone.testing.problemResponse
import com.dynamictransport.dynamicone.testing.route
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * docs/34: the office signs an account in and out on a managed phone. The session comes from `mdm/account-session`
 * with the device credential; the account's password is never involved.
 */
class OfficeAccountSessionsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var h: RealApiHarness
    private lateinit var sessions: OfficeAccountSessions

    @Before
    fun setUp() {
        h = RealApiHarness(folder)
        val credential = DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET)
        val client = MdmHttpClients.device(DriverHttpClients.base(appVersion = "0.9.0", logRequests = false)) { credential.authorization }
        val mdmApi = Retrofit.Builder()
            .baseUrl(h.server.url("/api/driver/v1/mdm/"))
            .client(client)
            .addConverterFactory(TEST_JSON.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MdmApi::class.java)
        sessions = OfficeAccountSessions({ h.auth }, mdmApi, h.tokenManager, h.sessionPreferences)
    }

    @After
    fun tearDown() = h.close()

    private fun routeSession() {
        h.routes.on("POST", "/mdm/account-session") { jsonResponse(DriverApiJson.tokens(access = "access-office", refresh = "refresh-office")) }
        h.routes.on("GET", "/me") { jsonResponse(DriverApiJson.PROFILE) }
    }

    @Test
    fun `a sign-in command opens the session with the device credential and no password`() = runBlocking {
        routeSession()

        assertEquals(AccountSignInOutcome.SIGNED_IN, sessions.signIn("cmd-7", "driver-1"))

        assertEquals(SessionState.LoggedIn("driver-1"), h.auth.sessionState.value)
        assertEquals("refresh-office", h.tokenStore.tokens?.refreshToken)
        val requests = h.server.drainRequests()
        assertEquals(listOf("POST /api/driver/v1/mdm/account-session", "GET /api/driver/v1/me"), requests.map { it.route })
        assertEquals("""{"commandId":"cmd-7"}""", requests[0].body.readUtf8())
        assertEquals(DeviceCredential(TEST_DEVICE_ID, TEST_DEVICE_SECRET).authorization, requests[0].getHeader("Authorization"))
        assertEquals("Bearer access-office", requests[1].getHeader("Authorization"))
    }

    @Test
    fun `the account that is already signed in is left alone while its session works`() = runBlocking {
        h.signIn("driver-1")
        h.auth.restoreSession()
        h.routes.on("GET", "/me") { jsonResponse(DriverApiJson.PROFILE) }

        assertEquals(AccountSignInOutcome.ALREADY_SIGNED_IN, sessions.signIn("cmd-7", "driver-1"))

        assertEquals("refresh-1", h.tokenStore.tokens?.refreshToken)
        assertTrue(h.server.drainRequests().none { it.route.endsWith("/mdm/account-session") })
    }

    @Test
    fun `a session the server ended is replaced although the same account looks signed in`() = runBlocking {
        h.signIn("driver-1")
        h.auth.restoreSession()
        h.commandDao.insert(h.storedCommand("cmd-1"))
        // The driver was signed in on another vehicle's devices, or his password was reset: this phone has not noticed.
        var ended = true
        h.routes.on("GET", "/me") { if (ended) problemResponse(401, "invalid_token") else jsonResponse(DriverApiJson.PROFILE) }
        h.routes.on("POST", "/auth/refresh") { problemResponse(401, "invalid_refresh_token") }
        h.routes.on("POST", "/mdm/account-session") {
            ended = false
            jsonResponse(DriverApiJson.tokens(access = "access-office", refresh = "refresh-office"))
        }

        assertEquals(AccountSignInOutcome.SIGNED_IN, sessions.signIn("cmd-7", "driver-1"))

        assertEquals(SessionState.LoggedIn("driver-1"), h.auth.sessionState.value)
        assertEquals("refresh-office", h.tokenStore.tokens?.refreshToken)
        // What the driver had not sent yet is still his.
        assertEquals(listOf("cmd-1"), h.commandDao.all.map { it.commandId })
        assertEquals(DeviceAccountReport(signedIn = true, userId = "driver-1", displayName = "Anna Nowak"), sessions.current())
    }

    @Test
    fun `a server that cannot be asked leaves the session alone and the command unanswered`() = runBlocking {
        h.signIn("driver-1")
        h.auth.restoreSession()
        h.routes.on("GET", "/me") { MockResponse().setResponseCode(503) }

        assertEquals(AccountSignInOutcome.OFFLINE, sessions.signIn("cmd-7", "driver-1"))

        assertEquals(SessionState.LoggedIn("driver-1"), h.auth.sessionState.value)
        assertEquals("refresh-1", h.tokenStore.tokens?.refreshToken)
        assertTrue(h.server.drainRequests().none { it.route.endsWith("/mdm/account-session") })
    }

    @Test
    fun `signing another account in ends the session of the driver who left the phone`() = runBlocking {
        h.signIn("driver-0")
        h.auth.restoreSession()
        h.routes.on("POST", "/auth/logout") { MockResponse().setResponseCode(204) }
        routeSession()

        assertEquals(AccountSignInOutcome.SIGNED_IN, sessions.signIn("cmd-7", "driver-1"))

        assertEquals(SessionState.LoggedIn("driver-1"), h.auth.sessionState.value)
        assertEquals("refresh-office", h.tokenStore.tokens?.refreshToken)
        val logout = h.server.drainRequests().single { it.route == "POST /api/driver/v1/auth/logout" }
        // The old session is revoked with its own token, before the new one is stored.
        assertEquals("Bearer access-1", logout.getHeader("Authorization"))
    }

    @Test
    fun `a session the server refuses leaves whoever is signed in untouched`() = runBlocking {
        h.signIn("driver-0")
        h.auth.restoreSession()
        h.routes.on("POST", "/mdm/account-session") { problemResponse(409, "account_session_used") }

        assertEquals(AccountSignInOutcome.FAILED, sessions.signIn("cmd-7", "driver-1"))

        assertEquals(SessionState.LoggedIn("driver-0"), h.auth.sessionState.value)
        assertEquals("refresh-1", h.tokenStore.tokens?.refreshToken)
    }

    @Test
    fun `an office sign-out ends the session and keeps what the driver has not sent yet`() = runBlocking {
        h.signIn("driver-1")
        h.auth.restoreSession()
        h.commandDao.insert(h.storedCommand("cmd-1"))
        h.routes.on("POST", "/auth/logout") { MockResponse().setResponseCode(204) }

        assertTrue(sessions.signOut())

        assertEquals(SessionState.LoggedOut, h.auth.sessionState.value)
        assertNull(h.tokenStore.tokens)
        assertEquals(listOf("cmd-1"), h.commandDao.all.map { it.commandId })
        // Nobody is signed in any more: a second command changes nothing.
        assertFalse(sessions.signOut())
    }

    @Test
    fun `every check-in tells the office who is signed in`() = runBlocking {
        val gateway = FakeDeviceManagementGateway()
        val managed = ManagedDeviceHarness(DeviceManagementStateStore(InMemoryPreferencesDataStore()), gateway = gateway, accounts = sessions)

        managed.checkIns.send()
        h.signIn("driver-1")
        managed.checkIns.send()

        assertEquals(DeviceAccountReport(signedIn = false, userId = null, displayName = null), sessions.copyOfFirst(gateway, 0))
        assertEquals(DeviceAccountReport(signedIn = true, userId = "driver-1", displayName = "Anna Nowak"), sessions.copyOfFirst(gateway, 1))
        assertEquals("Anna Nowak", h.sessionPreferences.displayName())
        assertEquals(2, gateway.managedReports.size)
    }

    private fun OfficeAccountSessions.copyOfFirst(gateway: FakeDeviceManagementGateway, index: Int): DeviceAccountReport {
        val report = gateway.managedReports[index]
        return DeviceAccountReport(report.accountSignedIn == true, report.accountUserId, report.accountDisplayName)
    }
}
