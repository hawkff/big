package xyz.serenitty.big.appearance

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Glass
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SettingsGroup
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.glass.GlassScaffold
import xyz.serenitty.big.glass.GlassSheetHost
import xyz.serenitty.big.glass.glassFallbackReason
import xyz.serenitty.big.platform.LauncherIconChoices
import kotlin.math.roundToInt

internal const val SETTINGS_TOOLBAR_TAG = "appearance_settings_toolbar"

/** One settings group page. [dataControls] fills the [SettingsGroup.DATA] page. System Back is left to the navigation host. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: SignPreferences,
    onChange: (SignPreferences) -> Unit,
    onBack: () -> Unit,
    group: SettingsGroup,
    dataControls: @Composable () -> Unit,
) {
    val view = LocalView.current
    val change: (SignPreferences) -> Unit = {
        if (it != settings) {
            view.performSignHapticFeedback(it.haptics)
            onChange(it)
        }
    }
    // Preview continuous glass changes locally; commit a slider gesture only when it finishes.
    var glassDraft by remember(settings) { mutableStateOf(settings) }
    var colorTarget by rememberSaveable { mutableStateOf<SignColor?>(null) }
    var colorHex by rememberSaveable { mutableStateOf("") }
    // The last valid entry, so an incomplete hex never snaps the preview back to the saved color.
    var colorDraft by rememberSaveable { mutableIntStateOf(0) }
    val target = colorTarget
    val picked = parseSignColorHex(colorHex)
    val preview = if (target != null) target.applyTo(settings, colorDraft) else settings
    val closePicker = { colorTarget = null }
    val editHex: (String) -> Unit = { hex ->
        colorHex = hex
        parseSignColorHex(hex)?.let { colorDraft = it }
    }
    GlassSheetHost(glassDraft, target != null, closePicker, target?.let { stringResource(it.label) }.orEmpty(), {
        if (target != null) SignColorPicker(target, colorHex, preview, editHex, closePicker) {
            if (picked != null) {
                change(target.applyTo(settings, picked))
                closePicker()
            }
        }
    }) {
        GlassScaffold(
            settings = glassDraft,
            toolbar = {
                val ink = LocalContentColor.current
                TopAppBar(
                    modifier = Modifier.testTag(SETTINGS_TOOLBAR_TAG),
                    title = { Text(stringResource(group.label), Modifier.semantics { heading() }) },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.appearance_back))
                        }
                    },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                        navigationIconContentColor = ink,
                        titleContentColor = ink,
                    ),
                )
            },
        ) { padding ->
            val layoutDirection = LocalLayoutDirection.current
            val scrollPadding = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(layoutDirection),
            )
            val toolbarHeight = with(LocalDensity.current) { scrollPadding.calculateTopPadding().toPx() }
            val platformScroll = LocalBringIntoViewSpec.current
            val scrollBelowToolbar = remember(toolbarHeight, platformScroll) {
                object : BringIntoViewSpec {
                    // The backdrop scrolls under the toolbar, but keyboard focus must clear it.
                    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                        platformScroll.calculateScrollDistance(offset - toolbarHeight, size, (containerSize - toolbarHeight).coerceAtLeast(0f))
                }
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides scrollBelowToolbar) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        // Keep the body behind the toolbar, but clip the scroll viewport above the keyboard.
                        Modifier.widthIn(max = 600.dp).fillMaxSize().padding(bottom = padding.calculateBottomPadding())
                            .consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState())
                            .padding(scrollPadding).padding(top = 4.dp, bottom = 24.dp),
                    ) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides platformScroll) {
                            when (group) {
                                SettingsGroup.SIGN -> SignAppearanceControls(settings, preview, change) {
                                    editHex(formatSignColorHex(it.readFrom(settings)))
                                    colorTarget = it
                                }
                                SettingsGroup.APP -> AppAppearanceControls(
                                    settings, glassDraft, change,
                                    onTune = { glassDraft = it },
                                    onTuneFinished = { change(glassDraft) },
                                )
                                SettingsGroup.PRESENTATION -> PresentationControls(settings, change)
                                SettingsGroup.DATA -> dataControls()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppAppearanceControls(
    settings: SignPreferences,
    glassDraft: SignPreferences,
    onChange: (SignPreferences) -> Unit,
    onTune: (SignPreferences) -> Unit,
    onTuneFinished: () -> Unit,
) {
    SettingsSectionHeader(R.string.appearance_app_theme, PageTop)
    GroupCard(Modifier.selectableGroup()) {
        for (palette in Palette.entries) {
            SettingsRadioRow(stringResource(palette.label), palette == settings.palette, { onChange(settings.selectPalette(palette)) }) {
                PalettePreview(settings.selectPalette(palette))
            }
        }
    }
    GroupCard(Modifier.padding(top = GroupGap)) {
        SettingsSwitchRow(R.string.appearance_pure_black, settings.pureBlack) { onChange(settings.copy(pureBlack = it)) }
        val wallpaperAvailable = Build.VERSION.SDK_INT >= 31
        SettingsSwitchRow(
            R.string.appearance_wallpaper,
            settings.wallpaperAccent,
            supporting = if (!wallpaperAvailable) stringResource(R.string.appearance_wallpaper_unavailable) else null,
            enabled = wallpaperAvailable,
        ) { onChange(settings.copy(wallpaperAccent = it)) }
    }

    SettingsSectionHeader(R.string.platform_icon_heading)
    LauncherIconChoices()

    var advanced by rememberSaveable { mutableStateOf(false) }
    val expansion = stringResource(if (advanced) R.string.appearance_expanded else R.string.appearance_collapsed)
    GroupCard(Modifier.padding(top = GroupGap)) {
        SettingsListItem(
            stringResource(R.string.appearance_advanced),
            Modifier.clickable(role = Role.Button) { advanced = !advanced }.semantics { stateDescription = expansion },
            supporting = stringResource(R.string.appearance_advanced_detail),
            trailing = { Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null) },
        )
    }
    if (advanced) GlassControls(glassDraft, onChange, onTune, onTuneFinished)

    SettingsResetRow(R.string.appearance_reset_app) {
        val reset = settings.resetAppAppearance()
        onTune(reset)
        onChange(reset)
    }
}

@Composable
private fun PalettePreview(selected: SignPreferences) {
    val colors = appearanceColors(selected)
    Box(
        Modifier.size(40.dp).background(colors.background, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(16.dp).background(colors.primary, CircleShape)) }
}

@Composable
private fun GlassControls(
    settings: SignPreferences,
    onChange: (SignPreferences) -> Unit,
    onTune: (SignPreferences) -> Unit,
    onTuneFinished: () -> Unit,
) {
    val enabled = settings.glass != Glass.OFF
    val fallback = glassFallbackReason(settings)
    SettingsSectionHeader(R.string.appearance_glass)
    GroupCard(Modifier.selectableGroup()) {
        for (glass in Glass.entries) {
            SettingsRadioRow(stringResource(glass.label), glass == settings.glass, { onChange(settings.copy(glass = glass)) })
        }
    }
    GroupNote(fallback ?: stringResource(if (enabled) R.string.appearance_glass_preview else R.string.appearance_glass_opaque))
    GroupCard(Modifier.padding(top = GroupGap)) {
        Column(Modifier.padding(horizontal = Gutter, vertical = 12.dp)) {
            LabeledSlider(R.string.appearance_glass_blur, R.string.appearance_value_dp, settings.blurDp, 40, enabled,
                onTuneFinished) { onTune(settings.copy(blurDp = it)) }
            LabeledSlider(R.string.appearance_glass_tint, R.string.appearance_value_percent, settings.tintPercent, 100, enabled,
                onTuneFinished) { onTune(settings.copy(tintPercent = it)) }
            LabeledSlider(R.string.appearance_glass_rim, R.string.appearance_value_percent, settings.rimPercent, 100, enabled,
                onTuneFinished) { onTune(settings.copy(rimPercent = it)) }
            LabeledSlider(
                R.string.appearance_glass_refraction, R.string.appearance_value_percent, settings.refractionPercent, 100,
                settings.glass == Glass.REFRACTIVE, onTuneFinished,
            ) { onTune(settings.copy(refractionPercent = it)) }
            if (settings.glass == Glass.FROSTED) {
                Text(
                    stringResource(R.string.appearance_glass_refraction_unavailable),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        SettingsActionRow(
            Icons.Rounded.RestartAlt,
            stringResource(R.string.appearance_glass_reset),
            enabled = settings != settings.resetGlassTuning(),
        ) {
            val reset = settings.resetGlassTuning()
            onTune(reset)
            onChange(reset)
        }
    }
}

/** A presentation change that may turn flashing on, held while the notice is open. */
private enum class FlashChange {
    ATTENTION, SHAKE, RESET;

