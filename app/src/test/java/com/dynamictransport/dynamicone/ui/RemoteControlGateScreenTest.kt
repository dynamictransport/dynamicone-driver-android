package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.mdm.RemoteControlGateScreen
import com.dynamictransport.dynamicone.feature.mdm.stringFor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** docs/29 §4.3: the step an enrolled device shows while remote help is off. */
@RunWith(AndroidJUnit4::class)
class RemoteControlGateScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `turning on is the only action before the driver tried`() {
        var turnOns = 0
        composeRule.setContent {
            DynamicOneTheme { RemoteControlGateScreen(canPostpone = false, onTurnOn = { turnOns++ }, onPostpone = {}) }
        }

        composeRule.onNodeWithTag("remote_control_gate").assertIsDisplayed()
        composeRule.onNodeWithTag("remote_control_gate_later").assertDoesNotExist()
        composeRule.onNodeWithTag(PRIMARY_ACTION_TAG).performScrollTo().performClick()
        assertEquals(1, turnOns)
    }

    @Test
    fun `after trying the driver can go on for now`() {
        var postponed = 0
        composeRule.setContent {
            DynamicOneTheme { RemoteControlGateScreen(canPostpone = true, onTurnOn = {}, onPostpone = { postponed++ }) }
        }

        composeRule.onNodeWithTag("remote_control_gate_later").performScrollTo().performClick()
        assertEquals(1, postponed)
    }

    /** The app runs in Turkish here; the system settings list the service in the phone's language. */
    @Test
    @Config(qualifiers = "tr")
    fun `the service is named in the phone's language, not in the app's`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals("DynamicONE uzaktan yardım", context.getString(R.string.remote_control_service_label))

        assertEquals("DynamicONE remote help", stringFor(context, LocaleListCompat.forLanguageTags("en-GB"), R.string.remote_control_service_label))
        assertEquals("DynamicONE zdalna pomoc", stringFor(context, LocaleListCompat.forLanguageTags("pl-PL"), R.string.remote_control_service_label))
        // Nothing known about the phone: the app's own language.
        assertEquals("DynamicONE uzaktan yardım", stringFor(context, LocaleListCompat.getEmptyLocaleList(), R.string.remote_control_service_label))
    }

    @Test
    @Config(qualifiers = "tr")
    fun `the step quotes the name the settings show`() {
        composeRule.setContent {
            DynamicOneTheme { RemoteControlGateScreen(canPostpone = false, onTurnOn = {}, onPostpone = {}, serviceName = "DynamicONE remote help") }
        }

        composeRule.onNodeWithText("DynamicONE remote help", substring = true).assertIsDisplayed()
    }
}
