package xyz.serenitty.big.appearance

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignPreferences

@Composable
fun BigSignTheme(settings: SignPreferences, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = appearanceColors(settings), shapes = SignShapes, typography = SignTypography, content = content)
}

/** Text a person typed keeps the system face, which covers every script; the app's own words use Manrope. */
internal fun TextStyle.typed(): TextStyle = copy(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal)

// The file's default weight is 200, so every entry sets the axis.
@OptIn(ExperimentalTextApi::class)
private fun manrope(weight: Int) =
    Font(R.font.manrope, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

private val Manrope = FontFamily(manrope(500), manrope(600), manrope(700))

private val SignTypography = Typography().run {
    fun TextStyle.app(weight: Int) = copy(fontFamily = Manrope, fontWeight = FontWeight(weight), letterSpacing = 0.sp)
    copy(
        displayLarge = displayLarge.app(700), displayMedium = displayMedium.app(700), displaySmall = displaySmall.app(700),
        headlineLarge = headlineLarge.app(700), headlineMedium = headlineMedium.app(700), headlineSmall = headlineSmall.app(700),
        titleLarge = titleLarge.app(700), titleMedium = titleMedium.app(700), titleSmall = titleSmall.app(700),
        bodyLarge = bodyLarge.app(500), bodyMedium = bodyMedium.app(500), bodySmall = bodySmall.app(500),
        labelLarge = labelLarge.app(700), labelMedium = labelMedium.app(600), labelSmall = labelSmall.app(600),
    )
}

private val SignShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** The app colors [settings] produce on this device, including wallpaper accents where available. */
@Composable
internal fun appearanceColors(settings: SignPreferences): ColorScheme {
    val systemDark = isSystemInDarkTheme()
    val dark = isDarkAppearance(settings.palette, settings.pureBlack, systemDark)
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val wallpaper = remember(context, configuration, dark, settings.wallpaperAccent) {
        if (Build.VERSION.SDK_INT >= 31 && settings.wallpaperAccent) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else null
    }
    return remember(settings.palette, settings.pureBlack, settings.wallpaperAccent, systemDark, wallpaper) {
        resolveAppearanceColors(settings.palette, settings.pureBlack, settings.wallpaperAccent, systemDark, wallpaper)
    }
}

/** Mist and Material You follow the system; the other palettes are dark. */
internal fun isDarkAppearance(palette: Palette, pureBlack: Boolean, systemDark: Boolean): Boolean =
    pureBlack || systemDark || (palette != Palette.MIST && palette != Palette.MATERIAL)

internal fun resolveAppearanceColors(
    palette: Palette,
    pureBlack: Boolean,
    wallpaperAccent: Boolean,
    systemDark: Boolean,
    wallpaper: ColorScheme?,
): ColorScheme {
    val accentColors = wallpaper.takeIf { wallpaperAccent }
    val base = when (palette) {
        Palette.MIST -> if (isDarkAppearance(palette, pureBlack, systemDark)) mistDark else mistLight
        Palette.MATERIAL -> if (isDarkAppearance(palette, pureBlack, systemDark)) darkColorScheme() else lightColorScheme()
        Palette.AMOLED -> namedScheme(Color(0xFF151515), Color(0xFF252525), Color(0xFFE2E2E2))
        Palette.DRACULA -> namedScheme(Color(0xFF282A36), Color(0xFF343746), Color(0xFFBD93F9))
        Palette.NORD -> namedScheme(Color(0xFF2E3440), Color(0xFF3B4252), Color(0xFF88C0D0))
        Palette.AYU -> namedScheme(Color(0xFF0F1419), Color(0xFF1B252F), Color(0xFFE6B450))
    }
    val accented = when {
        accentColors == null -> base
        palette == Palette.MATERIAL && !pureBlack -> accentColors
        else -> base.withAccents(accentColors)
    }
    val outlined = accented.copy(outlineVariant = accented.outline)
    if (!pureBlack) return outlined
    // Black tint prevents Material tonal elevation from lifting black toolbar and sheet surfaces.
    return outlined.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceVariant = Color.Black,
        surfaceTint = Color.Black,
        surfaceDim = Color.Black,
        surfaceBright = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color.Black,
        surfaceContainer = Color.Black,
        surfaceContainerHigh = Color.Black,
        surfaceContainerHighest = Color.Black,
    )
}

