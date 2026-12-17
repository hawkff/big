package xyz.serenitty.big.glass

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.SignPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class GlassSheetHostTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun closedContentKeepsItsStateAndOpenSheetIsModalScrollableAndDismissible() {
        var open by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding().testTag("viewport")) {
                    GlassSheetHost(SignPreferences(), open, { open = false }, "Launcher icon", sheet = {
                        Spacer(Modifier.height(2_000.dp))
                        Text("Last icon")
                    }) {
                        var launches by remember { mutableIntStateOf(0) }
                        TextButton(onClick = { launches++; open = true }) { Text("Open $launches") }
                    }
                }
            }
        }
        val pane = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Launcher icon"))
        val viewport = compose.onNodeWithTag("viewport")
        val title = compose.onNodeWithText("Launcher icon")
        title.assertDoesNotExist()
        compose.onNodeWithText("Open 0").assertIsDisplayed().performClick()
        compose.onNodeWithText("Open 1").assertDoesNotExist()
        title.assertIsDisplayed()
        val bounds = pane.fetchSemanticsNode().boundsInRoot
        val host = viewport.fetchSemanticsNode().boundsInRoot
        assertEquals(host.bottom, bounds.bottom, 1f)
        assertTrue(bounds.height <= host.height * 0.8f + 1f)
        compose.onNodeWithText("Last icon").performScrollTo().assertIsDisplayed()

        // This is over the old button but can only reach the scrim.
        viewport.performTouchInput { click(Offset(16.dp.toPx(), 20.dp.toPx())) }
        title.assertDoesNotExist()
        compose.onNodeWithText("Open 1").assertIsDisplayed().performClick()
        pane.performSemanticsAction(SemanticsActions.Dismiss)
        title.assertDoesNotExist()
        compose.onNodeWithText("Open 2").performClick()
        title.assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        title.assertDoesNotExist()
        compose.onNodeWithText("Open 3").assertIsDisplayed()
    }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun hardwareBlurSamplesTheBottomStripeRatherThanTheScreenTop() {
        val frosted = SignPreferences(pureBlack = true, glass = Glass.FROSTED, blurDp = 8, tintPercent = 0, rimPercent = 0)
        var settings by mutableStateOf(frosted)
        var fallback: String? = null
        compose.setContent {
            MaterialTheme {
                val reason = glassFallbackReason(frosted)
                SideEffect { fallback = reason }
                Box(Modifier.fillMaxSize().safeDrawingPadding().testTag("viewport")) {
                    GlassSheetHost(settings, true, {}, "Launcher icon", sheet = { Spacer(Modifier.height(72.dp)) }) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(Color.Black)
                            drawRect(
                                Color.White,
                                topLeft = Offset(0f, size.height - 24.dp.toPx()),
                                size = Size(size.width, 16.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
        val unavailable = compose.runOnIdle { fallback }
        assumeTrue(unavailable ?: "Hardware glass available", unavailable == null)
        val viewport = compose.onNodeWithTag("viewport")
        val pixelsFromBottom = with(compose.density) { 4.dp.roundToPx().coerceAtLeast(1) }
        fun bottomPixel(): Color {
            val image = viewport.captureToImage()
            return image.toPixelMap()[image.width / 2, image.height - pixelsFromBottom]
        }
        val blurred = bottomPixel()
        compose.runOnIdle { settings = frosted.copy(glass = Glass.OFF) }
        assertEquals(Color.Black.toArgb(), bottomPixel().toArgb())
        assertTrue("Blur spreads the bottom stripe; the same coordinates at the screen top are black", blurred.red > 0.03f)
    }
}
