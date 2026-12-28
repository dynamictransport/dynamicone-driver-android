package com.dynamictransport.dynamicone.core.remote

import android.content.Context
import android.media.projection.MediaProjectionManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** docs/29 §4.4: the office always gets the whole screen, never "a single app". */
@RunWith(AndroidJUnit4::class)
class WholeScreenCaptureIntentTest {

    private val manager: MediaProjectionManager
        get() = ApplicationProvider.getApplicationContext<Context>().getSystemService(MediaProjectionManager::class.java)

    @Test
    @Config(sdk = [34])
    fun `from Android 14 on the question is asked for the whole screen only`() {
        val intent = wholeScreenCaptureIntent(manager)

        assertNotNull(intent.extras)
        assertTrue(intent.hasExtra(CONFIG_EXTRA))
    }

    @Test
    @Config(sdk = [33])
    fun `before Android 14 the system has no choice of a single app to leave out`() {
        val intent = wholeScreenCaptureIntent(manager)

        assertFalse(intent.hasExtra(CONFIG_EXTRA))
    }

    private companion object {
        /** `MediaProjectionManager.EXTRA_MEDIA_PROJECTION_CONFIG`, hidden in the SDK. */
        const val CONFIG_EXTRA = "android.media.projection.extra.EXTRA_MEDIA_PROJECTION_CONFIG"
    }
}
