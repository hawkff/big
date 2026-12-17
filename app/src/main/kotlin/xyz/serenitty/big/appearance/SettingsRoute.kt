package xyz.serenitty.big.appearance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.backup.BackupControls
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SettingsGroup
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.platform.AppVersion

/** Settings destinations. A null [group] is the index; [onRestored] runs after a confirmed backup restore. */
@Composable
fun SettingsRoute(
    group: SettingsGroup?,
    settings: SignPreferences,
    revision: Long,
    actions: FeatureActions,
    onChange: (SignPreferences) -> Unit,
    onOpenGroup: (SettingsGroup) -> Unit,
    onBack: () -> Unit,
    onRestored: () -> Unit,
) {
    if (group == null) {
        SettingsIndex(settings, onOpenGroup, onBack)
    } else {
        SettingsScreen(settings, onChange, onBack, group) { BackupControls(actions, revision, onRestored = onRestored) }
    }
}

// System Back on the index is left to the navigation host so it can show the predictive back preview.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsIndex(settings: SignPreferences, onOpenGroup: (SettingsGroup) -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            TopAppBar(
                title = { Text(stringResource(R.string.appearance_settings), Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.appearance_back))
                    }
                },
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
            GroupCard(Modifier.padding(top = 4.dp)) {
                for (group in SettingsGroup.entries) {
                    SettingsListItem(
                        stringResource(group.label),
                        Modifier.clickable(role = Role.Button) { onOpenGroup(group) },
                        supporting = settingsSummary(group, settings),
                        leading = { IconDisc(group.icon) },
                        trailing = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
                        supportingLines = 2,
                    )
                }
            }
            SectionLabel(stringResource(R.string.appearance_about))
            GroupCard { AppVersion() }
        }
    }
}

@Composable
private fun settingsSummary(group: SettingsGroup, settings: SignPreferences): String = when (group) {
    SettingsGroup.SIGN -> stringResource(
        R.string.appearance_summary_pair,
        stringResource(signFontFace(settings.font).label),
        stringResource(settings.lettering.label),
    )
    SettingsGroup.APP -> stringResource(
        R.string.appearance_summary_pair,
        stringResource(R.string.appearance_labeled_value, stringResource(R.string.appearance_palette), stringResource(settings.palette.label)),
        stringResource(R.string.appearance_labeled_value, stringResource(R.string.appearance_glass), stringResource(settings.glass.label)),
    )
    SettingsGroup.PRESENTATION -> listOf(
        R.string.appearance_max_brightness to settings.maxBrightness,
        R.string.appearance_attention_flash to settings.attentionFlash,
        R.string.appearance_shake_flash to (settings.shakeToFlash && settings.attentionFlash),
        R.string.appearance_haptics to settings.haptics,
    ).filter { it.second }.map { stringResource(it.first) }.ifEmpty { listOf(stringResource(R.string.appearance_summary_off)) }
        .joinToString(stringResource(R.string.appearance_summary_separator))
    SettingsGroup.DATA -> stringResource(R.string.appearance_summary_data)
}

internal val SettingsGroup.label: Int
    get() = when (this) {
        SettingsGroup.SIGN -> R.string.appearance_group_sign
        SettingsGroup.APP -> R.string.appearance_group_app
        SettingsGroup.PRESENTATION -> R.string.appearance_group_presentation
        SettingsGroup.DATA -> R.string.appearance_group_data
    }

private val SettingsGroup.icon
    get() = when (this) {
        SettingsGroup.SIGN -> Icons.Rounded.TextFields
        SettingsGroup.APP -> Icons.Rounded.Palette
        SettingsGroup.PRESENTATION -> Icons.Rounded.Slideshow
        SettingsGroup.DATA -> Icons.Rounded.Shield
    }
