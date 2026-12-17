package xyz.serenitty.big.platform

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R

/** Rows for a group: the app and its version, then the public links a distribution build supplies. */
@Composable
fun AppVersion() {
    val context = LocalContext.current
    @Suppress("DEPRECATION") // The flags overload works at minSdk.
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    ListItem(
        headlineContent = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold) },
        supportingContent = version?.let { { Text(stringResource(R.string.platform_app_version, it)) } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )

    val listing = stringResource(R.string.platform_public_listing).trim()
    val contact = stringResource(R.string.platform_public_contact).trim()
    var unavailable by remember { mutableStateOf(false) }
    fun launch(intent: Intent) {
        try { context.startActivity(intent); unavailable = false }
        catch (_: ActivityNotFoundException) { unavailable = true }
    }
    if (listing.isNotEmpty()) {
        AboutLink(R.string.platform_share_app) {
            launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, listing), null))
        }
        AboutLink(R.string.platform_rate_app) { launch(Intent(Intent.ACTION_VIEW, Uri.parse(listing))) }
    }
    if (contact.isNotEmpty()) {
        AboutLink(R.string.platform_contact) { launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", contact, null))) }
    }
    if (unavailable) {
        Text(
            stringResource(R.string.platform_no_handler),
            Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun AboutLink(@StringRes label: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
