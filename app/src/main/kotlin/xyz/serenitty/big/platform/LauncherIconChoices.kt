package xyz.serenitty.big.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.GroupCard
import xyz.serenitty.big.appearance.GroupNote
import xyz.serenitty.big.appearance.SettingsRadioRow

internal enum class LauncherIcon(val alias: String, val label: Int, val icon: Int, val inverse: Boolean = false) {
    BIG("Big", R.string.platform_icon_big, R.mipmap.launcher),
    BIG_INVERSE("BigInverse", R.string.platform_icon_big, R.mipmap.platform_icon_big_inverse, true),
    LED("Led", R.string.platform_icon_led, R.mipmap.platform_icon_led),
    LED_INVERSE("LedInverse", R.string.platform_icon_led, R.mipmap.platform_icon_led_inverse, true),
    HIKARI("Hikari", R.string.platform_icon_hikari, R.mipmap.platform_icon_hikari),
    HIKARI_INVERSE("HikariInverse", R.string.platform_icon_hikari, R.mipmap.platform_icon_hikari_inverse, true),
    ASCII("Ascii", R.string.platform_icon_ascii, R.mipmap.platform_icon_ascii),
    ASCII_INVERSE("AsciiInverse", R.string.platform_icon_ascii, R.mipmap.platform_icon_ascii_inverse, true);

    fun component(context: Context) = ComponentName(context.packageName, "xyz.serenitty.big.platform.Launcher$alias")
}

internal fun activeLauncherIcon(context: Context): LauncherIcon? {
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
    val enabled = context.packageManager.queryIntentActivities(launcher, 0).singleOrNull()?.activityInfo ?: return null
    return LauncherIcon.entries.firstOrNull { it.component(context).className == enabled.name }
}

internal fun switchLauncherIcon(
    previous: LauncherIcon,
    requested: LauncherIcon,
    change: (enable: LauncherIcon, disable: LauncherIcon) -> Unit,
    active: () -> LauncherIcon?,
): Boolean {
    if (previous == requested) return true
    return try {
        change(requested, previous)
        check(active() == requested)
        true
    } catch (_: RuntimeException) {
        try {
            change(previous, requested)
        } catch (_: RuntimeException) {
            // A failing PackageManager may refuse rollback too. Keep whichever entry can still launch.
        }
        false
    }
}

private fun changeLauncherComponents(context: Context, enable: LauncherIcon, disable: LauncherIcon) {
    val manager = context.packageManager
    val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    val flags = PackageManager.DONT_KILL_APP
    if (Build.VERSION.SDK_INT >= 33) {
        manager.setComponentEnabledSettings(listOf(
            PackageManager.ComponentEnabledSetting(enable.component(context), on, flags),
            PackageManager.ComponentEnabledSetting(disable.component(context), off, flags),
        ))
    } else {
        // The legacy API is not atomic: enable first so there is never a moment without an entry.
        manager.setComponentEnabledSetting(enable.component(context), on, flags)
        manager.setComponentEnabledSetting(disable.component(context), off, flags)
    }
}

internal fun selectLauncherIcon(context: Context, requested: LauncherIcon): Boolean {
    val previous = activeLauncherIcon(context) ?: return false
    val changed = switchLauncherIcon(
        previous, requested,
        change = { enable, disable -> changeLauncherComponents(context, enable, disable) },
        active = { activeLauncherIcon(context) },
    )
    if (changed) publishAppShortcuts(context)
    return changed
}

/** A group of radio rows; place under a section header. */
@Composable
fun LauncherIconChoices() {
    val context = LocalContext.current
    var active by remember(context) { mutableStateOf(activeLauncherIcon(context)) }
    var failed by remember { mutableStateOf(false) }
    if (failed || active == null) GroupNote(
        stringResource(if (failed) R.string.platform_icon_error else R.string.platform_icon_unavailable),
        Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
    )
    GroupCard(Modifier.selectableGroup()) {
        for (choice in LauncherIcon.entries) {
            SettingsRadioRow(iconLabel(choice), choice == active, enabled = active != null, onSelect = {
                failed = !selectLauncherIcon(context, choice)
                active = activeLauncherIcon(context)
            }) {
                AndroidView(
                    factory = { ImageView(it).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
                    modifier = Modifier.size(40.dp),
                    update = { it.setImageResource(choice.icon) },
                )
            }
        }
    }
}

@Composable
private fun iconLabel(icon: LauncherIcon): String {
    val mark = stringResource(icon.label)
    return if (icon.inverse) stringResource(R.string.platform_icon_inverse, mark) else mark
}
