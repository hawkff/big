package xyz.serenitty.big.sign

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import xyz.serenitty.big.contract.Lettering
import xyz.serenitty.big.contract.SignPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FittedSignRenderingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun fittedLedGlyphsKeepInkedCellsAndClearGapsOnHardware() {
        val text = "█ Cafe\u0301 出口\nالمخرج 🧭"
        assertHardwareLedPixels(text, text)
    }

    @Test
    fun scrollingLedGlyphsKeepInkedCellsAndClearGapsOnHardware() {
        val text = "████ Cafe\u0301 出口\nالمخرج 🧭\n" + "words ".repeat(1_500)
        val firstChunkEnd = runBlocking { signScrollChunkEnds(text).first() }
        assertHardwareLedPixels(text, text.substring(0, firstChunkEnd))
    }

    private fun assertHardwareLedPixels(text: String, renderedText: String) {
        val lettering = mutableStateOf(Lettering.SOLID)
        compose.setContent {
            MaterialTheme {
                // Window captures include system overlays; compare only an interior sign viewport.
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    FittedSign(
                        text = text,
                        presentation = true,
                        modifier = Modifier.size(260.dp, 200.dp),
                        settings = SignPreferences(ink = Color.RED, paper = Color.BLACK, lettering = lettering.value),
                    )
                }
            }
        }
        compose.runOnIdle { assertTrue(compose.activity.window.decorView.isHardwareAccelerated) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(renderedText).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNodeWithText(renderedText)

        fun pixels(style: Lettering): IntArray {
            compose.runOnIdle { lettering.value = style }
            val bitmap = node.captureToImage().asAndroidBitmap()
            return IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        }

        assertLedGlyphPixels(pixels(Lettering.SOLID), pixels(Lettering.ROUND_LED), pixels(Lettering.SQUARE_LED), Color.BLACK)
    }
}
