package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.EnrollResult
import com.dynamictransport.dynamicone.testing.FakeAppInfo
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementRepository
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.MutableClock
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

/** docs/29 §10: a phone set up with the office's QR code enrols itself with the code the QR code carried. */
class ProvisioningEnrollmentTest {

    private val store = PendingEnrollmentStore(InMemoryPreferencesDataStore())
    private val repository = FakeDeviceManagementRepository()
    private val clock = MutableClock()
    private var scheduled = 0

    private fun enrollment(enabled: Boolean = true) = ProvisioningEnrollment(
        store = store,
        repository = repository,
        scheduler = { scheduled++ },
        appInfo = FakeAppInfo(isDeviceManagementEnabled = enabled),
        clock = clock,
        logger = NoOpLogger,
    )

    @Test
    fun `the code of the QR code enrols the phone and is forgotten`() = runTest {
        val enrollment = enrollment()

        assertTrue(enrollment.accept("k7q2m9xd"))
        assertEquals(ProvisioningEnrollOutcome.ENROLLED, enrollment.enroll())

        assertEquals(listOf("K7Q2-M9XD"), repository.codes)
        assertFalse(enrollment.hasPending())
        assertEquals(ProvisioningEnrollOutcome.NONE, enrollment.enroll())
    }

    @Test
    fun `text that is not a code is not kept`() = runTest {
        val enrollment = enrollment()

        assertFalse(enrollment.accept(null))
        assertFalse(enrollment.accept("hello"))
        assertFalse(enrollment(enabled = false).accept("K7Q2-M9XD"))

        assertFalse(enrollment.hasPending())
    }

    @Test
    fun `without an answer the code waits and the worker is asked once per attempt`() = runTest {
        val enrollment = enrollment()
        enrollment.accept("K7Q2-M9XD")
        repository.enrollResult = EnrollResult.OFFLINE

        assertEquals(ProvisioningEnrollOutcome.WAITING, enrollment.enroll())
        assertEquals(ProvisioningEnrollOutcome.WAITING, enrollment.enroll(fromWorker = true))
        assertEquals(1, scheduled)
        assertTrue(enrollment.hasPending())

        repository.enrollResult = EnrollResult.ENROLLED
        assertEquals(ProvisioningEnrollOutcome.ENROLLED, enrollment.enroll(fromWorker = true))
        assertFalse(enrollment.hasPending())
    }

    @Test
    fun `a refused code is dropped`() = runTest {
        val enrollment = enrollment()
        enrollment.accept("K7Q2-M9XD")
        repository.enrollResult = EnrollResult.INVALID_CODE

        assertEquals(ProvisioningEnrollOutcome.GIVEN_UP, enrollment.enroll())
        assertFalse(enrollment.hasPending())
        assertEquals(0, scheduled)
    }

    @Test
    fun `a code older than the server keeps it is not sent`() = runTest {
        val enrollment = enrollment()
        enrollment.accept("K7Q2-M9XD")
        clock.now = clock.now.plus(Duration.ofMinutes(61))

        assertEquals(ProvisioningEnrollOutcome.GIVEN_UP, enrollment.enroll())
        assertTrue(repository.codes.isEmpty())
        assertFalse(enrollment.hasPending())
    }

    @Test
    fun `a phone that is enrolled already only forgets the code`() = runTest {
        val enrollment = enrollment()
        enrollment.accept("K7Q2-M9XD")
        repository.enrolled.value = true

        assertEquals(ProvisioningEnrollOutcome.ENROLLED, enrollment.enroll())
        assertTrue(repository.codes.isEmpty())
    }
}
