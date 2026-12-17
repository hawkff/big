package xyz.serenitty.big.glass

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.SignPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt

class GlassScaffoldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun scrollContentStartsBelowMeasuredToolbarAndCanReachItsEnd() {
        var height by mutableStateOf(56.dp)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            MaterialTheme {
                GlassScaffold(SignPreferences(), toolbar = {
                    Spacer(Modifier.fillMaxWidth().height(height).testTag("toolbar"))
                }) { padding ->
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Column(Modifier.padding(padding).consumeWindowInsets(padding)) {
                            Spacer(Modifier.size(12.dp).testTag("first"))
                            Spacer(Modifier.height(2_000.dp))
                            Spacer(Modifier.size(12.dp).testTag("last"))
                        }
                    }
                }
            }
        }
        fun assertBelowBar() {
            val toolbar = compose.onNodeWithTag("toolbar").fetchSemanticsNode().boundsInRoot
            val first = compose.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
            assertEquals(toolbar.bottom, first.top, 1f)
        }
        assertBelowBar()
        compose.runOnIdle { height = 88.dp }
        assertBelowBar()
        compose.onNodeWithTag("last").performScrollTo().assertIsDisplayed()
    }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun realWindowPixelsShowBlurDisplacementAndLiveBackdropWithCrispControls() {
        val frosted = SignPreferences(pureBlack = true, glass = Glass.FROSTED, blurDp = 8, tintPercent = 0, rimPercent = 0)
        var settings by mutableStateOf(frosted)
        var stripeHeight by mutableStateOf(12.dp)
        var fallback: String? = null
        compose.setContent {
            MaterialTheme {
                val reason = glassFallbackReason(frosted)
                SideEffect { fallback = reason }
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    GlassScaffold(settings, toolbar = {
                        Box(Modifier.fillMaxWidth().height(64.dp).testTag("toolbar"), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(8.dp).background(Color.Green))
                        }
                    }) {
                        Canvas(Modifier.fillMaxSize().testTag("body")) {
                            drawRect(Color.White, size = Size(size.width, stripeHeight.toPx()))
                        }
                    }
                }
            }
        }
        val unavailable = compose.runOnIdle { fallback }
        assumeTrue(unavailable ?: "Hardware glass available", unavailable == null)
        fun toolbar() = compose.onNodeWithTag("toolbar").captureToImage()
        val blur = toolbar()
        compose.runOnIdle { settings = frosted.copy(glass = Glass.OFF) }
        val off = toolbar()
        assertEquals(Color.Black.toArgb(), sample(off, 15).toArgb())
        assertTrue("Frosted spreads the stripe across its edge", sample(blur, 15).red > 0.03f)

        val flat = frosted.copy(glass = Glass.REFRACTIVE, blurDp = 0, refractionPercent = 0)
        compose.runOnIdle { settings = flat }
        val unshifted = toolbar()
        compose.runOnIdle { settings = flat.copy(refractionPercent = 100) }
        val refracted = toolbar()
        assertTrue("Only refraction moves the stripe's edge", sample(unshifted, 4).red - sample(refracted, 4).red > 0.15f)

        compose.runOnIdle { stripeHeight = 26.dp }
        val updated = toolbar()
        assertTrue("A draw-only backdrop change refreshes refraction", sample(updated, 4).red - sample(refracted, 4).red > 0.15f)
        for (image in listOf(blur, off, unshifted, refracted, updated)) {
            assertEquals(Color.Green.toArgb(), sample(image, 32).toArgb())
        }
        val viewport = compose.onNodeWithTag("body").captureToImage()
        assertEquals(Color.Black.toArgb(), viewport.toPixelMap()[viewport.width / 2, viewport.height - 2].toArgb())
    }

    private fun sample(image: ImageBitmap, yDp: Int): Color =
        image.toPixelMap()[image.width / 2, (image.height * yDp / 64f).roundToInt()]
}
