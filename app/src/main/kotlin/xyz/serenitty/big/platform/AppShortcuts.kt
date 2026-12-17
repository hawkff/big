package xyz.serenitty.big.platform

import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.util.Log
import xyz.serenitty.big.R

private val publisher = java.util.concurrent.Executors.newSingleThreadExecutor()

fun publishAppShortcuts(context: Context) {
    val app = context.applicationContext
    publisher.execute { updateAppShortcuts(app) }
}

private fun updateAppShortcuts(context: Context) {
    try {
        val activity = activeLauncherIcon(context)?.component(context) ?: return
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        fun shortcut(id: String, label: Int, action: String) = ShortcutInfo.Builder(context, id)
            .setShortLabel(context.getString(label))
            .setActivity(activity)
            .setIntent(editorIntent(context, action))
            .build()

        // Fixed labels and actions only: no sign or chat text ever goes into a shortcut.
        val shortcuts = listOf(
            shortcut("open_app", R.string.platform_shortcut_open, ACTION_OPEN_APP),
            shortcut("show_message", R.string.platform_shortcut_show, ACTION_SHOW_MESSAGE),
            shortcut("new_chat", R.string.platform_shortcut_new_chat, ACTION_NEW_CHAT),
        )
        val existing = manager.dynamicShortcuts.filter { it.activity == activity }.map { it.id }.toSet()
        if (shortcuts.all { it.id in existing }) return
        val published = manager.addDynamicShortcuts(shortcuts)
        if (!published) Log.w("AppShortcuts", "Launcher shortcut publication was rate limited")
    } catch (failure: RuntimeException) {
        Log.w("AppShortcuts", "Could not publish launcher shortcuts", failure)
    }
}
