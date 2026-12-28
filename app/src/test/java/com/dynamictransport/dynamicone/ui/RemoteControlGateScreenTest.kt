package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.feature.common.PRIMARY_ACTION_TAG
import com.dynamictransport.dynamicone.feature.mdm.RemoteControlGateScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
}
