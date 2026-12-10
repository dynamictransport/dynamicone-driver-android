package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandKind
import com.dynamictransport.dynamicone.domain.model.LeavePlanCommandState
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanFailure
import com.dynamictransport.dynamicone.domain.model.LeavePlanReason
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.model.LeavePlanState
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.testing.InMemoryLeavePlanDao
import com.dynamictransport.dynamicone.testing.LeavePlanJson
import com.dynamictransport.dynamicone.testing.RealApiHarness
import com.dynamictransport.dynamicone.testing.RecordingLeavePlanSyncScheduler
import com.dynamictransport.dynamicone.testing.RoutingDispatcher.Companion.MOBILE_API
import com.dynamictransport.dynamicone.testing.SequenceIdGenerator
import com.dynamictransport.dynamicone.testing.TEST_JSON
import com.dynamictransport.dynamicone.testing.drainRequests
import com.dynamictransport.dynamicone.testing.jsonResponse
import com.dynamictransport.dynamicone.testing.problemResponse
import com.dynamictransport.dynamicone.testing.route
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

/** Leave requests against the docs/29 contract with the production HTTP stack and a MockWebServer. */
class RealLeavePlanRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var h: RealApiHarness
    private val dao = InMemoryLeavePlanDao()
    private val scheduler = RecordingLeavePlanSyncScheduler()
    private lateinit var repository: RealLeavePlanRepository

    private val draft = LeavePlanDraft(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 20), LeavePlanReason.FAMILY_VISIT, reasonText = "ignored")

    @Before
    fun setUp() {
        h = RealApiHarness(folder, mobileAccount = true)
        h.signInOffice()
        repository = RealLeavePlanRepository(h.mobileApi, h.tracker, dao, h.sessionPreferences, scheduler, SequenceIdGenerator("leave"), h.clock, TEST_JSON)
    }

    @After
    fun tearDown() = h.close()

    private fun listRoute(vararg plans: String) = h.routes.on("GET", "$MOBILE_API/me/leave-plans") { jsonResponse(LeavePlanJson.list(*plans)) }

    private fun offline() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)

    @Test
    fun `refresh caches the list and the overview maps states and the period`() = runBlocking {
        listRoute(
            LeavePlanJson.plan("lp-1"),
            LeavePlanJson.plan("lp-2", "2027-08-01", "2027-09-15", state = "ChangesRequested", note = "Ağustos yoğun", suggestedStart = "2027-08-10", suggestedEnd = "2027-09-15"),
            LeavePlanJson.plan("lp-3", state = "SomethingNew"),
        )

        assertEquals(RefreshResult.SUCCESS, repository.refresh())

        val overview = repository.observeOverview().first()!!
        assertEquals(2027, overview.period!!.year)
        assertEquals(LocalDate.of(2027, 1, 31), overview.period!!.deadline)
        // Sorted by the first day; a state this version does not know is kept neutrally.
        assertEquals(listOf("lp-1" to LeavePlanState.PENDING, "lp-3" to LeavePlanState.UNKNOWN, "lp-2" to LeavePlanState.CHANGES_REQUESTED), overview.items.map { it.id to it.state })
        val sentBack = overview.items.single { it.id == "lp-2" }
        assertEquals(LocalDate.of(2027, 8, 10), sentBack.suggestedStartDate)
        assertEquals("Adem Uzun", sentBack.decidedByName)
        assertTrue(sentBack.canResubmit)
        assertTrue(dao.storedCache.containsKey("user-9"))
    }

    @Test
    fun `submit sends dates, reason and a command id, then reads the list again`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { jsonResponse(LeavePlanJson.plan("lp-1"), code = 201) }
        listRoute(LeavePlanJson.plan("lp-1"))

        val result = repository.submit(draft)

        assertTrue(result is LeavePlanSendResult.Sent)
        val requests = h.server.drainRequests()
        assertEquals(listOf("POST $MOBILE_API/me/leave-plans", "GET $MOBILE_API/me/leave-plans"), requests.map { it.route })
        val body = TEST_JSON.parseToJsonElement(requests[0].body.readUtf8()).jsonObject
        assertEquals("leave-1", body["commandId"]!!.jsonPrimitive.content)
        assertEquals("2027-03-01", body["startDate"]!!.jsonPrimitive.content)
        assertEquals("2027-03-20", body["endDate"]!!.jsonPrimitive.content)
        assertEquals("familyVisit", body["reasonCode"]!!.jsonPrimitive.content)
        // Free text only goes with "other".
        assertTrue(body["reasonText"] == null || body["reasonText"].toString() == "null")
        assertTrue(dao.storedCommands.isEmpty())
        assertEquals(1, repository.observeOverview().first()!!.items.size)
    }

    @Test
    fun `offline submit is kept on the phone and the same command id goes again later`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { offline() }

        val result = repository.submit(draft)

        assertEquals(LeavePlanSendResult.Saved, result)
        val stored = dao.storedCommands.single()
        assertEquals(LeavePlanCommandState.PENDING, stored.state)
        assertEquals(1, scheduler.requests)
        assertEquals(LeavePlanCommandKind.SUBMIT, repository.observeLocalCommands().first().single().kind)

        // The connection is back: the worker sends the stored command with its original id.
        h.server.drainRequests()
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { jsonResponse(LeavePlanJson.plan("lp-1"), code = 201) }
        listRoute(LeavePlanJson.plan("lp-1"))

        assertTrue(repository.sendPending())

        val sent = h.server.drainRequests().first { it.method == "POST" }
        assertEquals(stored.commandId, TEST_JSON.parseToJsonElement(sent.body.readUtf8()).jsonObject["commandId"]!!.jsonPrimitive.content)
        assertTrue(dao.storedCommands.isEmpty())
    }

    @Test
    fun `overlap is a final answer shown to the employee and the list is read again`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { problemResponse(409, "leave_plan_overlap") }
        listRoute(LeavePlanJson.plan("lp-0", "2027-03-10", "2027-03-12"))

        val result = repository.submit(draft)

        assertEquals(LeavePlanSendResult.Failed(LeavePlanFailure.OVERLAP), result)
        val local = repository.observeLocalCommands().first().single()
        assertEquals(LeavePlanCommandState.FAILED, local.state)
        assertEquals(LeavePlanFailure.OVERLAP, local.failure)
        assertEquals("lp-0", repository.observeOverview().first()!!.items.single().id)
        assertEquals(0, scheduler.requests)

        repository.dismissFailed(local.commandId)
        assertTrue(dao.storedCommands.isEmpty())
    }

    @Test
    fun `a second withdraw tap while the first waits reuses the stored command`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans/lp-1/withdraw") { offline() }

        repository.withdraw("lp-1")
        repository.withdraw("lp-1")

        assertEquals(1, dao.storedCommands.size)
        assertEquals("lp-1", dao.storedCommands.single().requestId)
    }

    @Test
    fun `resubmit answers the change request on its own endpoint`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans/lp-2/resubmit") {
            jsonResponse(LeavePlanJson.plan("lp-2", "2027-08-10", "2027-09-15"))
        }
        listRoute(LeavePlanJson.plan("lp-2", "2027-08-10", "2027-09-15"))

        val result = repository.resubmit("lp-2", draft.copy(startDate = LocalDate.of(2027, 8, 10), endDate = LocalDate.of(2027, 9, 15), replacesRequestId = "x"))

        assertTrue(result is LeavePlanSendResult.Sent)
        val body = TEST_JSON.parseToJsonElement(h.server.drainRequests().first { it.method == "POST" }.body.readUtf8()).jsonObject
        assertEquals("2027-08-10", body["startDate"]!!.jsonPrimitive.content)
        assertTrue(body["replacesRequestId"] == null || body["replacesRequestId"].toString() == "null")
    }

    @Test
    fun `a 404 without the contract code keeps the command for a server that has no leave planning yet`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { MockResponse().setResponseCode(404) }

        assertEquals(LeavePlanSendResult.Saved, repository.submit(draft))
        assertEquals(LeavePlanCommandState.PENDING, dao.storedCommands.single().state)
    }

    @Test
    fun `signing out removes requests and waiting commands, an account switch keeps only the new account`() = runBlocking {
        h.routes.on("POST", "$MOBILE_API/me/leave-plans") { offline() }
        listRoute(LeavePlanJson.plan("lp-1"))
        repository.refresh()
        repository.submit(draft)

        repository.keepOnly("someone-else")
        assertTrue(dao.storedCommands.isEmpty())
        assertTrue(dao.storedCache.isEmpty())

        repository.refresh()
        repository.submit(draft)
        repository.clearStored()
        assertTrue(dao.storedCommands.isEmpty())
        assertNull(repository.observeOverview().first())
    }
}
