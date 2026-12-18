package com.dynamictransport.dynamicone.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockTargetKind
import com.dynamictransport.dynamicone.domain.model.StockUnit
import com.dynamictransport.dynamicone.feature.stock.StockDirection
import com.dynamictransport.dynamicone.feature.stock.StockListScreen
import com.dynamictransport.dynamicone.feature.stock.StockListUiState
import com.dynamictransport.dynamicone.feature.stock.StockMoveError
import com.dynamictransport.dynamicone.feature.stock.StockMoveScreen
import com.dynamictransport.dynamicone.feature.stock.StockMoveUiState
import com.dynamictransport.dynamicone.feature.stock.StockNewPartScreen
import com.dynamictransport.dynamicone.feature.stock.StockNewPartUiState
import com.dynamictransport.dynamicone.testing.stockPart
import com.dynamictransport.dynamicone.testing.stockTrailer
import com.dynamictransport.dynamicone.testing.stockVehicle
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

/** The three workshop stock screens (docs/34): one dominant action, big targets, states told with text. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class StockScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var scans = 0
    private var newParts = 0
    private var saves = 0
    private val opened = mutableListOf<String>()
    private val registered = mutableListOf<String>()
    private val destinations = mutableListOf<StockDestination>()
    private val undone = mutableListOf<String>()
    private val units = mutableListOf<StockUnit>()

    private val parts = listOf(
        stockPart("part-1", "Oil filter", stock = "12", minimumStock = "5"),
        stockPart("part-2", "Brake pad set", stock = "2", minimumStock = "4", unit = "set"),
        stockPart("part-3", "Coolant", stock = "0", unit = "l"),
    )

    private fun setList(state: StockListUiState) = composeRule.setContent {
        DynamicOneTheme(darkTheme = false) {
            StockListScreen(
                state = state,
                onBack = null,
                onRefresh = {},
                onQueryChanged = {},
                onScan = { scans++ },
                onOpenPart = { opened += it.id },
                onNewPart = { newParts++ },
                onRegisterUnknown = { registered += it },
                onUnknownDismissed = {},
                onNoticeShown = {},
                onUndo = {},
                onMessageShown = {},
            )
        }
    }

    private fun setMove(state: StockMoveUiState) = composeRule.setContent {
        DynamicOneTheme(darkTheme = false) {
            StockMoveScreen(
                state = state,
                onBack = {},
                onRetry = {},
                onDirectionChanged = {},
                onQuantityChanged = {},
                onQuantityStep = {},
                onDestinationSelected = { destinations += it },
                onDestinationCleared = {},
                onTargetQueryChanged = {},
                onNoteChanged = {},
                onSave = { saves++ },
                onUndo = { undone += it.id },
                onMessageShown = {},
            )
        }
    }

    private fun setNewPart(state: StockNewPartUiState, onOpenExisting: (StockPart) -> Unit = {}) = composeRule.setContent {
        DynamicOneTheme(darkTheme = false) {
            StockNewPartScreen(
                state = state,
                onBack = {},
                onNameChanged = {},
                onBarcodeChanged = {},
                onScan = { scans++ },
                onUnitSelected = { units += it },
                onQuantityChanged = {},
                onSave = { saves++ },
                onOpenExisting = onOpenExisting,
            )
        }
    }

    private fun movement(id: String, canUndo: Boolean) = StockMovement(
        id = id, occurredAt = null, isReceipt = false, quantity = BigDecimal("2"), unit = "pcs", partId = "part-1", partName = "Oil filter",
        partCode = "P-0001", targetKind = StockTargetKind.VEHICLE, targetDynaCode = "Dyna042", targetPlate = "WGM 12345",
        driverName = "Test Driver", note = null, actorName = "Test Technician", stockAfter = BigDecimal("10"), canUndo = canUndo,
    )

    @Test
    fun listShowsStockWithLowAndNoneLeftAndOneDominantScanAction() {
        setList(StockListUiState(parts = parts, total = 3, loaded = true))

        composeRule.onNodeWithText("Oil filter").assertIsDisplayed()
        composeRule.onNodeWithText("12 pcs").assertIsDisplayed()
        composeRule.onNodeWithText("2 set").assertIsDisplayed()
        composeRule.onNodeWithText("Low").assertIsDisplayed()
        composeRule.onNodeWithText("0 l").assertIsDisplayed()
        composeRule.onNodeWithText("None left").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_scan").assertTextContains("Scan barcode").assertHeightIsAtLeast(64.dp).performClick()
        composeRule.onNodeWithTag("stock_new_part").assertHeightIsAtLeast(56.dp).performClick()
        composeRule.onNodeWithTag("stock_part_part-2").performClick()

        assertEquals(1, scans)
        assertEquals(1, newParts)
        assertEquals(listOf("part-2"), opened)
    }

    @Test
    fun anUnknownBarcodeOffersRegisteringItAsANewPart() {
        setList(StockListUiState(loaded = true, query = "4006381333931", unknownBarcode = "4006381333931"))

        composeRule.onNodeWithText("This barcode is not registered").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_register_unknown").assertTextContains("Register as new part").performClick()

        assertEquals(listOf("4006381333931"), registered)
    }

    @Test
    fun accessRemovedHidesSearchAndActions() {
        setList(StockListUiState(accessRemoved = true))

        composeRule.onNodeWithTag("stock_access_removed").assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag("stock_scan")).assertCountEquals(0)
        composeRule.onAllNodes(hasTestTag("stock_search")).assertCountEquals(0)
    }

    @Test
    fun offlineListSaysSoAndOffersRetry() {
        setList(StockListUiState(loadError = R.string.stock_error_no_connection))

        composeRule.onNodeWithTag("stock_error").assertIsDisplayed()
        composeRule.onNodeWithText("No connection. Try again.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun stockOutAsksWhereToWithWorkshopUseFirstThenVehiclesWithDriverAndTrailers() {
        setMove(
            StockMoveUiState(
                part = parts[0],
                direction = StockDirection.OUT,
                targetQuery = "wgm",
                targets = listOf(stockVehicle(), stockVehicle("veh-2", driverName = null), stockTrailer()),
                targetsSearched = true,
            ),
        )

        composeRule.onNodeWithTag("stock_part_stock").assertTextContains("12 pcs")
        composeRule.onNodeWithTag("stock_direction_out").assertIsSelected().assertHeightIsAtLeast(64.dp)
        composeRule.onNodeWithTag("stock_quantity_minus").assertHeightIsAtLeast(64.dp)
        composeRule.onNodeWithTag("stock_quantity_plus").assertHeightIsAtLeast(64.dp)
        // Nothing can be saved until it is clear where the part goes.
        composeRule.onNodeWithTag("stock_save").assertIsNotEnabled()
        composeRule.onNodeWithText("Where to?").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_target_workshop").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_move").performScrollToNode(hasTestTag("stock_target_trl-1"))
        composeRule.onNodeWithText("Test Driver").assertIsDisplayed()
        composeRule.onNodeWithText("No driver assigned").assertIsDisplayed()
        composeRule.onNodeWithText("DynaT07 · WGM 9988P").assertIsDisplayed()
        composeRule.onNodeWithText("Trailer").assertIsDisplayed()
        // The row may sit half under the action bar after the scroll: use its click action, not a touch at its centre.
        composeRule.onNodeWithTag("stock_target_trl-1").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf<StockDestination>(StockDestination.Unit(stockTrailer())), destinations)
        assertEquals(0, saves)
    }

    @Test
    fun aChosenVehicleEnablesSaveAndNotEnoughStockSaysHowManyAreAvailable() {
        setMove(
            StockMoveUiState(
                part = parts[0].copy(stock = BigDecimal("3")),
                direction = StockDirection.OUT,
                quantityText = "5",
                destination = StockDestination.Unit(stockVehicle()),
                error = StockMoveError.NotEnough(BigDecimal("3")),
            ),
        )

        composeRule.onNodeWithTag("stock_destination").assertIsDisplayed()
        composeRule.onNodeWithText("Dyna042 · WGM 12345").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_move_error").assertIsDisplayed()
        composeRule.onNodeWithText("Not enough in stock. Available: 3 pcs").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_save").assertIsEnabled().assertHeightIsAtLeast(64.dp).performClick()

        assertEquals(1, saves)
    }

    @Test
    fun stockInNeedsNoDestinationAndASaveInFlightCannotBeTappedAgain() {
        setMove(StockMoveUiState(part = parts[0], direction = StockDirection.IN, quantityText = "4", saving = true))

        composeRule.onNodeWithTag("stock_direction_in").assertIsSelected()
        composeRule.onAllNodes(hasTestTag("stock_target_workshop")).assertCountEquals(0)
        composeRule.onNodeWithTag("stock_save").assertIsNotEnabled()
    }

    @Test
    fun recentMovementsOfferUndoOnlyWhereTheServerAllowsIt() {
        setMove(
            StockMoveUiState(
                part = parts[0],
                direction = StockDirection.IN,
                movements = listOf(movement("mov-2", canUndo = true), movement("mov-1", canUndo = false)),
            ),
        )

        composeRule.onNodeWithTag("stock_move").performScrollToNode(hasTestTag("stock_movements"))
        composeRule.onNodeWithTag("stock_move").performScrollToNode(hasTestTag("stock_undo_mov-2"))
        composeRule.onAllNodes(hasTestTag("stock_undo_mov-1")).assertCountEquals(0)
        composeRule.onNodeWithTag("stock_undo_mov-2").performClick()
        // Undo asks once before it is sent.
        assertEquals(emptyList<String>(), undone)
        composeRule.onNodeWithTag("stock_undo_confirm").performClick()

        assertEquals(listOf("mov-2"), undone)
    }

    @Test
    fun newPartNeedsANameAndOffersTheUnitsAndTheScanner() {
        setNewPart(StockNewPartUiState(barcode = "4006381333931"))

        composeRule.onNodeWithTag("stock_new_save").assertIsNotEnabled()
        composeRule.onNodeWithText("4006381333931").assertIsDisplayed()
        for (unit in listOf("pcs", "set", "l", "kg", "m")) composeRule.onNodeWithTag("stock_new_unit_$unit").assertIsDisplayed()
        composeRule.onNodeWithTag("stock_new_unit_pcs").assertIsSelected()
        composeRule.onNodeWithTag("stock_new_unit_kg").performClick()
        composeRule.onNodeWithTag("stock_new_scan").performClick()

        assertEquals(listOf(StockUnit.KILOGRAMS), units)
        assertEquals(1, scans)
    }

    @Test
    fun aBarcodeAlreadyInUseNamesThePartAndOpensIt() {
        val openedParts = mutableListOf<String>()
        setNewPart(StockNewPartUiState(name = "Filter", barcode = "5901234123457", existingPart = parts[0])) { openedParts += it.id }

        composeRule.onNodeWithTag("stock_new_existing").assertIsDisplayed()
        composeRule.onNodeWithText("This barcode is already registered: Oil filter").assertIsDisplayed()
        composeRule.onNodeWithText("Open part").performClick()
        composeRule.onNodeWithTag("stock_new_save").assertIsEnabled()

        assertEquals(listOf("part-1"), openedParts)
    }

    // --- Pictures for a design review: only written when STOCK_QA_DIR names a folder. ---

    private fun picture(name: String) {
        val dir = System.getenv("STOCK_QA_DIR")
        assumeTrue("STOCK_QA_DIR is not set", !dir.isNullOrBlank())
        val file = File(dir, "$name.png").apply { parentFile?.mkdirs() }
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pictureOfTheList() {
        setList(StockListUiState(parts = parts, total = 3, loaded = true))
        picture("stock-1-list")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pictureOfStockOut() {
        setMove(
            StockMoveUiState(
                part = parts[0],
                direction = StockDirection.OUT,
                quantityText = "2",
                targetQuery = "wgm",
                targets = listOf(stockVehicle(), stockTrailer()),
                targetsSearched = true,
            ),
        )
        picture("stock-2-out-where-to")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pictureOfStockOutReadyToSave() {
        setMove(StockMoveUiState(part = parts[0], direction = StockDirection.OUT, quantityText = "2", destination = StockDestination.Unit(stockVehicle())))
        picture("stock-3-out-ready")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pictureOfNewPart() {
        setNewPart(StockNewPartUiState(name = "Wiper blade", barcode = "4006381333931", quantityText = "4"))
        picture("stock-4-new-part")
    }
}
