package xyz.serenitty.big.acceptance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import xyz.serenitty.big.MainActivity
import xyz.serenitty.big.R
import xyz.serenitty.big.state.SignViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StaticSignTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun recreatedActivityKeepsMultilineSignInDisplayMode() {
        val message = "  Gate B\nNorth entrance  "
        val field = compose.onNode(hasSetTextAction())
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        field.performTextReplacement(message)
        compose.onNodeWithText(compose.activity.getString(R.string.sign_show)).performClick()
        waitForSign(message)
        compose.activityRule.scenario.recreate()
        waitForSign(message)
        field.assertDoesNotExist()
        compose.onNodeWithText(message).assertIsDisplayed().performClick()
        field.assertTextContains(message)
    }

    @Test
    fun largePasteSurvivesRecreationWithoutPuttingTheBodyInOneTextField() {
        val store = compose.runOnUiThread { SignViewModel(compose.activity.application) }
        compose.waitUntil(10_000) { store.ui.value.ready }
        val before = store.ui.value.text
        val text = "North gate\n" + "🚉A".repeat(450_000)
        try {
            compose.runOnIdle { store.edit("Paste here") }
            val field = compose.onNode(hasSetTextAction())
            field.performTextReplacement(text)
            compose.onNodeWithText(compose.activity.getString(R.string.sign_show)).performClick()
            compose.waitUntil(30_000) { store.ui.value.recents.any { it.preview.startsWith("North gate") } }
            compose.activityRule.scenario.recreate()
            field.assertDoesNotExist()
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            val visible = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
            assertTrue(visible.isNotEmpty() && visible.length < 32_768)
            assertEquals(text, store.ui.value.text)
        } finally {
            compose.runOnIdle { store.edit(before) }
        }
    }

    private fun waitForSign(message: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().size == 1 }
    }
}
