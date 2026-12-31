package com.dynamictransport.dynamicone.core.mdm

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.testing.FakeDeviceAlerts
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * docs/29 §5.4: the update that waits for the driver takes the whole screen, "Later" brings it back after half an
 * hour, and nothing opens any more once the installer answered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "tr-sw600dp-w1024dp-h600dp-land-mdpi")
class AppUpdatePromptTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()

    /** Stands in for the installer's own question. */
    private val question = Intent("test.CONFIRM_INSTALL")

    private fun TestScope.prompt() = AndroidAppUpdatePrompt(application, FakeDeviceAlerts(), NoOpLogger, backgroundScope)

    /** The activity started since the last call, as "screen", "question" or null. */
    private fun started(): String? {
        val intent = shadowOf(application).nextStartedActivity ?: return null
        return when {
            intent.component?.className == AppUpdateConfirmActivity::class.java.name -> "screen"
            intent.action == question.action -> "question"
            else -> intent.toString()
        }
    }

    @Test
    fun `the update that waits opens the whole screen by itself`() = runTest {
        val prompt = prompt()

        prompt.show("c-1", question)

        assertEquals("screen", started())
        assertNull(started())
        assertTrue(prompt.waiting.value)
    }

    @Test
    fun `update now opens the installer's question`() = runTest {
        val prompt = prompt()
        prompt.show("c-1", question)
        started()

        assertTrue(prompt.open())

        assertEquals("question", started())
    }

    @Test
    fun `later brings the screen back after half an hour and not before`() = runTest {
        val prompt = prompt()
        prompt.show("c-1", question)
        started()

        prompt.later()
        advanceTimeBy(AndroidAppUpdatePrompt.REMIND_AFTER_MILLIS - 1)
        runCurrent()
        assertNull(started())

        advanceTimeBy(1)
        runCurrent()
        assertEquals("screen", started())
    }

    @Test
    fun `later twice still reminds once`() = runTest {
        val prompt = prompt()
        prompt.show("c-1", question)
        started()

        prompt.later()
        advanceTimeBy(10 * 60 * 1000L)
        prompt.later()
        advanceTimeBy(AndroidAppUpdatePrompt.REMIND_AFTER_MILLIS - 1)
        runCurrent()
        assertNull(started())

        advanceTimeBy(1)
        runCurrent()
        assertEquals("screen", started())
        assertNull(started())
    }

    @Test
    fun `nothing comes back once the installer answered`() = runTest {
        val prompt = prompt()
        prompt.show("c-1", question)
        started()
        prompt.later()

        prompt.dismiss()
        advanceTimeBy(2 * AndroidAppUpdatePrompt.REMIND_AFTER_MILLIS)
        runCurrent()

        assertNull(started())
        assertFalse(prompt.waiting.value)
        assertFalse(prompt.open())
    }

    @Test
    fun `later without an update that waits does nothing`() = runTest {
        val prompt = prompt()

        prompt.later()
        advanceTimeBy(2 * AndroidAppUpdatePrompt.REMIND_AFTER_MILLIS)
        runCurrent()

        assertNull(started())
    }

    @Test
    fun `the driver who already said update now gets the installer's question, not the screen again`() = runTest {
        val prompt = prompt()
        // The tap reached a process that no longer had the question.
        prompt.openWhenReady()

        prompt.show("c-1", question)

        assertEquals("question", started())
        assertNull(started())
    }

    @Test
    fun `the screen has one dominant action and later`() {
        var updates = 0
        var laters = 0
        composeRule.setContent {
            DynamicOneTheme { AppUpdateReadyScreen(onUpdateNow = { updates++ }, onLater = { laters++ }) }
        }

        composeRule.onNodeWithText("Güncelleme hazır").assertIsDisplayed()
        snapshot()
        composeRule.onNodeWithTag(APP_UPDATE_NOW_TAG).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(APP_UPDATE_LATER_TAG).assertIsDisplayed().performClick()

        assertEquals(1, updates)
        assertEquals(1, laters)
    }

    /** Writes the screen to the file `APP_UPDATE_SHOT` names, for a look at it; nothing without the variable. */
    private fun snapshot() {
        val target = System.getenv("APP_UPDATE_SHOT")?.takeIf { it.isNotBlank() } ?: return
        File(target).outputStream().use { composeRule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
