package com.dynamictransport.dynamicone.feature.trailer

import androidx.lifecycle.SavedStateHandle
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.ActionRejection
import com.dynamictransport.dynamicone.domain.model.ActionResult
import com.dynamictransport.dynamicone.domain.model.HeardTrailer
import com.dynamictransport.dynamicone.domain.model.TrailerSignal
import com.dynamictransport.dynamicone.domain.model.TripState
import com.dynamictransport.dynamicone.domain.model.TripWorkflow
import com.dynamictransport.dynamicone.feature.tripdetail.TRIP_ID_ARG
import com.dynamictransport.dynamicone.testing.FakeNetworkMonitor
import com.dynamictransport.dynamicone.testing.FakeTripExecutionRepository
import com.dynamictransport.dynamicone.testing.FakeTripRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.keepCollecting
import com.dynamictransport.dynamicone.testing.testTrailer
import com.dynamictransport.dynamicone.testing.testTrailerState
import com.dynamictransport.dynamicone.testing.testTrip
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConfirmTrailerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val trips = FakeTripRepository(
        listOf(testTrip(state = TripState.ACCEPTED, workflow = TripWorkflow.TRIP_ACTIONS)),
    )
    private val executions = FakeTripExecutionRepository()
    private val network = FakeNetworkMonitor()

    private val options = listOf(
        testTrailer("tr1", "WGM 45T2", "DYNA-120"),
        testTrailer("tr2", "WGM 88X1"),
        testTrailer("tr3", "WPR 10A9", "DYNA-77"),
    )

    private fun viewModel() = ConfirmTrailerViewModel(
        savedStateHandle = SavedStateHandle(mapOf(TRIP_ID_ARG to "trip-1")),
        tripRepository = trips,
        networkMonitor = network,
        executionRepository = executions,
    )

    @Test
    fun `the planned trailer is only marked and never confirmed for the driver`() = runTest {
        executions.trailers.value = testTrailerState(plannedTrailerId = "tr2", trailers = options)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        val state = viewModel.uiState.value
        assertEquals("tr2", state.plannedId)
        assertNull(state.selectedId)
        assertFalse(state.canSubmit)
        // The planned trailer is offered first, the rest keeps the server's order.
        assertEquals(listOf("tr2", "tr1", "tr3"), state.options.map { it.id })
        assertEquals(1, executions.trailerRefreshes)

        viewModel.onSelect("tr1")
        assertTrue(viewModel.uiState.value.canSubmit)

        viewModel.onConfirm()
        assertEquals(listOf("trip-1" to "tr1"), executions.confirmedTrailers)
        assertTrue(viewModel.uiState.value.completed)
        assertEquals(R.string.trailer_confirmed_message, viewModel.uiState.value.message)
    }

    @Test
    fun `a recorded choice is shown and confirming it again is not offered`() = runTest {
        executions.trailers.value = testTrailerState(plannedTrailerId = "tr2", confirmedTrailerId = "tr1", trailers = options)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertEquals("tr1", viewModel.uiState.value.selectedId)
        assertEquals("WGM 45T2", viewModel.uiState.value.confirmedOption?.registrationNumber)
        assertFalse(viewModel.uiState.value.canSubmit)

        // Changing the choice is possible until the trip starts.
        viewModel.onSelect("tr3")
        assertTrue(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `a trip that has started cannot choose any more`() = runTest {
        executions.trailers.value = testTrailerState(confirmedTrailerId = "tr1", canConfirm = false, trailers = options)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onSelect("tr3")
        assertFalse(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `an empty list keeps the confirmation closed`() = runTest {
        executions.trailers.value = testTrailerState(trailers = emptyList())
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        assertTrue(viewModel.uiState.value.listEmpty)
        assertFalse(viewModel.uiState.value.canSubmit)
        assertFalse(viewModel.uiState.value.hasSearch)
    }

    @Test
    fun `search filters on registration and company code`() = runTest {
        executions.trailers.value = testTrailerState(trailers = options)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onQueryChanged(" 88x ")
        assertEquals(listOf("tr2"), viewModel.uiState.value.visibleOptions.map { it.id })

        viewModel.onQueryChanged("dyna-77")
        assertEquals(listOf("tr3"), viewModel.uiState.value.visibleOptions.map { it.id })

        viewModel.onQueryChanged("WXX")
        assertTrue(viewModel.uiState.value.visibleOptions.isEmpty())
    }

    @Test
    fun `a refused confirmation is reported and the screen stays open`() = runTest {
        executions.trailers.value = testTrailerState(trailers = options)
        executions.confirmTrailerResult = ActionResult.Rejected(ActionRejection.PLAN_CHANGED)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onSelect("tr1")
        viewModel.onConfirm()

        assertFalse(viewModel.uiState.value.completed)
        assertEquals(R.string.error_plan_changed, viewModel.uiState.value.message)
    }

    private fun heard(vararg ids: String) = ids.mapIndexed { index, id ->
        HeardTrailer(options.first { it.id == id }, if (index == 0) TrailerSignal.VERY_CLOSE else TrailerSignal.FAR)
    }

    @Test
    fun `a heard trailer is asked about and one tap confirms exactly that trailer`() = runTest {
        executions.trailers.value = testTrailerState(plannedTrailerId = "tr2", trailers = options, heard = heard("tr3", "tr1"))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        val state = viewModel.uiState.value
        assertTrue(state.asksSuggestion)
        assertEquals("tr3", state.suggestion?.option?.id)
        assertEquals(TrailerSignal.VERY_CLOSE, state.suggestion?.signal)
        // Nothing is picked for the driver: the question is not a selection.
        assertNull(state.selectedId)
        assertFalse(state.noneHeard)

        viewModel.onAcceptSuggestion("tr3")
        assertEquals(listOf("trip-1" to "tr3"), executions.confirmedTrailers)
        assertTrue(viewModel.uiState.value.completed)
    }

    @Test
    fun `the driver who says no picks from the list with the heard trailers first`() = runTest {
        executions.trailers.value = testTrailerState(plannedTrailerId = "tr2", trailers = options, heard = heard("tr3", "tr1"))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onChooseOther()
        var state = viewModel.uiState.value
        assertFalse(state.asksSuggestion)
        assertEquals(listOf("tr3", "tr1"), state.visibleHeard.map { it.option.id })
        assertEquals(listOf("tr2"), state.visibleOthers.map { it.id })
        assertFalse(state.canSubmit)

        viewModel.onSelect("tr2")
        viewModel.onConfirm()
        assertEquals(listOf("trip-1" to "tr2"), executions.confirmedTrailers)

        // Back from the list asks again, with nothing picked.
        viewModel.onBackToSuggestion()
        state = viewModel.uiState.value
        assertNull(state.selectedId)
        assertFalse(state.choosingOther)
    }

    @Test
    fun `the question keeps its trailer while it is still heard and moves on when it is not`() = runTest {
        executions.trailers.value = testTrailerState(trailers = options, heard = heard("tr3"))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertEquals("tr3", viewModel.uiState.value.suggestedId)

        // Another trailer is stronger now: the plate on the screen must not change under the driver's finger.
        executions.trailers.value = testTrailerState(trailers = options, heard = heard("tr1", "tr3"))
        assertEquals("tr3", viewModel.uiState.value.suggestedId)

        executions.trailers.value = testTrailerState(trailers = options, heard = heard("tr1"))
        assertEquals("tr1", viewModel.uiState.value.suggestedId)

        executions.trailers.value = testTrailerState(trailers = options)
        assertNull(viewModel.uiState.value.suggestion)
        assertFalse(viewModel.uiState.value.asksSuggestion)
        assertTrue(viewModel.uiState.value.noneHeard)
    }

    @Test
    fun `a confirmed or started trip is not asked about heard trailers`() = runTest {
        executions.trailers.value = testTrailerState(confirmedTrailerId = "tr1", trailers = options, heard = heard("tr3"))
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertFalse(viewModel.uiState.value.asksSuggestion)
        assertFalse(viewModel.uiState.value.noneHeard)
        assertFalse(viewModel.uiState.value.awaitsHeard)

        executions.trailers.value = testTrailerState(canConfirm = false, trailers = options, heard = heard("tr3"))
        assertFalse(viewModel.uiState.value.asksSuggestion)
    }

    @Test
    fun `the heard trailers are read again only while a trailer is still to be confirmed`() = runTest {
        executions.trailers.value = testTrailerState(trailers = options)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)
        assertEquals(1, executions.trailerRefreshes)

        viewModel.onRefreshHeard()
        assertEquals(2, executions.trailerRefreshes)

        executions.trailers.value = testTrailerState(confirmedTrailerId = "tr1", trailers = options)
        viewModel.onRefreshHeard()
        assertEquals(2, executions.trailerRefreshes)
    }

    @Test
    fun `a refused yes leaves the list open with the trailer picked`() = runTest {
        executions.trailers.value = testTrailerState(trailers = options, heard = heard("tr3"))
        executions.confirmTrailerResult = ActionResult.Rejected(ActionRejection.PLAN_CHANGED)
        val viewModel = viewModel()
        keepCollecting(viewModel.uiState)

        viewModel.onAcceptSuggestion("tr3")

        val state = viewModel.uiState.value
        assertFalse(state.completed)
        assertEquals(R.string.error_plan_changed, state.message)
        assertFalse(state.asksSuggestion)
        assertEquals("tr3", state.selectedId)
        assertTrue(state.canSubmit)
    }
}
