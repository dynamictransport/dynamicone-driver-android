package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.DevicePolicy
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementGateway
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.ManagedDeviceHarness
import com.dynamictransport.dynamicone.testing.MutableClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §8: only the allowed apps stay visible, the protected ones always do, and everything comes back when it is off. */
class AppControlTest {

    private val state = DeviceManagementStateStore(InMemoryPreferencesDataStore())
    private val controller = FakeDevicePolicyController()
    private val gateway = FakeDeviceManagementGateway()
    private val phone = ManagedDeviceHarness(state, controller, gateway, MutableClock())

    private fun policy(visible: Set<String>?) = DevicePolicy(1, true, true, false, true, true, visiblePackages = visible)

    @Test
    fun `the rule hides every launcher app the office did not allow except the protected ones and the app itself`() {
        val hide = AppControlRule.toHide(
            launcher = setOf("own", "dialer", "youtube", "dkv"),
            visible = setOf("dkv"),
            protected = setOf("dialer"),
            ownPackage = "own",
        )
        assertEquals(setOf("youtube"), hide)
        assertEquals(emptySet<String>(), AppControlRule.toHide(setOf("youtube"), null, emptySet(), "own"))
    }

    @Test
    fun `app control hides what is not allowed, shows it again when allowed and everything when switched off`() = runTest {
        assertTrue(phone.settings.apply(policy(setOf("de.dkv.app"))))
        assertEquals(setOf("com.google.android.youtube", "com.whatsapp"), controller.hiddenApps)
        assertEquals(setOf("com.google.android.youtube", "com.whatsapp"), state.hiddenPackages())

        // Nothing changes: the system is not asked again.
        val calls = controller.calls.size
        assertFalse(phone.settings.apply(policy(setOf("de.dkv.app"))))
        assertEquals(calls, controller.calls.size)

        assertTrue(phone.settings.apply(policy(setOf("de.dkv.app", "com.whatsapp"))))
        assertEquals(setOf("com.google.android.youtube"), controller.hiddenApps)

        assertTrue(phone.settings.apply(policy(null)))
        assertTrue(controller.hiddenApps.isEmpty())
        assertTrue(state.hiddenPackages().isEmpty())
    }

    @Test
    fun `retiring the device shows every hidden app again`() = runTest {
        phone.settings.apply(policy(emptySet()))
        assertEquals(setOf("com.google.android.youtube", "de.dkv.app", "com.whatsapp"), controller.hiddenApps)
        phone.settings.clear()
        assertTrue(controller.hiddenApps.isEmpty())
    }

    @Test
    fun `a phone that is not device owner hides nothing and reports no list`() = runTest {
        controller.isDeviceOwner = false
        assertFalse(phone.settings.apply(policy(emptySet())))
        assertTrue(controller.hiddenApps.isEmpty())
        assertNull(phone.settings.report().appsHash)
        assertNull(phone.settings.apps())
    }

    @Test
    fun `the report marks hidden and protected apps and its fingerprint follows the hidden state`() = runTest {
        val before = phone.settings.report().appsHash
        phone.settings.apply(policy(emptySet()))
        val apps = phone.settings.apps()!!.associateBy { it.packageName }
        assertTrue(apps.getValue("com.google.android.youtube").hidden)
        assertTrue(apps.getValue("com.google.android.dialer").protected && !apps.getValue("com.google.android.dialer").hidden)
        assertTrue(apps.getValue("com.dynamictransport.dynamicone").protected)
        assertTrue(apps.values.all { it.iconPng != null })
        assertNotEquals(before, phone.settings.report().appsHash)
        assertEquals(AppControlRule.hash(phone.settings.apps()!!), phone.settings.report().appsHash)
    }

    @Test
    fun `an app the system refuses to hide stays visible and is not remembered as hidden`() = runTest {
        controller.refusedToHide += "com.whatsapp"
        phone.settings.apply(policy(emptySet()))
        assertFalse("com.whatsapp" in state.hiddenPackages())
        assertTrue("com.google.android.youtube" in state.hiddenPackages())
    }

    @Test
    fun `labels are trimmed and an empty label becomes the package name`() = runTest {
        phone.catalog.apps = listOf(CatalogApp("x.y", "   ", false), CatalogApp("a.b", "A".repeat(300), false))
        val apps = phone.settings.apps()!!.associateBy { it.packageName }
        assertEquals("x.y", apps.getValue("x.y").label)
        assertEquals(AppControlRule.MAX_LABEL_LENGTH, apps.getValue("a.b").label.length)
    }
}