// Cool slate with one periwinkle accent. Group cards sit on surfaceContainerLow, fields and chips on surfaceContainerHigh.
private val mistDark = darkColorScheme(
    primary = Color(0xFFB3BDF5),
    onPrimary = Color(0xFF182158),
    primaryContainer = Color(0xFF303A78),
    onPrimaryContainer = Color(0xFFDFE2FF),
    inversePrimary = Color(0xFF4855A8),
    secondary = Color(0xFFC0C6DC),
    onSecondary = Color(0xFF2A3042),
    secondaryContainer = Color(0xFF353B4E),
    onSecondaryContainer = Color(0xFFDCE2F9),
    tertiary = Color(0xFFA9CFD6),
    onTertiary = Color(0xFF10363C),
    tertiaryContainer = Color(0xFF294D53),
    onTertiaryContainer = Color(0xFFC5ECF2),
    background = Color(0xFF13151A),
    onBackground = Color(0xFFE8EBF2),
    surface = Color(0xFF13151A),
    onSurface = Color(0xFFE8EBF2),
    surfaceVariant = Color(0xFF30353E),
    onSurfaceVariant = Color(0xFFBCC2CE),
    surfaceTint = Color(0xFFB3BDF5),
    inverseSurface = Color(0xFFE8EBF2),
    inverseOnSurface = Color(0xFF2B2F37),
    outline = Color(0xFF8D94A2),
    surfaceDim = Color(0xFF0F1115),
    surfaceBright = Color(0xFF343944),
    surfaceContainerLowest = Color(0xFF0D0F12),
    surfaceContainerLow = Color(0xFF1B1E25),
    surfaceContainer = Color(0xFF20232B),
    surfaceContainerHigh = Color(0xFF272B33),
    surfaceContainerHighest = Color(0xFF30353E),
)

private val mistLight = lightColorScheme(
    primary = Color(0xFF4551A6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDFE2FF),
    onPrimaryContainer = Color(0xFF121B5C),
    inversePrimary = Color(0xFFB3BDF5),
    secondary = Color(0xFF565D74),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE2F4),
    onSecondaryContainer = Color(0xFF141A2C),
    tertiary = Color(0xFF2F6570),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC9EBF1),
    onTertiaryContainer = Color(0xFF06282E),
    background = Color(0xFFF1F3F7),
    onBackground = Color(0xFF171A20),
    surface = Color(0xFFF1F3F7),
    onSurface = Color(0xFF171A20),
    surfaceVariant = Color(0xFFDFE3E9),
    onSurfaceVariant = Color(0xFF434955),
    surfaceTint = Color(0xFF4551A6),
    inverseSurface = Color(0xFF2B2F37),
    inverseOnSurface = Color(0xFFEEF0F5),
    outline = Color(0xFF6A717E),
    surfaceDim = Color(0xFFD6DAE1),
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFFAFBFC),
    surfaceContainerHigh = Color(0xFFE7EAEF),
    surfaceContainerHighest = Color(0xFFDFE3E9),
)

private fun namedScheme(base: Color, panel: Color, accent: Color): ColorScheme {
    val foreground = Color(0xFFF4F4F5)
    val container = lerp(panel, accent, 0.18f)
    return darkColorScheme(
        primary = accent,
        onPrimary = base,
        primaryContainer = container,
        onPrimaryContainer = foreground,
        secondary = accent,
        onSecondary = base,
        secondaryContainer = container,
        onSecondaryContainer = foreground,
        tertiary = accent,
        onTertiary = base,
        tertiaryContainer = container,
        onTertiaryContainer = foreground,
        inversePrimary = base,
        background = base,
        onBackground = foreground,
        surface = base,
        onSurface = foreground,
        surfaceVariant = panel,
        onSurfaceVariant = Color(0xFFCBCCD2),
        surfaceTint = panel,
        outline = Color(0xFF9C9EA6),
        inverseSurface = foreground,
        inverseOnSurface = base,
        surfaceDim = base,
        surfaceBright = panel,
        surfaceContainerLowest = base,
        surfaceContainerLow = panel,
        surfaceContainer = panel,
        surfaceContainerHigh = panel,
        surfaceContainerHighest = panel,
    )
}

private fun ColorScheme.withAccents(wallpaper: ColorScheme): ColorScheme = copy(
    primary = wallpaper.primary,
    onPrimary = wallpaper.onPrimary,
    primaryContainer = wallpaper.primaryContainer,
    onPrimaryContainer = wallpaper.onPrimaryContainer,
    inversePrimary = wallpaper.inversePrimary,
    secondary = wallpaper.secondary,
    onSecondary = wallpaper.onSecondary,
    secondaryContainer = wallpaper.secondaryContainer,
    onSecondaryContainer = wallpaper.onSecondaryContainer,
    tertiary = wallpaper.tertiary,
    onTertiary = wallpaper.onTertiary,
    tertiaryContainer = wallpaper.tertiaryContainer,
    onTertiaryContainer = wallpaper.onTertiaryContainer,
)

internal fun contrastRatio(first: Color, second: Color): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
}
