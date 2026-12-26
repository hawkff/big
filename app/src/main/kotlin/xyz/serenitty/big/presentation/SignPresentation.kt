package xyz.serenitty.big.presentation

import android.content.Context
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.SheetHeading
import xyz.serenitty.big.appearance.SheetNote
import xyz.serenitty.big.appearance.SheetSeam
import xyz.serenitty.big.appearance.SheetSwitch
import xyz.serenitty.big.appearance.typed
import xyz.serenitty.big.contract.SignDeck
import xyz.serenitty.big.contract.SignPreferences
import xyz.serenitty.big.sign.FittedSign
import xyz.serenitty.big.state.RecentItem
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignPresentation(
    text: String,
    settings: SignPreferences,
    deck: SignDeck?,
    onExit: () -> Unit,
    modifier: Modifier,
    quickReplies: List<RecentItem> = emptyList(),
    onQuickReply: (Long) -> Unit = {},
    onChange: (SignPreferences) -> Unit = {},
    flash: AttentionFlash = remember { AttentionFlash() },
    /** Null where the text must not reach the speech engine, which is another app. */
    speech: SignSpeech? = rememberSignSpeech(),
) {
    val slideCount = deck?.slides?.size ?: 1
    val playback = rememberSaveable(saver = PresentationPlayback.saver(slideCount)) { PresentationPlayback(slideCount) }
    val motionAllowed = PresentationClock(playback)
    var mirrored by rememberSaveable { mutableStateOf(false) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var controlsOpen by remember { mutableStateOf(false) }
    var flashNoticeOpen by rememberSaveable { mutableStateOf(false) }
    var flashNoticeAccepted by rememberSaveable { mutableStateOf(false) }
    val colorsSafe = flashColorsSafe(settings.ink, settings.paper)
    val flashReady = settings.attentionFlash && colorsSafe && motionAllowed && !locked
    val requestFlash = {
        if (settings.flashNoticeSeen || flashNoticeAccepted) flash.request(SystemClock.uptimeMillis()) else flashNoticeOpen = true
    }

    if (settings.maxBrightness) MaxBrightness()
    FlashInput(flash, shake = flashReady && settings.shakeToFlash, onShake = requestFlash)
    DisposableEffect(flash) { onDispose { flash.cancel(SystemClock.uptimeMillis()) } }
    val flashActive = flash.pending || flash.running
    // Runs whenever the presentation is started, not only while its window has focus: after the controls sheet
    // closes, another window such as the system's full-screen hint can keep focus and used to drop the request.
    LaunchedEffect(flash, flashActive, flashReady) {
        if (!flashActive) return@LaunchedEffect
        if (!flashReady) {
            flash.cancel(SystemClock.uptimeMillis())
        } else {
            while (flash.pending || flash.running) withFrameMillis { flash.update(SystemClock.uptimeMillis()) }
        }
    }

    val pager = if (deck == null) null else rememberPagerState(initialPage = playback.slide) { slideCount }
    val inversion = remember(settings.ink, settings.paper) {
        Paint().apply { colorFilter = ColorFilter.colorMatrix(inkPaperInversion(settings.ink, settings.paper)) }
    }
    val tickerDistance = remember(playback) { { playback.tickerDistanceDp } }
    val shownText = deck?.slides?.get(playback.slide) ?: text
    // A new slide ends the reading of the last one.
    DisposableEffect(speech, playback.slide, shownText) { onDispose { speech?.stop() } }
    val density = LocalDensity.current
    var controlsHeight by remember(density) { mutableStateOf(48.dp) }
    val signModifier = Modifier.fillMaxSize().then(
        if (locked) Modifier else Modifier.clickable(
            interactionSource = null,
            indication = null,
            onClickLabel = stringResource(R.string.sign_edit_action),
            role = Role.Button,
            onClick = onExit,
        ),
    ).padding(bottom = controlsHeight)

    Box(modifier) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                // A moving pager holds the onset so that a flash never overlaps a slide transition.
                val invert = flashReady && pager?.isScrollInProgress != true && flash.onDraw(SystemClock.uptimeMillis())
                if (invert) {
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(size.toRect(), inversion)
                        drawContent()
                        canvas.restore()
                    }
                } else {
                    drawContent()
                }
            }.background(Color(settings.paper)),
        ) {
            if (pager == null || deck == null) {
                FittedSign(text, true, signModifier, settings, mirrored, tickerDistance.takeIf { playback.ticker }, scrollEnabled = !locked)
            } else {
                LaunchedEffect(pager, playback) {
                    // Emits after every scroll, so a settle back on the starting page still reconciles playback.
                    snapshotFlow { pager.settledPage.takeUnless { pager.isScrollInProgress } }
                        .collect { page -> if (page != null) playback.select(page) }
                }
                LaunchedEffect(pager, playback.slide, flash.running) {
                    when {
                        // Relaunching cancels a running animation; snap it to the requested slide, not the nearest page,
                        // and defer later slide changes until the flash ends.
                        flash.running -> if (pager.currentPageOffsetFraction != 0f) pager.scrollToPage(playback.slide)
                        pager.settledPage == playback.slide -> Unit
                        motionAllowed -> pager.animateScrollToPage(playback.slide)
                        else -> pager.scrollToPage(playback.slide)
                    }
                }
                HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !locked && !flash.running) { page ->
                    FittedSign(
                        deck.slides[page], true, signModifier, settings, mirrored,
                        tickerDistance.takeIf { playback.ticker && page == playback.slide }, scrollEnabled = !locked,
                    )
                }
            }
        }
        if (locked) {
            // Swallows taps, swipes, drags and wheel scrolling over the sign; Unlock is drawn above it.
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                },
            )
        }
        Row(
            // Clear of the rounded display corner and of the gesture area at the bottom edge.
            modifier = Modifier.align(Alignment.BottomEnd).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                .onSizeChanged { controlsHeight = with(density) { it.height.toDp() } },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (locked) {
                FilledTonalButton(onClick = { locked = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.LockOpen, contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.presentation_unlock))
                }
            } else {
                if (slideCount > 1) {
                    PresentationIconButton(
                        Icons.AutoMirrored.Rounded.ArrowBack, R.string.presentation_previous,
                        playback::previous, playback.canGoBack,
                    )
                    PresentationIconButton(
                        Icons.AutoMirrored.Rounded.ArrowForward, R.string.presentation_next,
                        playback::next, playback.canGoForward,
                    )
                }
                val controlsLabel = stringResource(R.string.presentation_controls)
                FilledTonalButton(
                    onClick = { controlsOpen = true },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = controlsLabel },
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.presentation_controls_short))
                }
            }
        }
    }

    if (controlsOpen && !locked) {
        ModalBottomSheet(
            onDismissRequest = { controlsOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
                item {
                    Column {
                        Text(
                            stringResource(R.string.presentation_controls),
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (deck != null && slideCount > 0) {
                            Text(
                                stringResource(R.string.presentation_slide, deck.name, playback.slide + 1, slideCount),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (slideCount > 1) {
                            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SlideButton(Icons.AutoMirrored.Rounded.ArrowBack, R.string.presentation_previous, playback::previous, playback.canGoBack)
                                SlideButton(Icons.AutoMirrored.Rounded.ArrowForward, R.string.presentation_next, playback::next, playback.canGoForward)
                            }
                        }
                        if (settings.attentionFlash) {
                            Button(
                                onClick = {
                                    controlsOpen = false
                                    requestFlash()
                                },
                                enabled = motionAllowed && colorsSafe,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.FlashOn, contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.presentation_flash))
                            }
                            if (!colorsSafe) SheetNote(stringResource(R.string.presentation_flash_red))
                        }
                        if (speech != null) SpeakButton(speech, shownText)
                        SheetSeam()
                        SheetSwitch(stringResource(R.string.presentation_mirror), mirrored, { mirrored = it })
                        SheetSwitch(stringResource(R.string.presentation_lock), locked, {
                            locked = it
                            controlsOpen = false
                        })
                        SheetSeam()
                        if (!motionAllowed) SheetNote(stringResource(R.string.presentation_reduced_motion))
                        SheetSwitch(stringResource(R.string.presentation_ticker), playback.ticker, {
                            playback.stop()
                            playback.ticker = it
                        }, enabled = motionAllowed)
                        if (playback.ticker && motionAllowed) {
                            SheetValue(stringResource(R.string.presentation_ticker_speed, playback.tickerDpPerSecond))
                            Slider(
                                value = playback.tickerDpPerSecond.toFloat(),
                                onValueChange = { playback.tickerDpPerSecond = it.roundToInt() },
                                valueRange = TICKER_SPEED_RANGE.first.toFloat()..TICKER_SPEED_RANGE.last.toFloat(),
                            )
                        }
                        if (deck != null && slideCount > 0) {
                            SheetSwitch(stringResource(R.string.presentation_timed), playback.timed, {
                                playback.stop()
                                playback.timed = it
                            }, enabled = motionAllowed)
                            if (playback.timed && motionAllowed) {
                                SheetValue(stringResource(R.string.presentation_slide_duration, playback.secondsPerSlide))
                                Slider(
                                    value = playback.secondsPerSlide.toFloat(),
                                    onValueChange = { playback.secondsPerSlide = it.roundToInt() },
                                    valueRange = SLIDE_DURATION_RANGE.first.toFloat()..SLIDE_DURATION_RANGE.last.toFloat(),
                                )
                                SheetSwitch(
                                    stringResource(R.string.presentation_repeat), playback.repeat, { playback.repeat = it },
                                )
                            }
                        }
                        if (playback.hasMotion && motionAllowed) {
                            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        if (playback.playing) playback.pause() else {
                                            playback.play()
                                            controlsOpen = false
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(if (playback.playing) R.string.presentation_pause else R.string.presentation_play))
                                }
                                OutlinedButton(onClick = playback::stop, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.presentation_stop))
                                }
                            }
                        }
                    }
                }
                if (quickReplies.isNotEmpty()) {
                    item {
                        SheetSeam()
                        SheetHeading(stringResource(R.string.presentation_quick_replies), Modifier.padding(bottom = 4.dp))
                    }
                    items(quickReplies, key = { it.id }) { reply ->
                        ListItem(
                            headlineContent = {
                                Text(reply.preview, maxLines = 2, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.typed())
                            },
                            modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) {
                                controlsOpen = false
                                onQuickReply(reply.id)
                            },
                            leadingContent = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
                            // The sheet's own color shows through; the default is the page color.
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                }
            }
        }
    }

    if (flashNoticeOpen) {
        AlertDialog(
            onDismissRequest = { flashNoticeOpen = false },
            icon = { Icon(Icons.Rounded.FlashOn, contentDescription = null) },
            title = { Text(stringResource(R.string.presentation_flash_notice_title)) },
            text = {
                // Short landscape windows at large font scales must still reach the whole warning.
                Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.presentation_flash_notice)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        flashNoticeOpen = false
                        flashNoticeAccepted = true
                        onChange(settings.copy(flashNoticeSeen = true))
                        flash.request(SystemClock.uptimeMillis())
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.presentation_flash_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { flashNoticeOpen = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.presentation_cancel))
                }
            },
        )
    }
}

