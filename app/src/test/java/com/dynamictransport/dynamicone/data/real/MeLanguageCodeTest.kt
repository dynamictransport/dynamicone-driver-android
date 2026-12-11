package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.core.network.DriverProfileResponseDto
import com.dynamictransport.dynamicone.core.network.MobileProfileResponseDto
import com.dynamictransport.dynamicone.feature.common.AppLanguage
import com.dynamictransport.dynamicone.domain.model.LoginResult
import com.dynamictransport.dynamicone.testing.DriverApiJson
import com.dynamictransport.dynamicone.testing.RealApiHarness
import com.dynamictransport.dynamicone.testing.RoutingDispatcher.Companion.MOBILE_API
import com.dynamictransport.dynamicone.testing.TEST_JSON
import com.dynamictransport.dynamicone.testing.jsonResponse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * `me.languageCode` (docs/30), as the backend sends it since PR #1080 (10.12.2026): the default app language from the
 * employee's citizenship. Kept for offline starts, gone after logout.
 */
class MeLanguageCodeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var h: RealApiHarness

    @Before
    fun setUp() {
        h = RealApiHarness(folder, mobileAccount = true)
    }

    @After
    fun tearDown() = h.close()

    // Shape of MobileProfileResponse after PR #1080 (synthetic values).
    private fun me(languageCode: String?) =
        """{"userId":"user-9","employeeId":"e-1","driverId":"drv-9","displayName":"Test Driver","preferredLanguageCode":null,""" +
            """"modules":["driver","hrDocuments"],"assignedVehicle":null,"photoSha256":null,"jobTitle":null,""" +
            """"languageCode":${languageCode?.let { "\"$it\"" } ?: "null"}}"""

    private fun mapped(body: String) = AccountMapping.profile(TEST_JSON.decodeFromString(MobileProfileResponseDto.serializer(), body))

    private fun signIn(languageCode: String?) = runBlocking {
        h.routes.on("POST", "$MOBILE_API/auth/login") { jsonResponse(DriverApiJson.tokens()) }
        h.routes.on("GET", "$MOBILE_API/me") { jsonResponse(me(languageCode)) }
        assertEquals(LoginResult.SUCCESS, h.auth.login("test.driver", "secret"))
    }

    @Test
    fun `the backend's language tags map to the app languages`() {
        assertEquals("uk", mapped(me("uk"))?.languageCode)
        assertEquals(AppLanguage.UKRAINIAN, AppLanguage.forTag(mapped(me("uk"))?.languageCode))
        // Countries with several languages may give a script or region (CLDR data of PayrollDocumentLanguage).
        assertEquals(AppLanguage.AZERBAIJANI, AppLanguage.forTag(mapped(me("az-Cyrl"))?.languageCode))
        assertEquals(AppLanguage.UZBEK, AppLanguage.forTag(mapped(me("uz"))?.languageCode))
        assertNull(AppLanguage.forTag(mapped(me("ka"))?.languageCode))
        assertNull(AppLanguage.forTag(mapped(me("zh-Hant"))?.languageCode))
        assertNull(mapped(me(null))?.languageCode)
        // A backend before PR #1080 sends no field at all.
        assertNull(mapped("""{"userId":"u","modules":["officeAttendance"]}""")?.languageCode)
    }

    @Test
    fun `the Driver API me carries the same field`() {
        val dto = TEST_JSON.decodeFromString(
            DriverProfileResponseDto.serializer(),
            """{"userId":"u","driverId":"drv-9","displayName":"Test Driver","preferredLanguageCode":"","assignedVehicle":null,"languageCode":"tg"}""",
        )
        assertEquals("tg", AccountMapping.profile(dto)?.languageCode)
    }

    @Test
    fun `a restored session keeps the language without network`() {
        signIn("uk")
        assertEquals("uk", runBlocking { h.auth.observeProfile().first() }?.languageCode)

        h.routes.on("GET", "$MOBILE_API/me") { MockResponse().setResponseCode(503) }
        val restarted = h.restartedAuth()
        runBlocking { restarted.restoreSession() }

        assertEquals("uk", runBlocking { restarted.observeProfile().first() }?.languageCode)
    }

    @Test
    fun `logout forgets the server language`() {
        signIn("uk")
        h.routes.on("POST", "$MOBILE_API/auth/logout") { MockResponse().setResponseCode(204) }
        runBlocking { h.auth.logout() }

        assertNull(runBlocking { h.sessionPreferences.languageCode() })
    }
}
