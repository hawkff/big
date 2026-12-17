@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package xyz.serenitty.big.library

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.state.RecentItem

// The sheet composes every row eagerly; the library lists the rest.
private const val HISTORY_SHEET_PINNED = 12
private const val HISTORY_SHEET_RECENTS = 20

/**
 * Non-scrolling content for the shell's history sheet. The two ways onward come first, so they stay in reach above a
 * long list. Every row shows its sign right away.
 */
@Composable
fun HistorySheet(
    recents: List<RecentItem>,
    favorites: List<RecentItem>,
    onShowRecent: (Long) -> Unit,
    onShowFavorite: (Long) -> Unit,
    onBrowseLibrary: () -> Unit,
    onStartChat: () -> Unit,
) {
    Column {
        FlowRow(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryLink(Icons.AutoMirrored.Rounded.LibraryBooks, R.string.library_browse, onBrowseLibrary)
            HistoryLink(Icons.Rounded.Forum, R.string.library_start_chat, onStartChat)
        }
        if (recents.isEmpty() && favorites.isEmpty()) LibraryEmpty(Icons.Rounded.History, R.string.library_history_empty)
        if (favorites.isNotEmpty()) HistoryHeading(R.string.library_pinned)
        for (favorite in favorites.take(HISTORY_SHEET_PINNED)) HistoryRow(Icons.Rounded.PushPin, favorite.preview) { onShowFavorite(favorite.id) }
        if (recents.isNotEmpty()) HistoryHeading(R.string.library_recent)
        for (recent in recents.take(HISTORY_SHEET_RECENTS)) HistoryRow(Icons.Rounded.History, recent.preview) { onShowRecent(recent.id) }
    }
}

@Composable
private fun HistoryLink(icon: ImageVector, @StringRes label: Int, onClick: () -> Unit) {
    FilledTonalButton(onClick, Modifier.heightIn(min = 48.dp)) {
        Icon(icon, contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing))
        Text(stringResource(label))
    }
}

@Composable
private fun HistoryHeading(@StringRes label: Int) {
    Text(
        stringResource(label),
        // Lines up with the icons of the rows below.
        Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun HistoryRow(icon: ImageVector, preview: String, onShow: () -> Unit) {
    ListItem(
        headlineContent = { LibraryPreview(preview, maxLines = 2) },
        modifier = Modifier.clickable(onClickLabel = stringResource(R.string.library_show), role = Role.Button, onClick = onShow),
        leadingContent = { Icon(icon, contentDescription = null, Modifier.alpha(0.7f), tint = LocalContentColor.current) },
        colors = libraryItemColors(),
    )
}
