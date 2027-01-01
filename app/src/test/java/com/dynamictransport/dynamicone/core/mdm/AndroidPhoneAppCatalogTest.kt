package com.dynamictransport.dynamicone.core.mdm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidPhoneAppCatalogTest {

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val catalog = AndroidPhoneAppCatalog(application)

    @Test
    fun `the app itself, the system UI and the apps that hold the phone's settings pages are protected`() {
        val protected = catalog.protectedPackages()

        assertTrue(application.packageName in protected)
        assertTrue("com.android.systemui" in protected)
        // Xiaomi: the data roaming page lives in the Security app (docs/29 §8.3).
        assertTrue("com.miui.securitycenter" in protected)
    }

    @Test
    fun `a settings host is never on the hide list, whatever the office allowed`() {
        val launcher = setOf("com.miui.securitycenter", "com.miui.notes", application.packageName)

        val toHide = AppControlRule.toHide(launcher, visible = emptySet(), catalog.protectedPackages(), catalog.ownPackage)

        assertEquals(setOf("com.miui.notes"), toHide)
    }
}