    fun applyTo(settings: SignPreferences) = when (this) {
        ATTENTION -> settings.copy(attentionFlash = true)
        SHAKE -> settings.copy(shakeToFlash = true)
        RESET -> settings.resetPresentation()
    }
}

@Composable
private fun PresentationControls(settings: SignPreferences, onChange: (SignPreferences) -> Unit) {
    var notice by rememberSaveable { mutableStateOf<FlashChange?>(null) }
    fun request(change: FlashChange) {
        val next = change.applyTo(settings)
        if (settings.needsFlashNotice(next)) notice = change else onChange(next)
    }

    GroupCard(Modifier.padding(top = 8.dp)) {
        SettingsSwitchRow(
            R.string.appearance_max_brightness, settings.maxBrightness,
            supporting = stringResource(R.string.appearance_max_brightness_detail),
        ) { onChange(settings.copy(maxBrightness = it)) }
        SettingsSwitchRow(
            R.string.appearance_haptics, settings.haptics,
            supporting = stringResource(R.string.appearance_haptics_detail),
        ) { onChange(settings.copy(haptics = it)) }
    }
    SettingsSectionHeader(R.string.appearance_flash_heading)
    GroupCard {
        SettingsSwitchRow(
            R.string.appearance_attention_flash, settings.attentionFlash,
            supporting = stringResource(R.string.appearance_attention_flash_detail),
        ) { if (it) request(FlashChange.ATTENTION) else onChange(settings.copy(attentionFlash = false)) }
        // Shaking triggers the attention flash, so it cannot work while that is off.
        SettingsSwitchRow(
            R.string.appearance_shake_flash, settings.shakeToFlash && settings.attentionFlash,
            supporting = stringResource(
                if (settings.attentionFlash) R.string.appearance_shake_flash_detail else R.string.appearance_shake_flash_needs_flash,
            ),
            enabled = settings.attentionFlash,
        ) { if (it) request(FlashChange.SHAKE) else onChange(settings.copy(shakeToFlash = false)) }
    }
    GroupNote(stringResource(R.string.appearance_flash_note))
    SettingsResetRow(R.string.appearance_reset_presentation) { request(FlashChange.RESET) }

    val pending = notice
    if (pending != null) AlertDialog(
        onDismissRequest = { notice = null },
        title = { Text(stringResource(R.string.appearance_flash_notice_title)) },
        text = {
            // Short landscape windows at large font scales must still reach the whole warning.
            Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.appearance_flash_notice)) }
        },
        dismissButton = { TextButton(onClick = { notice = null }) { Text(stringResource(R.string.appearance_cancel)) } },
        confirmButton = {
            Button(onClick = {
                notice = null
                onChange(pending.applyTo(settings).copy(flashNoticeSeen = true))
            }) { Text(stringResource(R.string.appearance_flash_notice_confirm)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LabeledSlider(
    @StringRes name: Int,
    @StringRes unit: Int,
    value: Int,
    max: Int,
    enabled: Boolean,
    onFinish: () -> Unit,
    /** Colors along the track from 0 to [max]; the plain track is used when null. */
    gradient: List<Color>? = null,
    onValueChange: (Int) -> Unit,
) {
    val label = stringResource(name)
    val valueLabel = stringResource(unit, value)
    val colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant)
    val interactions = remember { MutableInteractionSource() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column {
        Text(
            stringResource(R.string.appearance_labeled_value, label, valueLabel),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { hideFromAccessibility() },
        )
        val state = remember(max) { SliderState(value.toFloat(), trackRange = 0f..max.toFloat()) }
        state.value = value.toFloat()
        Slider(
            state = state,
            onValueChange = { onValueChange(it.roundToInt().coerceIn(0, max)) },
            onValueChangeFinished = onFinish,
            enabled = enabled,
            colors = colors,
            interactionSource = interactions,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                contentDescription = label
                stateDescription = valueLabel
            },
            track = {
                if (gradient == null) {
                    SliderDefaults.Track(state, colors = colors, enabled = enabled)
                } else {
                    Canvas(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).border(1.dp, outline, CircleShape)) {
                        // The slider runs from the end edge in RTL, so the colors must too.
                        val stops = if (rtl) gradient.reversed() else gradient
                        val step = size.width / (stops.size - 1)
                        // Two-stop segments: a single many-stop gradient crashes the emulator's SwiftShader renderer.
                        for (i in 0 until stops.size - 1) {
                            val start = i * step
                            drawRect(
                                Brush.horizontalGradient(listOf(stops[i], stops[i + 1]), start, start + step),
                                Offset(start, 0f), Size(step + 1f, size.height),
                            )
                        }
                    }
                }
            },
        )
    }
}

/** Space between two groups that share a section label. */
internal val GroupGap = 12.dp

@Composable
internal fun SettingsSectionHeader(@StringRes title: Int, top: Dp = 24.dp) = SectionLabel(stringResource(title), top = top)

/** What [SettingsSectionHeader] takes as its top when it opens a page. */
internal val PageTop = 8.dp

/** The reset of a settings page, set apart at its end. */
@Composable
internal fun SettingsResetRow(@StringRes label: Int, onClick: () -> Unit) {
    GroupCard(Modifier.padding(top = 24.dp, bottom = 8.dp)) {
        SettingsActionRow(Icons.Rounded.RestartAlt, stringResource(label), onClick = onClick)
    }
}

/** A transparent list row for a [GroupCard]; a disabled row keeps its supporting text readable. */
@Composable
internal fun SettingsListItem(
    headline: String,
    modifier: Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    fontFamily: FontFamily? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supportingLines: Int = Int.MAX_VALUE,
) {
    val headlineColor = MaterialTheme.colorScheme.onSurface
    val iconColor = MaterialTheme.colorScheme.onSurfaceVariant
    ListItem(
        // A sign font is listed in its own face and weight.
        headlineContent = { Text(headline, fontFamily = fontFamily, fontWeight = FontWeight.SemiBold.takeIf { fontFamily == null }) },
        modifier = modifier,
        supportingContent = supporting?.let { { Text(it, maxLines = supportingLines, overflow = TextOverflow.Ellipsis) } },
        leadingContent = leading,
        trailingContent = trailing,
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            headlineColor = if (enabled) headlineColor else headlineColor.copy(alpha = 0.38f),
            leadingIconColor = if (enabled) iconColor else iconColor.copy(alpha = 0.38f),
            trailingIconColor = if (enabled) iconColor else iconColor.copy(alpha = 0.38f),
        ),
    )
}

