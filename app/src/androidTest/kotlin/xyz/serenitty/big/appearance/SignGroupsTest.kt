package xyz.serenitty.big.appearance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class SignGroupsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aGroupStacksItsRowsAndDrawsOneSeamBetweenTheOnesThatTakeRoom() {
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(surfaceContainerLow = Color.White, onSurface = Color.Black)) {
                GroupCard(Modifier.testTag("group")) {
                    Box(Modifier.fillMaxWidth().height(40.dp).testTag("first"))
                    // A row that is composed but shows nothing must not get a seam of its own.
                    Box(Modifier)
                    Box(Modifier.fillMaxWidth().height(40.dp).testTag("second"))
                }
            }
        }
        val first = compose.onNodeWithTag("first").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("second").fetchSemanticsNode().boundsInRoot
        assertEquals(first.bottom, second.top, 0f)
        val group = compose.onNodeWithTag("group")
        assertEquals(second.bottom - first.top, group.fetchSemanticsNode().boundsInRoot.height, 0f)

        val pixels = group.captureToImage().toPixelMap()
        val seam = first.height.toInt()
        assertNotEquals("No seam between the rows", Color.White, pixels[pixels.width / 2, seam])
        for (y in listOf(seam / 2, seam + seam / 2)) assertEquals("Row at $y", Color.White, pixels[pixels.width / 2, y])
    }
}
