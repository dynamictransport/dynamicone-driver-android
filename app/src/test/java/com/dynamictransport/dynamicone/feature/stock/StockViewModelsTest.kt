package com.dynamictransport.dynamicone.feature.stock

import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPartList
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockRules
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.model.StockUnit
import com.dynamictransport.dynamicone.testing.FakeWorkshopStockRepository
import com.dynamictransport.dynamicone.testing.MainDispatcherRule
import com.dynamictransport.dynamicone.testing.SequenceIdGenerator
import com.dynamictransport.dynamicone.testing.stockPart
import com.dynamictransport.dynamicone.testing.stockTrailer
import com.dynamictransport.dynamicone.testing.stockVehicle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class StockViewModelsTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val notices = StockNotices()

    private fun moveViewModel(repository: FakeWorkshopStockRepository) =
        StockMoveViewModel("part-1", repository, notices, SequenceIdGenerator("req")).also { it.refresh() }

    private fun movement(id: String, canUndo: Boolean = true) = StockMovement(
        id = id, occurredAt = null, isReceipt = false, quantity = BigDecimal("2"), unit = "pcs", partId = "part-1", partName = "Oil filter",
        partCode = "P-0001", targetKind = StockTargetKind.WORKSHOP, targetDynaCode = null, targetPlate = null, driverName = null,
        note = null, actorName = null, stockAfter = BigDecimal("10"), canUndo = canUndo,
    )

    // --- List ---

    @Test
    fun `typing waits for a pause and only the newest text is searched`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = StockListViewModel(repository, notices)

        vm.onQueryChanged("oi")
        advanceTimeBy(100)
        vm.onQueryChanged("oil")
        assertTrue(repository.searches.isEmpty())
        advanceUntilIdle()

        assertEquals(listOf("oil"), repository.searches)
        assertTrue(vm.uiState.value.loaded)
        assertEquals(listOf("part-1"), vm.uiState.value.parts.map { it.id })
    }

    @Test
    fun `a scanned code with one owner opens that part`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.searchResult = StockResult.Success(StockPartList(listOf(stockPart()), exact = stockPart(), total = 1))
        val vm = StockListViewModel(repository, notices)

        vm.onScanned(" 5901234123457 ")
        advanceUntilIdle()

        assertEquals(listOf("5901234123457"), repository.searches)
        assertEquals("part-1", vm.uiState.value.openPartId)
        assertNull(vm.uiState.value.unknownBarcode)
        vm.onOpenHandled()
        assertNull(vm.uiState.value.openPartId)
    }

    @Test
    fun `a scanned code nobody owns is offered as a new part, but never when the search failed`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.searchResult = StockResult.Success(StockPartList(emptyList(), exact = null, total = 0))
        val vm = StockListViewModel(repository, notices)

        vm.onScanned("4006381333931")
        advanceUntilIdle()
        assertEquals("4006381333931", vm.uiState.value.unknownBarcode)
        assertNull(vm.uiState.value.openPartId)
        vm.onUnknownBarcodeHandled()

        // Offline: the code was not checked, so it is not called unregistered.
        repository.searchResult = StockResult.Failure(StockFailure.Offline)
        vm.onScanned("4006381333931")
        advanceUntilIdle()
        assertNull(vm.uiState.value.unknownBarcode)
        assertEquals(R.string.stock_error_no_connection, vm.uiState.value.message)
    }

    @Test
    fun `losing the module shows the access removed state and no parts`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = StockListViewModel(repository, notices)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.parts.size)

        repository.searchResult = StockResult.Failure(StockFailure.AccessRequired)
        vm.refresh()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.accessRemoved)
        assertTrue(vm.uiState.value.parts.isEmpty())
    }

    @Test
    fun `a failed refresh keeps the parts and offers a retry`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = StockListViewModel(repository, notices)
        vm.refresh()
        advanceUntilIdle()

        repository.searchResult = StockResult.Failure(StockFailure.Offline)
        vm.refresh()
        advanceUntilIdle()

        assertEquals(R.string.stock_error_no_connection, vm.uiState.value.loadError)
        assertEquals(1, vm.uiState.value.parts.size)
        assertFalse(vm.uiState.value.loading)
    }

    @Test
    fun `the save notice is shown on the list and its undo takes the movement back once`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = StockListViewModel(repository, notices)
        val notice = StockNotice(StockNoticeKind.MOVED, stockPart(stock = "10"), movementId = "mov-1")
        notices.post(notice)
        advanceUntilIdle()
        assertEquals(notice, vm.uiState.value.notice)

        vm.onUndo(notice)
        vm.onUndo(notice)
        advanceUntilIdle()

        assertEquals(listOf("mov-1"), repository.undone)
        // The list tells the result with the server's stock and reads the parts again.
        assertEquals(StockNoticeKind.UNDONE, vm.uiState.value.notice!!.kind)
        assertNull(vm.uiState.value.notice!!.movementId)
        assertTrue(repository.searches.isNotEmpty())
    }

    // --- Move ---

    @Test
    fun `stock out needs a destination and sends the chosen vehicle with a request id`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        assertEquals(StockDirection.OUT, vm.uiState.value.direction)
        assertFalse(vm.uiState.value.canSave)

        vm.onSave()
        assertTrue(repository.moves.isEmpty())

        vm.onQuantityStep(1)
        vm.onQuantityStep(1)
        vm.onDestinationSelected(StockDestination.Unit(stockVehicle()))
        vm.onNoteChanged(" front axle ")
        assertTrue(vm.uiState.value.canSave)
        vm.onSave()
        advanceUntilIdle()

        val move = repository.moves.single()
        assertEquals(BigDecimal("3"), move.quantity)
        assertEquals(StockDestination.Unit(stockVehicle()), move.destination)
        assertEquals("front axle", move.note)
        assertEquals("req-1", move.clientRequestId)
        assertTrue(vm.uiState.value.done)
        // The list shows the new stock the server answered.
        val notice = notices.latest.value!!
        assertEquals(StockNoticeKind.MOVED, notice.kind)
        assertEquals(BigDecimal("9"), notice.part.stock)
        assertEquals("mov-1", notice.movementId)
    }

    @Test
    fun `stock in needs no destination and a trailer or the workshop can be chosen for stock out`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = moveViewModel(repository)
        advanceUntilIdle()

        vm.onDirectionChanged(StockDirection.IN)
        vm.onQuantityChanged("2,5")
        assertTrue(vm.uiState.value.canSave)
        vm.onSave()
        advanceUntilIdle()
        assertNull(repository.moves.single().destination)
        assertEquals(BigDecimal("2.5"), repository.moves.single().quantity)

        val second = moveViewModel(repository)
        advanceUntilIdle()
        second.onDestinationSelected(StockDestination.Unit(stockTrailer()))
        second.onDestinationCleared()
        assertFalse(second.uiState.value.canSave)
        second.onDestinationSelected(StockDestination.Workshop)
        second.onSave()
        advanceUntilIdle()
        assertEquals(StockDestination.Workshop, repository.moves.last().destination)
    }

    @Test
    fun `a part with nothing in stock starts with stock in`() = runTest {
        val vm = moveViewModel(FakeWorkshopStockRepository(stockPart(stock = "0")))
        advanceUntilIdle()

        assertEquals(StockDirection.IN, vm.uiState.value.direction)
    }

    @Test
    fun `a second tap while the save waits is ignored`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.gate = CompletableDeferred()
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onDestinationSelected(StockDestination.Workshop)

        vm.onSave()
        vm.onSave()
        assertTrue(vm.uiState.value.saving)
        assertFalse(vm.uiState.value.canSave)
        repository.gate!!.complete(Unit)
        advanceUntilIdle()
        vm.onSave()
        advanceUntilIdle()

        assertEquals(1, repository.moves.size)
        assertTrue(vm.uiState.value.done)
    }

    @Test
    fun `offline keeps the form, never reports success and the retry reuses the request id`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.saveFailure = StockFailure.Offline
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onQuantityChanged("2")
        vm.onDestinationSelected(StockDestination.Unit(stockVehicle()))

        vm.onSave()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.done)
        assertNull(notices.latest.value)
        assertEquals(StockMoveError.Message(R.string.stock_error_offline), state.error)
        assertEquals("2", state.quantityText)
        assertEquals(StockDestination.Unit(stockVehicle()), state.destination)
        assertTrue(state.canSave)

        repository.saveFailure = null
        vm.onSave()
        advanceUntilIdle()

        assertEquals(listOf("req-1", "req-1"), repository.moves.map { it.clientRequestId })
        assertTrue(vm.uiState.value.done)
    }

    @Test
    fun `a changed form after a failed send is a new request`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.saveFailure = StockFailure.Offline
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onDestinationSelected(StockDestination.Workshop)
        vm.onSave()
        advanceUntilIdle()

        vm.onQuantityChanged("4")
        vm.onSave()
        advanceUntilIdle()

        assertEquals(listOf("req-1", "req-2"), repository.moves.map { it.clientRequestId })
    }

    @Test
    fun `not enough stock shows what is available and keeps the form`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.saveFailure = StockFailure.NotEnoughStock(BigDecimal("3"), stockPart(stock = "3"))
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onQuantityChanged("5")
        vm.onDestinationSelected(StockDestination.Workshop)

        vm.onSave()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(StockMoveError.NotEnough(BigDecimal("3")), state.error)
        assertEquals(BigDecimal("3"), state.part!!.stock)
        assertFalse(state.done)
        assertEquals("5", state.quantityText)
        // The server refused: the next attempt is a new request.
        repository.saveFailure = null
        vm.onQuantityChanged("3")
        vm.onSave()
        advanceUntilIdle()
        assertEquals(listOf("req-1", "req-2"), repository.moves.map { it.clientRequestId })
    }

    @Test
    fun `quantity must be more than zero with at most three decimals`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onDirectionChanged(StockDirection.IN)

        for (text in listOf("", "0", "1.2345", "100001", "1.2.3")) {
            vm.onQuantityChanged(text)
            assertFalse("'$text' must not be accepted", vm.uiState.value.canSave)
        }
        vm.onQuantityChanged("abc12x")
        assertEquals("12", vm.uiState.value.quantityText)
        // The minus button never goes below one.
        vm.onQuantityChanged("1")
        vm.onQuantityStep(-1)
        assertEquals("1", vm.uiState.value.quantityText)
        vm.onQuantityChanged("0.125")
        assertTrue(vm.uiState.value.canSave)
        assertTrue(StockRules.isValidMoveQuantity(BigDecimal("100000")))
    }

    @Test
    fun `losing the module while saving shows the access removed state`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.saveFailure = StockFailure.AccessRequired
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        vm.onDestinationSelected(StockDestination.Workshop)

        vm.onSave()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.accessRemoved)
        assertFalse(vm.uiState.value.done)
        assertFalse(vm.uiState.value.canSave)
    }

    @Test
    fun `vehicles are searched after a pause from two characters on`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.targetList = listOf(stockVehicle(), stockTrailer())
        val vm = moveViewModel(repository)
        advanceUntilIdle()

        vm.onTargetQueryChanged("4")
        advanceUntilIdle()
        assertTrue(repository.targetSearches.isEmpty())

        vm.onTargetQueryChanged("42")
        advanceUntilIdle()

        assertEquals(listOf("42"), repository.targetSearches)
        assertEquals(2, vm.uiState.value.targets.size)
        assertTrue(vm.uiState.value.targetsSearched)
    }

    @Test
    fun `undo takes a movement back once and shows the server's stock`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.movementList = listOf(movement("mov-1"), movement("mov-0", canUndo = false))
        val vm = moveViewModel(repository)
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.movements.size)

        // An entry the server does not let this account take back is never sent.
        vm.onUndo(movement("mov-0", canUndo = false))
        repository.currentPart = stockPart(stock = "14")
        repository.movementList = listOf(movement("mov-0", canUndo = false))
        vm.onUndo(movement("mov-1"))
        advanceUntilIdle()

        assertEquals(listOf("mov-1"), repository.undone)
        assertEquals(BigDecimal("14"), vm.uiState.value.part!!.stock)
        assertEquals(listOf("mov-0"), vm.uiState.value.movements.map { it.id })
        assertEquals(R.string.stock_undone_short, vm.uiState.value.message)

        repository.undoFailure = StockFailure.UndoNotAllowed
        vm.onUndo(movement("mov-9"))
        advanceUntilIdle()
        assertEquals(R.string.stock_error_undo_not_allowed, vm.uiState.value.message)
    }

    // --- New part ---

    @Test
    fun `new part needs a name and sends the scanned barcode, the unit and the quantity on hand`() = runTest {
        val repository = FakeWorkshopStockRepository()
        val vm = StockNewPartViewModel(" 4006381333931 ", repository, notices)
        assertEquals("4006381333931", vm.uiState.value.barcode)
        assertFalse(vm.uiState.value.canSave)

        vm.onNameChanged(" Wiper blade ")
        vm.onUnitSelected(StockUnit.SET)
        vm.onQuantityChanged("4")
        vm.onSave()
        advanceUntilIdle()

        val created = repository.created.single()
        assertEquals("Wiper blade", created.name)
        assertEquals("4006381333931", created.barcode)
        assertEquals(StockUnit.SET, created.unit)
        assertEquals(BigDecimal("4"), created.initialQuantity)
        assertTrue(vm.uiState.value.done)
        assertEquals(StockNoticeKind.PART_CREATED, notices.latest.value!!.kind)
    }

    @Test
    fun `new part without barcode and quantity sends none and a double tap creates one part`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.gate = CompletableDeferred()
        val vm = StockNewPartViewModel(null, repository, notices)
        vm.onNameChanged("Grease")

        vm.onSave()
        vm.onSave()
        repository.gate!!.complete(Unit)
        advanceUntilIdle()

        val created = repository.created.single()
        assertNull(created.barcode)
        assertEquals(BigDecimal.ZERO, created.initialQuantity)
        assertEquals(StockUnit.PIECES, created.unit)
    }

    @Test
    fun `a barcode already in use offers the part that carries it, and offline keeps the form`() = runTest {
        val repository = FakeWorkshopStockRepository()
        repository.createFailure = StockFailure.BarcodeInUse(stockPart())
        val vm = StockNewPartViewModel("5901234123457", repository, notices)
        vm.onNameChanged("Filter")

        vm.onSave()
        advanceUntilIdle()
        assertEquals("part-1", vm.uiState.value.existingPart!!.id)
        assertFalse(vm.uiState.value.done)
        assertNull(notices.latest.value)

        repository.createFailure = StockFailure.Offline
        vm.onBarcodeChanged("")
        vm.onSave()
        advanceUntilIdle()
        assertNull(vm.uiState.value.existingPart)
        assertEquals(R.string.stock_error_offline, vm.uiState.value.error)
        assertEquals("Filter", vm.uiState.value.name)
        assertTrue(vm.uiState.value.canSave)

        vm.onQuantityChanged("1.23456")
        vm.onSave()
        assertEquals(R.string.stock_error_quantity_on_hand, vm.uiState.value.error)
    }
}
