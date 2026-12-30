package com.dynamictransport.dynamicone.core.push

import com.dynamictransport.dynamicone.core.sync.DriverDaySync
import com.dynamictransport.dynamicone.domain.model.AppModule
import com.dynamictransport.dynamicone.domain.model.CheckInResult
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.SessionState
import com.dynamictransport.dynamicone.testing.FakeAppInfo
import com.dynamictransport.dynamicone.testing.FakeAuthRepository
import com.dynamictransport.dynamicone.testing.FakeDeviceCheckInScheduler
import com.dynamictransport.dynamicone.testing.FakeDeviceManagementRepository
import com.dynamictransport.dynamicone.testing.FakeMessageNotifier
import com.dynamictransport.dynamicone.testing.FakeMessageRepository
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PushlessPollingTest {

    private val auth = FakeAuthRepository()
    private val device = FakeDeviceManagementRepository().apply { enrolled.value = true }
    private val checkIns = FakeDeviceCheckInScheduler()
    private val messages = FakeMessageRepository()
    private var dayReads = 0
    private var dayFailure: RuntimeException? = null
    private val day = DriverDaySync {
        dayFailure?.let { throw it }
        dayReads++
        RefreshResult.SUCCESS
    }

    private fun polling(
        scope: CoroutineScope,
        pushAvailable: Boolean = false,
        demo: Boolean = false,
        deviceManagement: Boolean = true,
        driverShift: Boolean = true,
        onCellular: () -> Boolean = { false },
    ) = PushlessPolling(
        cellular = { onCellular() },
        availability = { pushAvailable },
        appInfo = FakeAppInfo(isDemoMode = demo, isDeviceManagementEnabled = deviceManagement, isDriverShiftEnabled = driverShift),
        authRepository = auth,
        deviceManagement = device,
        deviceCheckIns = checkIns,
        messages = IncomingMessageHandler(messages, FakeMessageNotifier(), OpenConversationTracker()),
        driverDaySync = day,
        logger = NoOpLogger,
        scope = scope,
    )

    @Test
    fun `a device no push can reach asks every minute for what a push would bring`() = runTest {
        polling(backgroundScope).start()
        runCurrent()
        assertEquals(0, device.checkIns)

        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS + 1)

        // The office's commands come with a quick check-in, like after a device.command push.
        assertEquals(1, device.quickCheckIns)
        assertEquals(1, messages.conversationRefreshes)
        assertEquals(1, dayReads)

        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS)
        assertEquals(2, device.quickCheckIns)
        assertEquals(2, messages.conversationRefreshes)
    }

    @Test
    fun `a device a push can reach does not poll and neither does the demo`() = runTest {
        polling(backgroundScope, pushAvailable = true).start()
        polling(backgroundScope, demo = true).start()

        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS * 3)

        assertEquals(0, device.checkIns)
        assertEquals(0, messages.conversationRefreshes)
        assertEquals(0, dayReads)
    }

    @Test
    fun `starting twice polls once a minute, not twice`() = runTest {
        val polling = polling(backgroundScope)
        polling.start()
        polling.start()

        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS + 1)

        assertEquals(1, device.quickCheckIns)
    }

    @Test
    fun `with nobody signed in only the office's commands are fetched`() = runTest {
        auth.sessionState.value = SessionState.LoggedOut

        polling(TestScope()).pollOnce()

        assertEquals(1, device.quickCheckIns)
        assertEquals(0, messages.conversationRefreshes)
        assertEquals(0, dayReads)
    }

    @Test
    fun `an account without the driver module reads no driver data`() = runTest {
        auth.sessionState.value = SessionState.LoggedIn("office-1", setOf(AppModule.OFFICE_ATTENDANCE))

        polling(TestScope()).pollOnce()

        assertEquals(1, device.quickCheckIns)
        assertEquals(0, messages.conversationRefreshes)
        assertEquals(0, dayReads)
    }

    @Test
    fun `a device that is not enrolled sends no check-in but still reads the driver's messages`() = runTest {
        device.enrolled.value = false

        polling(TestScope()).pollOnce()

        assertEquals(0, device.checkIns)
        assertEquals(1, messages.conversationRefreshes)
    }

    @Test
    fun `without device management and without the daily shift only the messages are read`() = runTest {
        polling(TestScope(), deviceManagement = false, driverShift = false).pollOnce()

        assertEquals(0, device.checkIns)
        assertEquals(1, messages.conversationRefreshes)
        assertEquals(0, dayReads)
    }

    @Test
    fun `an offline check-in is not queued again every minute`() = runTest {
        device.checkInResult = CheckInResult.OFFLINE

        polling(TestScope()).pollOnce()

        // The periodic check-in and the next round follow anyway.
        assertEquals(0, checkIns.requests)
    }

    @Test
    fun `a step that fails does not stop the next round`() = runTest {
        dayFailure = IllegalStateException("boom")
        polling(backgroundScope).start()

        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS + 1)
        dayFailure = null
        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS)

        assertEquals(2, device.quickCheckIns)
        assertEquals(1, dayReads)
    }

    @Test
    fun `a phone on a Wi-Fi without internet asks for the office's commands every twenty seconds`() = runTest {
        var onCellular = true
        polling(backgroundScope, pushAvailable = true, onCellular = { onCellular }).start()

        advanceTimeBy(PushlessPolling.FALLBACK_INTERVAL_MILLIS + 1)
        // No push can arrive there, so a remote session request (90 seconds to answer) must be fetched.
        assertEquals(1, device.quickCheckIns)
        assertEquals(0, messages.conversationRefreshes)

        advanceTimeBy(PushlessPolling.FALLBACK_INTERVAL_MILLIS * 2)
        // Once a minute the rest of what a push would bring is read too.
        assertEquals(3, device.quickCheckIns)
        assertEquals(1, messages.conversationRefreshes)

        // Back on a network with internet: pushes arrive again and the asking stops.
        onCellular = false
        advanceTimeBy(PushlessPolling.INTERVAL_MILLIS * 2)
        assertEquals(3, device.quickCheckIns)
    }
}
