package com.dynamictransport.dynamicone.feature.mdm

import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.core.mdm.CatalogApp
import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.domain.model.PhoneSetup
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementRepository
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakeGoogleAccountAdder
import com.dynamictransport.dynamicone.testing.FakePhoneAppCatalog
import com.dynamictransport.dynamicone.testing.FakeRemoteControlAccess
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.TEST_NOW
import com.dynamictransport.dynamicone.testing.keepCollecting
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DeviceManagementViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeDeviceManagementRepository()
    private val policy = FakeDevicePolicyController(isDeviceOwner = false)
    private val remoteControl = FakeRemoteControlAccess()
    private val catalog = FakePhoneAppCatalog()
    private val googleAccounts = FakeGoogleAccountAdder()

    private fun viewModel() = DeviceManagementViewModel(repository, policy, remoteControl, catalog, googleAccounts)

    @Test
    fun `a phone that is not enrolled offers the code and enrols only with a complete one`() = runTest {
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertFalse(viewModel.uiState.value.enrolled)
        assertFalse(viewModel.uiState.value.canEnrol)

        viewModel.onCodeChanged("k7q2-m9x")
        assertEquals("K7Q2-M9X", viewModel.uiState.value.code)
        assertFalse(viewModel.uiState.value.canEnrol)
        viewModel.onEnrol()
        assertEquals(R.string.mdm_error_code, viewModel.uiState.value.error)
        assertTrue(repository.codes.isEmpty())

        viewModel.onCodeChanged("k7q2-m9xd")
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.canEnrol)
        viewModel.onEnrol()

        assertEquals(listOf("K7Q2-M9XD"), repository.codes)
        assertTrue(viewModel.uiState.value.enrolled)
        assertEquals(TEST_NOW, viewModel.uiState.value.lastCheckInAt)
        assertEquals("", viewModel.uiState.value.code)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `each enrolment failure has its own plain message and keeps the typed code`() = runTest {
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        viewModel.onCodeChanged("K7Q2-M9XD")

        val expected = mapOf(
            EnrollResult.INVALID_CODE to R.string.mdm_error_code,
            EnrollResult.OFFLINE to R.string.mdm_error_offline,
            EnrollResult.FAILED to R.string.mdm_error_failed,
        )
        for ((result, message) in expected) {
            repository.enrollResult = result
            viewModel.onEnrol()
            assertEquals(message, viewModel.uiState.value.error)
            assertEquals("K7Q2-M9XD", viewModel.uiState.value.code)
            assertFalse(viewModel.uiState.value.enrolled)
        }
    }

    @Test
    fun `a device whose Android cannot perform touches is not offered remote help with touch`() = runTest {
        remoteControl.isSupported = false
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertFalse(viewModel.uiState.value.remoteTouchSupported)
        assertFalse(viewModel.uiState.value.accessibilityEnabled)
    }

    @Test
    fun `the screen shows device owner and remote help as the phone reports them now`() = runTest {
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertFalse(viewModel.uiState.value.deviceOwner)
        assertFalse(viewModel.uiState.value.accessibilityEnabled)

        // Changed outside the app (adb, system settings); read again when the screen comes back.
        policy.isDeviceOwner = true
        remoteControl.isEnabled = true
        viewModel.refresh()

        assertTrue(viewModel.uiState.value.deviceOwner)
        assertTrue(viewModel.uiState.value.accessibilityEnabled)
    }

    @Test
    fun `the driver is told that the position is shared, on an enrolled device owner only`() = runTest {
        repository.enrolled.value = true
        repository.locationShared.value = true
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        // The stored policy alone is not enough: a phone that is not device owner sends no position.
        assertFalse(viewModel.uiState.value.locationShared)

        policy.isDeviceOwner = true
        viewModel.refresh()
        assertTrue(viewModel.uiState.value.locationShared)

        repository.locationShared.value = false
        assertFalse(viewModel.uiState.value.locationShared)
    }

    @Test
    fun `remote help is switched on by the app where allowed and left to the settings otherwise`() = runTest {
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertFalse(viewModel.onEnableAccessibility())
        assertFalse(viewModel.uiState.value.accessibilityEnabled)

        remoteControl.canSelfEnable = true
        assertTrue(viewModel.onEnableAccessibility())
        assertTrue(viewModel.uiState.value.accessibilityEnabled)
    }

    @Test
    fun `checking in now reports an outage and nothing else`() = runTest {
        repository.enrolled.value = true
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onCheckInNow()
        assertEquals(1, repository.checkIns)
        assertNull(viewModel.uiState.value.error)

        repository.checkInResult = CheckInResult.OFFLINE
        viewModel.onCheckInNow()
        assertEquals(R.string.mdm_error_offline, viewModel.uiState.value.error)
    }

    @Test
    fun `the set-up steps show what the office expects and which of the apps are on the phone`() = runTest {
        repository.enrolled.value = true
        repository.setup.value = PhoneSetup("dyna16.dynamic@example.com", null, listOf("com.whatsapp", "de.example.conroo"))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        val setup = viewModel.uiState.value.setup!!
        assertEquals("dyna16.dynamic@example.com", setup.expectedGoogleAccount)
        assertNull(setup.addedGoogleAccount)
        assertEquals(
            listOf(SetupAppUi("com.whatsapp", "WhatsApp", installed = true), SetupAppUi("de.example.conroo", "de.example.conroo", installed = false)),
            setup.apps,
        )

        // The office's command installed it meanwhile: the screen sees it when it is looked at again.
        catalog.apps = catalog.apps + CatalogApp("de.example.conroo", "Conroo", false)
        viewModel.refresh()
        assertEquals(SetupAppUi("de.example.conroo", "Conroo", installed = true), viewModel.uiState.value.setup!!.apps[1])
    }

    @Test
    fun `a phone that is not enrolled or has no steps shows no set-up`() = runTest {
        repository.setup.value = PhoneSetup("dyna16.dynamic@example.com", null, emptyList())
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertNull(viewModel.uiState.value.setup)

        repository.enrolled.value = true
        assertTrue(viewModel.uiState.value.setup!!.hasGoogleStep)
        repository.setup.value = null
        assertNull(viewModel.uiState.value.setup)
    }

    @Test
    fun `the added Google account is handed to the office once, and a closed screen adds nothing`() = runTest {
        repository.enrolled.value = true
        repository.setup.value = PhoneSetup("dyna16.dynamic@example.com", null, emptyList())
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        // The person closed Google's screens without adding an account.
        viewModel.onAddGoogleAccount { null }
        assertTrue(repository.googleAccountsAdded.isEmpty())
        assertNull(viewModel.uiState.value.setup!!.addedGoogleAccount)

        viewModel.onAddGoogleAccount { "dyna16.dynamic@example.com" }
        assertEquals(listOf("dyna16.dynamic@example.com"), repository.googleAccountsAdded)
        assertEquals("dyna16.dynamic@example.com", viewModel.uiState.value.setup!!.addedGoogleAccount)
        assertFalse(viewModel.uiState.value.busy)
    }
}
