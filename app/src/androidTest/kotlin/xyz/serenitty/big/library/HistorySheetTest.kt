package xyz.serenitty.big.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import xyz.serenitty.big.state.RecentItem
import org.junit.Rule
import org.junit.Test

class HistorySheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theSheetPreviewsAtMostTwelvePinsAndTwentyRecents() {
        compose.setContent {
            MaterialTheme {
                HistorySheet(
                    recents = (1L..30L).map { RecentItem(it, "Recent $it") },
                    favorites = (101L..130L).map { RecentItem(it, "Pin ${it - 100}") },
                    onShowRecent = {}, onShowFavorite = {}, onBrowseLibrary = {}, onStartChat = {},
                )
            }
        }
        compose.onNodeWithText("Pin 12").assertExists()
        compose.onNodeWithText("Pin 13").assertDoesNotExist()
        compose.onNodeWithText("Recent 20").assertExists()
        compose.onNodeWithText("Recent 21").assertDoesNotExist()
        compose.onNodeWithText("Browse library").assertExists()
        compose.onNodeWithText("Start chat").assertExists()
    }
}
