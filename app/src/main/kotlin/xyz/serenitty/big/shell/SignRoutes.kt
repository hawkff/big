package xyz.serenitty.big.shell

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.navigation.NavBackStackEntry
import xyz.serenitty.big.contract.SettingsGroup

internal const val SIGN_ROUTE = "sign"
internal const val LIBRARY_ROUTE = "library"
internal const val SETTINGS_ROUTE = "settings"
internal const val SETTINGS_GROUP_ARGUMENT = "group"
internal const val SETTINGS_GROUP_ROUTE = "settings/{$SETTINGS_GROUP_ARGUMENT}"

internal fun settingsGroupRoute(group: SettingsGroup) = "settings/${group.name}"

/** An unsaved chat, kept only by its route's view model, until saving stores [SAVED_CHAT_ID] in the entry. */
internal const val CHAT_NEW_ROUTE = "chat/new"
internal const val SAVED_CHAT_ID = "savedChatId"
internal const val CHAT_ID_ARGUMENT = "id"
/** A saved chat, which opens locked. */
internal const val CHAT_SAVED_ROUTE = "chat/{$CHAT_ID_ARGUMENT}"

internal fun savedChatRoute(id: Long) = "chat/$id"

internal const val CHAT_IMPORT_ARGUMENT = "source"
/** Imports a picked portable chat file, then shows the new chat locked. */
internal const val CHAT_IMPORT_ROUTE = "chat-import/{$CHAT_IMPORT_ARGUMENT}"

internal fun chatImportRoute(source: Uri) = "chat-import/${Uri.encode(source.toString())}"

private const val ROUTE_MILLIS = 180

/** Forward routes enter from the end side; [SlideDirection.Start] and End follow the layout direction. */
internal fun AnimatedContentTransitionScope<NavBackStackEntry>.routeEnter(motion: Boolean, towards: SlideDirection) =
    if (!motion) EnterTransition.None
    else fadeIn(tween(ROUTE_MILLIS)) + slideIntoContainer(towards, tween(ROUTE_MILLIS)) { it / 12 }

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.routeExit(motion: Boolean, towards: SlideDirection) =
    if (!motion) ExitTransition.None
    else fadeOut(tween(ROUTE_MILLIS)) + slideOutOfContainer(towards, tween(ROUTE_MILLIS)) { it / 12 }