@Composable
internal fun SettingsSwitchRow(
    @StringRes name: Int,
    checked: Boolean,
    supporting: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsListItem(
        stringResource(name),
        Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        supporting, enabled,
        trailing = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    )
}

/** Place inside a [selectableGroup]. */
@Composable
internal fun SettingsRadioRow(
    headline: String,
    selected: Boolean,
    onSelect: () -> Unit,
    enabled: Boolean = true,
    fontFamily: FontFamily? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    SettingsListItem(
        headline,
        Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        enabled = enabled, fontFamily = fontFamily, leading = leading,
        trailing = { RadioButton(selected = selected, onClick = null, enabled = enabled) },
    )
}

@Composable
internal fun SettingsActionRow(
    icon: ImageVector,
    headline: String,
    supporting: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    SettingsListItem(
        headline,
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        supporting, enabled,
        // The width of a color dot or an icon preview, so the text of every row in a group starts at one line.
        leading = { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null) } },
    )
}

internal val Palette.label: Int
    get() = when (this) {
        Palette.MIST -> R.string.appearance_mist
        Palette.MATERIAL -> R.string.appearance_material
        Palette.AMOLED -> R.string.appearance_amoled
        Palette.DRACULA -> R.string.appearance_dracula
        Palette.NORD -> R.string.appearance_nord
        Palette.AYU -> R.string.appearance_ayu
    }

internal val Glass.label: Int
    get() = when (this) {
        Glass.OFF -> R.string.appearance_glass_off
        Glass.FROSTED -> R.string.appearance_glass_frosted
        Glass.REFRACTIVE -> R.string.appearance_glass_refractive
    }
