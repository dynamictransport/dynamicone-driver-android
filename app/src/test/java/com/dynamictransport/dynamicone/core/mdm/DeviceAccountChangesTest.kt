package com.dynamictransport.dynamicone.core.mdm

import com.dynamictransport.dynamicone.domain.model.SessionState
import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** docs/34 §2: the office learns about a change of the signed-in account at once, not at the next periodic check-in. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceAccountChangesTest {

    private val repository = FakeDeviceManagementRepository()
    private val scheduler = FakeDeviceCheckInScheduler()
    private val sessions = MutableStateFlow<SessionState>(SessionState.Loading)

    @Test
    fun `a sign-in, another account and an ended session each ask for a check-in`() = runTest(UnconfinedTestDispatcher()) {
        repository.enrolled.value = true
        val job = backgroundScope.launch { DeviceAccountChanges(repository, scheduler).follow(sessions) }

        // The account that is there when the app starts is reported by the start-up check-in.
        sessions.value = SessionState.LoggedIn("driver-1")
        assertEquals(0, scheduler.requests)

        // The same account with other modules is not a change of who is signed in.
        sessions.value = SessionState.LoggedIn("driver-1", emptySet())
        assertEquals(0, scheduler.requests)

        sessions.value = SessionState.LoggedOut
        assertEquals(1, scheduler.requests)
        sessions.value = SessionState.LoggedIn("driver-2")
        assertEquals(2, scheduler.requests)
        sessions.value = SessionState.LoggedIn("driver-3")
        assertEquals(3, scheduler.requests)
        job.cancel()
    }

    @Test
    fun `a phone the office does not manage asks for nothing`() = runTest(UnconfinedTestDispatcher()) {
        val job = backgroundScope.launch { DeviceAccountChanges(repository, scheduler).follow(sessions) }

        sessions.value = SessionState.LoggedOut
        sessions.value = SessionState.LoggedIn("driver-1")

        assertEquals(0, scheduler.requests)
        job.cancel()
    }
}
