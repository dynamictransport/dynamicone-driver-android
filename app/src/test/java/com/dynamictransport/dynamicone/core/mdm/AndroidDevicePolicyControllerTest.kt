package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Android tells the driver about every location grant of the admin, so the app must not repeat a grant it already
 * holds: the callers ask at every check-in.
 */
@RunWith(AndroidJUnit4::class)
class AndroidDevicePolicyControllerTest {

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val manager: DevicePolicyManager = application.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(application, DeviceOwnerReceiver::class.java)
    private val controller = AndroidDevicePolicyController(application)

    @Before
    fun setUp() {
        shadowOf(manager).setDeviceOwner(admin)
    }

    private fun grantState(permission: String) = manager.getPermissionGrantState(admin, application.packageName, permission)

    @Test
    fun `a permission the app does not hold is granted through the device owner`() {
        assertTrue(controller.grantOwnPermission(Manifest.permission.ACCESS_FINE_LOCATION))

        assertEquals(DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED, grantState(Manifest.permission.ACCESS_FINE_LOCATION))
    }

    @Test
    fun `a permission the app already holds is not granted again`() {
        shadowOf(application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        assertTrue(controller.grantOwnPermission(Manifest.permission.ACCESS_FINE_LOCATION))

        // The system was not asked: it would show the driver the "admin allowed location" notice once more.
        assertEquals(DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT, grantState(Manifest.permission.ACCESS_FINE_LOCATION))
    }

    @Test
    fun `location that is already on is left alone`() {
        // Not device owner any more: asking the system would throw.
        shadowOf(manager).setDeviceOwner(null)
        shadowOf(application.getSystemService(LocationManager::class.java)).setLocationEnabled(true)

        controller.enableLocation()
    }
}
