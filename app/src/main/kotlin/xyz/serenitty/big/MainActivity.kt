package xyz.serenitty.big

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import xyz.serenitty.big.appearance.BigSignTheme
import xyz.serenitty.big.appearance.SettingsRoute
import xyz.serenitty.big.appearance.isDarkAppearance
import xyz.serenitty.big.chat.ChatRoute
import xyz.serenitty.big.contract.SettingsGroup
import xyz.serenitty.big.glass.GlassSheetHost
import xyz.serenitty.big.library.HistorySheet
import xyz.serenitty.big.library.LibraryEditorState
import xyz.serenitty.big.library.LibraryScreen
import xyz.serenitty.big.platform.*
import xyz.serenitty.big.security.deliverChatConfirmation
import xyz.serenitty.big.shell.*
import xyz.serenitty.big.sign.SignScreen
import xyz.serenitty.big.state.SignViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// The scrims enableEdgeToEdge uses by default behind the navigation buttons of Android 8 and 9.
private val LIGHT_BAR_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val DARK_BAR_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)

class MainActivity : FragmentActivity() {
    private val sign: SignViewModel by viewModels()
    private val nav: SignNavigation by viewModels()
    private var routes: NavHostController? = null
    private val app get() = application as SignApplication
    private val chatVault get() = app.chatVault

    override fun onStop() {
        if (!isChangingConfigurations) {
            val route = routes?.currentDestination?.route ?: SIGN_ROUTE
            if (route == SIGN_ROUTE) sign.finishEditing()
            // Commit the pending draft now rather than at its batch deadline, even if this activity is destroyed.
            val sign = sign
            (application as SignApplication).scope.launch {
                try { sign.flushDraft() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w("SignDraft", "Could not save the draft", e) }
            }
        }
        super.onStop()
    }

    override fun onStart() {
        // Before the app counts as started again: the expiry timer stops while the device sleeps, so an unsaved chat past
        // its deadline goes here, before it renders or its prompt delivers a result.
        app.backgroundSince.value?.let { since ->
            val chat = nav.chatWindow.unsavedChat
            if (chat != null && unsavedChatExpired(since, SystemClock.elapsedRealtime(), chat.continuing.value)) dropUnsavedChat()
        }
        super.onStart()
    }

    // The API 26-29 credential screen of a chat runs under security's own request codes; see deliverChatConfirmation.
    @Deprecated("Overrides the deprecated result callback that the credential screen's own request codes need")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!deliverChatConfirmation(this, requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        nav.chatWindow.detach(this)
        super.onDestroy()
    }

