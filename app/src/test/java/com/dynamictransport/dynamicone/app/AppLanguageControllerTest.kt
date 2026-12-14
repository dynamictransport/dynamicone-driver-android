package com.dynamictransport.dynamicone.app

import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.UserProfile
import com.dynamictransport.dynamicone.feature.common.AppLanguage
import com.dynamictransport.dynamicone.testing.FakeAuthRepository
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** docs/30: own pick per account > `me.languageCode` (when the app has it) > phone language. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLanguageControllerTest {

    private class FakeLocales(var tag: String? = null) : AppLocales {
        val applied = mutableListOf<String?>()

        override fun current(): String? = tag

        override suspend fun apply(tag: String?) {
            applied += tag
            this.tag = tag
        }
    }

    private val auth = FakeAuthRepository().apply { driver.value = null }
    private val preferences = SessionPreferences(InMemoryPreferencesDataStore())
    private val locales = FakeLocales()

    private fun account(id: String, languageCode: String?) =
        UserProfile(id, "Test", null, null, setOf(AppModule.DRIVER), id, languageCode = languageCode)

    private fun TestScope.started(): AppLanguageController =
        AppLanguageController(auth, preferences, locales, backgroundScope).also { it.start() }

    private fun runControllerTest(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

    @Test
    fun `without a pick the app opens in the citizenship language the server chose`() = runControllerTest {
        started()
        auth.driver.value = account("uk-driver", "uk")
        assertEquals("uk", locales.tag)

        auth.driver.value = account("uz-driver", "uz-Latn")
        assertEquals("uz", locales.tag)
    }

    @Test
    fun `an own pick wins over the server and stays after signing in again`() = runControllerTest {
        val controller = started()
        auth.driver.value = account("uk-driver", "uk")
        controller.choose(AppLanguage.TURKISH)
        assertEquals("tr", locales.tag)

        auth.driver.value = null
        auth.driver.value = account("uk-driver", "uk")
        assertEquals("tr", locales.tag)
    }

    @Test
    fun `phone language is an own pick too`() = runControllerTest {
        val controller = started()
        auth.driver.value = account("uk-driver", "uk")
        controller.choose(AppLanguage.SYSTEM)
        assertNull(locales.tag)

        auth.driver.value = account("uk-driver", "uk")
        assertNull(locales.tag)
    }

    @Test
    fun `on a shared phone the next driver gets their own default, not the previous pick`() = runControllerTest {
        val controller = started()
        auth.driver.value = account("uk-driver", "uk")
        controller.choose(AppLanguage.RUSSIAN)

        auth.driver.value = null
        auth.driver.value = account("tr-driver", "tr")
        assertEquals("tr", locales.tag)

        auth.driver.value = account("uk-driver", "uk")
        assertEquals("ru", locales.tag)
    }

    @Test
    fun `a missing or unsupported server language means the phone language`() = runControllerTest {
        locales.tag = null
        started()
        auth.driver.value = account("tr-driver", "tr")
        assertEquals("tr", locales.tag)

        auth.driver.value = account("ka-driver", "ka")
        assertNull(locales.tag)

        auth.driver.value = account("tr-driver", "tr")
        auth.driver.value = account("old-server", null)
        assertNull(locales.tag)
    }

    @Test
    fun `a pick on the sign-in screen belongs to the account that signs in next`() = runControllerTest {
        val controller = started()
        controller.choose(AppLanguage.POLISH)
        assertEquals("pl", locales.tag)

        auth.driver.value = account("uk-driver", "uk")
        assertEquals("pl", locales.tag)
        assertEquals("pl", preferences.languageChoice("uk-driver"))
    }

    @Test
    fun `a language picked before this version stays the signed-in account's pick`() = runControllerTest {
        locales.tag = "ru"
        preferences.setLoggedInUser(account("uk-driver", null))
        started()
        auth.driver.value = account("uk-driver", "uk")
        assertEquals("ru", locales.tag)
        assertEquals(emptyList<String?>(), locales.applied)
    }

    @Test
    fun `the language is not set again when it does not change`() = runControllerTest {
        started()
        auth.driver.value = account("uk-driver", "uk")
        auth.driver.value = account("uk-driver", "uk").copy(displayName = "Renamed")
        assertEquals(listOf<String?>("uk"), locales.applied)
    }

    @Test
    fun `a language changed in the phone settings becomes the account's pick`() = runControllerTest {
        started()
        auth.driver.value = account("uk-driver", "uk")
        assertEquals("uk", locales.tag)

        locales.tag = "az"
        auth.driver.value = null
        auth.driver.value = account("uk-driver", "uk")
        assertEquals("az", locales.tag)
        assertEquals("az", preferences.languageChoice("uk-driver"))
    }

    @Test
    fun `a recreated activity does not start the controller twice`() = runControllerTest {
        val controller = started()
        controller.start()
        auth.driver.value = account("uk-driver", "uk")
        assertEquals(listOf<String?>("uk"), locales.applied)
    }
}
