package com.dynamictransport.dynamicone.core.remote

import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementRepository
import com.dynamictransport.dynamicone.testing.FakeRemoteControlAccess
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §4.3: remote help stays on while the device is enrolled. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteControlGuardTest {

    private val access = FakeRemoteControlAccess()
    private val repository = FakeDeviceManagementRepository()
    private val checkIns = FakeDeviceCheckInScheduler()

    private fun TestScope.guard() =
        RemoteControlGuard(access, repository, checkIns, NoOpLogger, backgroundScope + UnconfinedTestDispatcher(testScheduler)).also { it.start() }

    private operator fun kotlinx.coroutines.CoroutineScope.plus(context: kotlin.coroutines.CoroutineContext) =
        kotlinx.coroutines.CoroutineScope(coroutineContext + context)

    @Test
    fun `a device that is not enrolled is left alone`() = runTest {
        access.canSelfEnable = true
        val guard = guard()

        assertFalse(access.isEnabled)
        assertEquals(0, access.selfEnables)
        assertFalse(guard.gate.value.visible)
    }

    @Test
    fun `the app switches remote help on by itself when the device is enrolled`() = runTest {
        access.canSelfEnable = true
        val guard = guard()

        repository.enrolled.value = true

        assertTrue(access.isEnabled)
        assertFalse(guard.gate.value.visible)
    }

    @Test
    fun `remote help switched off in the settings is switched on again at once`() = runTest {
        access.canSelfEnable = true
        repository.enrolled.value = true
        val guard = guard()

        access.switchOutside(enabled = false)

        assertTrue(access.isEnabled)
        assertFalse(guard.gate.value.visible)
        // Nothing changed for the office: it was off for a moment only.
        assertEquals(0, checkIns.requests)
    }

    @Test
    fun `without the permission the driver is asked and cannot skip before trying`() = runTest {
        repository.enrolled.value = true
        val guard = guard()

        assertTrue(guard.gate.value.visible)
        assertFalse(guard.gate.value.canPostpone)
        guard.onPostpone()
        assertTrue(guard.gate.value.visible)

        // The app cannot do it: the system settings are opened.
        assertFalse(guard.onTurnOn())
        assertTrue(guard.gate.value.canPostpone)
    }

    @Test
    fun `the question goes away when the driver switched it on and the office is told`() = runTest {
        repository.enrolled.value = true
        val guard = guard()
        assertFalse(guard.onTurnOn())

        access.switchOutside(enabled = true)

        assertFalse(guard.gate.value.visible)
        assertEquals(1, checkIns.requests)
    }

    @Test
    fun `the driver switching it off brings the question back and tells the office`() = runTest {
        access.isEnabled = true
        repository.enrolled.value = true
        val guard = guard()
        assertFalse(guard.gate.value.visible)
        assertEquals(0, checkIns.requests)

        access.switchOutside(enabled = false)

        assertTrue(guard.gate.value.visible)
        assertFalse(guard.gate.value.canPostpone)
        assertEquals(1, checkIns.requests)
    }

    @Test
    fun `a change made while the app was in the background is seen when it comes back`() = runTest {
        access.isEnabled = true
        repository.enrolled.value = true
        val guard = guard()

        // No notice from the system this time.
        access.isEnabled = false
        guard.refresh()

        assertTrue(guard.gate.value.visible)
    }

    @Test
    fun `a driver who cannot switch it on goes on after trying`() = runTest {
        repository.enrolled.value = true
        val guard = guard()
        guard.onTurnOn()

        guard.onPostpone()

        assertFalse(guard.gate.value.visible)
        // Still off, still asked for by the office's screen; coming back to the app does not ask again.
        guard.refresh()
        assertFalse(guard.gate.value.visible)
        assertTrue(guard.gate.value.missing)
    }

    @Test
    fun `a device that cannot perform touches is not asked`() = runTest {
        access.isSupported = false
        repository.enrolled.value = true
        val guard = guard()

        assertFalse(guard.gate.value.visible)
        assertEquals(0, access.selfEnables)
    }

    @Test
    fun `a retired device is no longer asked`() = runTest {
        repository.enrolled.value = true
        val guard = guard()
        assertTrue(guard.gate.value.visible)

        repository.enrolled.value = false

        assertFalse(guard.gate.value.visible)
    }
}
