package xyz.serenitty.big.appearance

import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.Palette
import xyz.serenitty.big.contract.SignPreferences

internal enum class SignFontFace(val id: String, @StringRes val label: Int) {
    MEDIUM("sans-serif-medium", R.string.appearance_font_medium),
    SANS("sans-serif", R.string.appearance_font_sans),
    CONDENSED("sans-serif-condensed", R.string.appearance_font_condensed),
    SERIF("serif", R.string.appearance_font_serif),
    MONOSPACE("monospace", R.string.appearance_font_monospace),
}

internal fun signFontFace(font: String): SignFontFace =
    SignFontFace.entries.firstOrNull { it.id == font } ?: SignFontFace.MEDIUM

fun resolveSignTypeface(font: String): Typeface = Typeface.create(signFontFace(font).id, Typeface.NORMAL)

fun View.performSignHapticFeedback(enabled: Boolean) {
    if (enabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

private val signColorHex = Regex("#?[0-9A-Fa-f]{6}")

internal fun parseSignColorHex(text: String): Int? = if (signColorHex.matches(text)) {
    text.removePrefix("#").toInt(16) or (0xFF shl 24)
} else null

internal fun formatSignColorHex(color: Int): String =
    "#" + (color and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')

// Choosing the current palette again keeps the user's switches instead of reapplying a preset.
internal fun SignPreferences.selectPalette(palette: Palette): SignPreferences = when (palette) {
    this.palette -> this
    Palette.AMOLED -> copy(palette = palette, pureBlack = true, wallpaperAccent = false)
    // Material You means the wallpaper's colors wherever the phone offers them.
    Palette.MATERIAL -> copy(palette = palette, wallpaperAccent = true)
    else -> copy(palette = palette)
}

internal fun SignPreferences.resetGlassTuning(): SignPreferences {
    val defaults = SignPreferences()
    return copy(
        blurDp = defaults.blurDp,
        tintPercent = defaults.tintPercent,
        rimPercent = defaults.rimPercent,
        refractionPercent = defaults.refractionPercent,
    )
}

internal fun SignPreferences.resetSignAppearance(): SignPreferences {
    val defaults = SignPreferences()
    return copy(font = defaults.font, ink = defaults.ink, paper = defaults.paper, lettering = defaults.lettering)
}

internal fun SignPreferences.resetAppAppearance(): SignPreferences {
    val defaults = SignPreferences()
    return copy(
        palette = defaults.palette,
        pureBlack = defaults.pureBlack,
        wallpaperAccent = defaults.wallpaperAccent,
        glass = defaults.glass,
    ).resetGlassTuning()
}

/** Keeps [SignPreferences.flashNoticeSeen]: resetting must not show the photosensitivity notice again. */
internal fun SignPreferences.resetPresentation(): SignPreferences {
    val defaults = SignPreferences()
    return copy(
        maxBrightness = defaults.maxBrightness,
        attentionFlash = defaults.attentionFlash,
        shakeToFlash = defaults.shakeToFlash,
        haptics = defaults.haptics,
    )
}

/** True when [next] turns a flash trigger on that the photosensitivity notice has not yet covered. */
internal fun SignPreferences.needsFlashNotice(next: SignPreferences): Boolean =
    !flashNoticeSeen && ((!attentionFlash && next.attentionFlash) || (!shakeToFlash && next.shakeToFlash))

/** Hue in degrees [0, 360), saturation and brightness in [0, 1]. */
internal fun signColorHsv(argb: Int): FloatArray {
    val red = (argb shr 16 and 0xFF) / 255f
    val green = (argb shr 8 and 0xFF) / 255f
    val blue = (argb and 0xFF) / 255f
    val max = maxOf(red, green, blue)
    val delta = max - minOf(red, green, blue)
    val hue = when {
        delta == 0f -> 0f
        max == red -> 60f * ((green - blue) / delta).mod(6f)
        max == green -> 60f * ((blue - red) / delta + 2f)
        else -> 60f * ((red - green) / delta + 4f)
    }
    return floatArrayOf(hue.coerceIn(0f, 360f), if (max == 0f) 0f else delta / max, max)
}

internal fun signColorFromHsv(hsv: FloatArray): Int = Color.hsv(hsv[0], hsv[1], hsv[2]).toArgb()
