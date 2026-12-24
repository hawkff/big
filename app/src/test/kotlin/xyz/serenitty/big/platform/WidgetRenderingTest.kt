package xyz.serenitty.big.platform

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetRenderingTest {

    @Test fun previewBudgetEllipsizesWithoutSplittingASurrogatePair() {
        val prefix = "x".repeat(510)
        assertEquals("$prefix😀", widgetText("$prefix😀"))
        assertEquals("$prefix…", widgetText("$prefix😀more"))
    }

    @Test fun bitmapScaleIsDensityLimitedAndHasABoundedLongEdge() {
        assertEquals(2f, widgetBitmapScale(56, 40, 2f), 0f)
        assertEquals(0.5f, widgetBitmapScale(512, 300, 4f), 0f)
        assertEquals(0.5f, widgetBitmapScale(300, 512, 4f), 0f)
    }
}
