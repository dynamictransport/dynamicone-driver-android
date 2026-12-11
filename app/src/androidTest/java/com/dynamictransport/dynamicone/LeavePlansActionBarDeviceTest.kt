package com.dynamictransport.dynamicone

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dynamictransport.dynamicone.core.design.theme.DynamicOneTheme
import com.dynamictransport.dynamicone.feature.leaveplans.LeavePlansScreen
import com.dynamictransport.dynamicone.feature.leaveplans.LeavePlansUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The leave list draws edge to edge like the app: its "add" button must stay above the system navigation bar, where a
 * phone's back/home buttons would otherwise cover it.
 */
@RunWith(AndroidJUnit4::class)
class LeavePlansActionBarDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun addButtonStaysAboveTheSystemNavigationBar() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            DynamicOneTheme {
                LeavePlansScreen(
                    state = LeavePlansUiState(loaded = true),
                    onBack = {}, onRefresh = {}, onAdd = {}, onEditDates = {}, onRequestChange = {},
                    onAcceptSuggestion = {}, onWithdraw = {}, onDismissFailed = {}, onMessageShown = {},
                )
            }
        }
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        val navBarPx = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)!!
            .getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        val root = compose.onRoot().getBoundsInRoot()
        val button = compose.onNodeWithTag("leave_add").getBoundsInRoot()
        val gapAboveNavBar: Dp = root.bottom - button.bottom - Dp(navBarPx / density)
        assertTrue("button ends ${gapAboveNavBar} above the navigation bar", gapAboveNavBar >= Dp(0f))
    }
}