@Composable
private fun SpeakButton(speech: SignSpeech, text: String) {
    FilledTonalButton(
        onClick = { if (speech.speaking) speech.stop() else speech.start(text) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 48.dp),
    ) {
        Icon(
            if (speech.speaking) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing),
        )
        Text(stringResource(if (speech.speaking) R.string.presentation_speak_stop else R.string.presentation_speak))
    }
    val note = when {
        speech.failed -> R.string.presentation_speak_failed
        speech.speaking && speech.muted -> R.string.presentation_speak_muted
        else -> null
    }
    if (note != null) Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { SheetNote(stringResource(note)) }
}

@Composable
private fun SheetValue(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun PresentationIconButton(icon: ImageVector, label: Int, onClick: () -> Unit, enabled: Boolean = true) {
    FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

@Composable
private fun SlideButton(icon: ImageVector, label: Int, onClick: () -> Unit, enabled: Boolean) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(icon, contentDescription = null, Modifier.padding(end = ButtonDefaults.IconSpacing))
        Text(stringResource(label))
    }
}

/** Full brightness for the presenting window only while it is at least STARTED. */
@Composable
private fun MaxBrightness() {
    val window = LocalActivity.current?.window ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(window, lifecycle) {
        val previous = window.attributes.screenBrightness
        fun brighten(full: Boolean) {
            window.attributes = window.attributes.apply {
                screenBrightness = if (full) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL else previous
            }
        }
        val observer = LifecycleEventObserver { _, _ -> brighten(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            brighten(false)
        }
    }
}

/**
 * Cancels the flash as soon as the window stops; listens for shakes only while it is STARTED and focused. Losing focus
 * alone does not cancel: system windows such as the full-screen hint can take focus from a visible sign.
 */
@Composable
private fun FlashInput(flash: AttentionFlash, shake: Boolean, onShake: () -> Unit) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sensors = LocalContext.current.getSystemService(SensorManager::class.java)
    val currentOnShake by rememberUpdatedState(onShake)
    DisposableEffect(view, lifecycle, sensors, flash, shake) {
        val accelerometer = if (shake) sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
        val detector = ShakeDetector()
        lateinit var window: ForegroundFocus
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (window.active && detector.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) {
                    currentOnShake()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        // Directly on stop, so a quick stop and start cannot resume a flash before the next recomposition.
        val stop = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) flash.cancel(SystemClock.uptimeMillis())
        }
        window = ForegroundFocus(lifecycle, view::hasWindowFocus) { active ->
            // Without a handler, events arrive on the main looper.
            if (accelerometer != null && active) {
                sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            } else {
                sensors?.unregisterListener(listener)
                // A shake must happen within one focused session; old samples must not complete a new one.
                detector.clear()
            }
        }
        lifecycle.addObserver(stop)
        lifecycle.addObserver(window)
        view.viewTreeObserver.addOnWindowFocusChangeListener(window)
        window.refresh()
        onDispose {
            lifecycle.removeObserver(stop)
            lifecycle.removeObserver(window)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(window)
            sensors?.unregisterListener(listener)
        }
    }
}

@Composable
private fun PresentationClock(playback: PresentationPlayback): Boolean {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var motionAllowed by remember(context) { mutableStateOf(context.systemAllowsMotion()) }
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(playback, resolver, lifecycle) {
        fun refreshMotion() {
            motionAllowed = context.systemAllowsMotion()
            if (!motionAllowed) playback.stop()
        }
        val motionObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refreshMotion()
        }
        val lifecycleObserver = LifecycleEventObserver { _, _ ->
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (foreground) refreshMotion() else playback.stop()
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver)
        lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycle.removeObserver(lifecycleObserver)
            resolver.unregisterContentObserver(motionObserver)
        }
    }
    LaunchedEffect(playback, playback.playing, motionAllowed, foreground) {
        if (!playback.playing || !motionAllowed || !foreground) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (playback.playing) {
            val now = withFrameNanos { it }
            playback.advance((now - previous) / 1_000_000_000.0)
            previous = now
        }
    }
    return motionAllowed && foreground
}

/** False under reduced motion, which sets the animator duration scale to 0. */
internal fun Context.systemAllowsMotion() = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
