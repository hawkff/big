package xyz.serenitty.big.platform

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import xyz.serenitty.big.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LauncherIconChoicesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inlineRowSwitchesTheAliasAndStaysSelectedWhenThePageReopens() {
        val context = compose.activity
        val original = activeLauncherIcon(context)
        assumeTrue("Expected exactly one registered launcher alias", original != null)
        checkNotNull(original)
        val alternate = LauncherIcon.entries.first { it != original && !it.inverse }
        var page by mutableIntStateOf(0)
        compose.setContent {
            key(page) { Column(Modifier.verticalScroll(rememberScrollState())) { LauncherIconChoices() } }
        }
        try {
            compose.onNodeWithText(label(original)).performScrollTo().assertIsSelected()
            compose.onNodeWithText(label(alternate)).performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText(label(original)).performScrollTo().assertIsNotSelected()
            assertEquals(alternate, activeLauncherIcon(context))

            compose.runOnIdle { page++ }
            compose.onNodeWithText(label(alternate)).performScrollTo().assertIsSelected()
            compose.onNodeWithText(label(original)).performScrollTo().assertIsNotSelected()
        } finally {
            compose.runOnIdle { assertTrue(selectLauncherIcon(context, original)) }
        }
        assertEquals(original, activeLauncherIcon(context))
    }

    private fun label(icon: LauncherIcon): String {
        val mark = compose.activity.getString(icon.label)
        return if (icon.inverse) compose.activity.getString(R.string.platform_icon_inverse, mark) else mark
    }
}