    /**
     * Drops the unsaved chat, if there still is one. It is hidden at once, even in a recreated activity that has not
     * composed its navigation yet; the route itself is popped as soon as the navigation exists.
     */
    private fun dropUnsavedChat() {
        if (nav.chatWindow.unsavedChat == null) return
        nav.chatWindow.unsavedChat = null
        nav.chatDiscarded = true
        routes?.popBackStack(CHAT_NEW_ROUTE, inclusive = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        nav.deliver(parseEntry(intent))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        nav.chatWindow.attach(this)
        val library = ViewModelProvider(this)[LibraryEditorState::class.java]
        // A local, because the shell outlives this activity and keeps the first lambda it is given.
        val store = sign
        // Library removals still waiting for Undo finish before a shared or pinned sign is shown, so they cannot delete it.
        nav.attach(store.ui, store, restored = savedInstanceState != null, beforeDisplay = { library.flushRemovals(store) })
        if (savedInstanceState == null) nav.deliver(parseEntry(intent))
        // When the whole app leaves the foreground, drop the unsaved chat, unless its one continuing operation still runs.
        lifecycleScope.launch {
            app.backgroundSince.collectLatest { since ->
                if (since == null) return@collectLatest
                val chat = nav.chatWindow.unsavedChat ?: return@collectLatest
                awaitUnsavedChatExpiry(since, SystemClock::elapsedRealtime, chat.continuing)
                dropUnsavedChat()
            }
        }
        publishAppShortcuts(this)
        setContent {
            val state by sign.ui.collectAsStateWithLifecycle()
            val prefs = nav.pendingPreferences ?: state.settings
            val routes = rememberNavController()
            SideEffect { this@MainActivity.routes = routes }
            // Ignore callbacks from a destination that is leaving, or after the sign has been requested.
            fun NavBackStackEntry.isCurrent() = routes.currentBackStackEntry === this && !nav.signRequested
            fun NavBackStackEntry.ifCurrent(action: () -> Unit) {
                if (isCurrent()) action()
            }
            fun startChat() {
                nav.chatDiscarded = false
                routes.navigate(CHAT_NEW_ROUTE)
            }
            @Composable
            fun ChatDestination(entry: NavBackStackEntry, id: Long?, importFrom: Uri? = null, onSaved: (Long) -> Unit) {
                val window = remember(entry) { nav.chatWindow.windowOf(entry, secure = id != null || importFrom != null) }
                remember(window) { nav.chatWindow.show(window) }
                if (entry.destination.route == CHAT_NEW_ROUTE && id == null) remember(window) { window.also { nav.chatWindow.unsavedChat = it } }
                ChatRoute(
                    id, chatVault, window, { passphrase -> app.newChatAuthenticator(this@MainActivity, passphrase) }, prefs, onSaved,
                    onChangePreferences = { nav.changePreferences(sign, it) },
                    // Pinned replies appear in History and in backups that include messages.
                    onPin = sign::pin,
                    onBack = { entry.ifCurrent { routes.popBackStack() } },
                    importFrom = importFrom,
                )
            }
            fun systemAllowsMotion() = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
            var motion by remember { mutableStateOf(systemAllowsMotion()) }
            LifecycleResumeEffect(Unit) {
                motion = systemAllowsMotion()
                onPauseOrDispose {}
            }
            // The system styles its bars for its own light or dark mode, which a dark palette can contradict.
            val darkApp = isDarkAppearance(prefs.palette, prefs.pureBlack, isSystemInDarkTheme())
            // A disposable effect runs before those of the screens below, so a full-screen sign saves and restores the icons.
            DisposableEffect(darkApp) {
                enableEdgeToEdge(
                    SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { darkApp },
                    SystemBarStyle.auto(LIGHT_BAR_SCRIM, DARK_BAR_SCRIM) { darkApp },
                )
                onDispose {}
            }
            BigSignTheme(prefs) {
                Surface(Modifier.fillMaxSize()) {
                    Column {
                        val banner = state.error || nav.failed || nav.invalidShare
                        if (banner) {
                            val colors = MaterialTheme.colorScheme
                            Surface(
                                Modifier.fillMaxWidth()
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                    .padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                shape = MaterialTheme.shapes.large,
                                color = colors.errorContainer,
                                contentColor = colors.onErrorContainer,
                            ) {
                                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val message = when {
                                        state.error && !state.ready -> R.string.load_error
                                        state.error -> R.string.save_error
                                        nav.invalidShare -> R.string.platform_entry_invalid
                                        else -> R.string.action_failed
                                    }
                                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, Modifier.padding(end = 12.dp))
                                    Text(stringResource(message), Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                                    TextButton(
                                        onClick = { nav.dismissError(); if (state.error) sign.retry() },
                                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                                    ) { Text(stringResource(if (state.error) R.string.retry else R.string.dismiss)) }
                                }
                            }
                        }
                        if (!state.ready) {
                            if (!state.error) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                val loading = stringResource(R.string.loading_sign)
                                CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
                            }
                        } else {
                            // The banner already cleared the status bar; the screens below must not leave room for it again.
                            val top = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
                            NavHost(
                                routes, SIGN_ROUTE, Modifier.fillMaxSize().then(if (banner) Modifier.consumeWindowInsets(top) else Modifier),
                                enterTransition = { routeEnter(motion, SlideDirection.Start) },
                                exitTransition = { routeExit(motion, SlideDirection.Start) },
                                popEnterTransition = { routeEnter(motion, SlideDirection.End) },
                                popExitTransition = { routeExit(motion, SlideDirection.End) },
                            ) {
                                composable(SIGN_ROUTE) { entry ->
                                    GlassSheetHost(prefs, nav.historyOpen, { nav.historyOpen = false }, stringResource(R.string.history_title), {
                                        HistorySheet(
                                            state.recents, state.favorites,
                                            onShowRecent = { id -> nav.fromHistory { nav.supersedePendingInput(); sign.selectRecent(id) } },
                                            onShowFavorite = { id -> nav.fromHistory { nav.quickReply(sign, id, show = true, sign::edit) } },
                                            onBrowseLibrary = { nav.fromHistory { entry.ifCurrent { nav.supersedeFavorite(); routes.navigate(LIBRARY_ROUTE) } } },
                                            onStartChat = { nav.fromHistory { entry.ifCurrent { nav.supersedeFavorite(); startChat() } } },
                                        )
                                    }) {
                                        key(nav.generation) {
                                            SignScreen(
                                                text = state.text, recents = state.recents,
                                                onEdit = { nav.supersedePendingInput(); sign.edit(it) },
                                                onShow = { nav.supersedePendingInput(); sign.show() },
                                                onSelectRecent = { nav.supersedePendingInput(); sign.selectRecent(it) }, allowSubmit = !state.error,
                                                onFinishEditing = sign::finishEditing, selectingRecent = state.selectingRecent,
                                                settings = prefs,
                                                onOpenSettings = { entry.ifCurrent { nav.supersedeFavorite(); routes.navigate(SETTINGS_ROUTE) } },
                                                onOpenHistory = nav::openHistory,
                                                deck = nav.deck, onDeckClosed = { nav.openSign(false) }, initialDisplay = nav.initialDisplay,
                                                quickReplies = state.favorites,
                                                onQuickReply = { id, show -> nav.quickReply(sign, id, show, sign::edit) },
                                                onChangePreferences = { nav.changePreferences(sign, it) },
                                                onExitDisplay = nav::supersedePendingInput,
                                            )
                                        }
                                    }
                                }
                                composable(LIBRARY_ROUTE) { entry ->
                                    val chats by chatVault.summaries.collectAsStateWithLifecycle(emptyList())
                                    // Any file type: the vault recognizes a chat file by its own header.
                                    val importChat = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
                                        if (source != null) entry.ifCurrent { routes.navigate(chatImportRoute(source)) }
                                    }
                                    LibraryScreen(
                                        state.recents, state.favorites, state.decks, prefs, state.text, sign,
                                        onSelectRecent = { entry.ifCurrent { nav.supersedePendingInput(); sign.selectRecent(it); nav.openSign(false) } },
                                        onShowFavorite = { text -> entry.ifCurrent { nav.showText(sign, text) } },
                                        onPlay = { entry.ifCurrent { nav.supersedePendingInput(); nav.openSign(true, it) } },
                                        onBack = { entry.ifCurrent { nav.openSign(false) } },
                                        onCleared = { entry.ifCurrent { nav.openSign(false) } },
                                        chats = chats,
                                        onOpenChat = { id -> entry.ifCurrent { routes.navigate(savedChatRoute(id)) } },
                                        onStartChat = { entry.ifCurrent { startChat() } },
                                        onImportChat = { entry.ifCurrent { importChat.launch(arrayOf("*/*")) } },
                                        onEdit = { text -> entry.ifCurrent { nav.supersedePendingInput(); sign.edit(text); nav.openSign(false) } },
                                        // A share that arrived but has not committed, or a stopped screen, also retires pending actions.
                                        isCurrent = {
                                            entry.isCurrent() && !nav.shareIncoming &&
                                                entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                        },
                                    )
                                }
                                composable(CHAT_NEW_ROUTE) { entry ->
                                    // Saving promotes the entry to the saved chat while its view model stays. Only the ID is
                                    // kept in saved state; after process death the restore rule returns to the editor, and an
                                    // entry restored with an ID opens locked.
                                    val handle = entry.savedStateHandle
                                    val savedId by handle.getStateFlow<Long?>(SAVED_CHAT_ID, null).collectAsStateWithLifecycle()
                                    if (!nav.chatDiscarded) {
                                        ChatDestination(entry, savedId) {
                                            handle[SAVED_CHAT_ID] = it
                                            nav.chatWindow.unsavedChat = null
                                        }
                                    }
                                }
                                composable(CHAT_SAVED_ROUTE, listOf(navArgument(CHAT_ID_ARGUMENT) { type = NavType.LongType })) { entry ->
                                    ChatDestination(entry, entry.arguments!!.getLong(CHAT_ID_ARGUMENT)) {}
                                }
                                composable(CHAT_IMPORT_ROUTE, listOf(navArgument(CHAT_IMPORT_ARGUMENT) { type = NavType.StringType })) { entry ->
                                    ChatDestination(entry, null, entry.arguments!!.getString(CHAT_IMPORT_ARGUMENT)!!.toUri()) {}
                                }
                                for (route in listOf(SETTINGS_ROUTE, SETTINGS_GROUP_ROUTE)) composable(route) { entry ->
                                    SettingsRoute(
                                        group = entry.arguments?.getString(SETTINGS_GROUP_ARGUMENT)?.let(SettingsGroup::valueOf),
                                        settings = prefs, revision = state.revision, actions = sign,
                                        onChange = { nav.changePreferences(sign, it) },
                                        onOpenGroup = { group -> entry.ifCurrent { routes.navigate(settingsGroupRoute(group)) } },
                                        onBack = { entry.ifCurrent { routes.popBackStack() } },
                                        onRestored = { nav.openSign(false) },
                                    )
                                }
                            }
                            if (nav.signRequested) LaunchedEffect(nav.generation) {
                                routes.popBackStack(SIGN_ROUTE, inclusive = false)
                                nav.consumeSignRequest()
                            }
                            // An unsaved chat dropped before this navigation existed, as in an activity recreated in the background.
                            if (nav.chatDiscarded) LaunchedEffect(routes) { routes.popBackStack(CHAT_NEW_ROUTE, inclusive = true) }
                            if (nav.newChatRequested) LaunchedEffect(Unit) {
                                routes.popBackStack(SIGN_ROUTE, inclusive = false)
                                startChat()
                                nav.consumeNewChatRequest()
                            }
                        }
                    }
                }
            }
        }
    }
}
