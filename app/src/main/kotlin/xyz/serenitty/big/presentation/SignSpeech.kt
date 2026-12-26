package xyz.serenitty.big.presentation

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import xyz.serenitty.big.sign.signBoundary
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val ENGINE_START_MILLIS = 10_000L
private const val LANGUAGE_CONFIDENCE = 0.7f

/** Reads a sign aloud, one at a time. [speak] returns at the end, or false if the phone cannot speak the text. */
internal class SignSpeech(
    private val scope: CoroutineScope,
    private val isMuted: () -> Boolean = { false },
    private val speak: suspend (String) -> Boolean,
) {
    private var job by mutableStateOf<Job?>(null)
    val speaking get() = job != null
    var failed by mutableStateOf(false)
        private set
    /** The media volume was off when the last reading started. */
    var muted by mutableStateOf(false)
        private set

    fun start(text: String) {
        val previous = job
        failed = false
        val next = scope.launch(start = CoroutineStart.LAZY) {
            // The previous reading stops the engine as it ends, so it must end before this one starts.
            previous?.cancelAndJoin()
            try {
                muted = isMuted()
                failed = !speak(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // A missing or disconnected system service must not close the sign.
                if (isActive) failed = true
            }
        }
        next.invokeOnCompletion { if (job === next) job = null }
        job = next
        next.start()
    }

    fun stop() {
        job?.cancel()
        failed = false
        muted = false
    }
}

/** Speech for the sign on screen; it stops when the app leaves the foreground or the presentation closes. */
@Composable
internal fun rememberSignSpeech(): SignSpeech {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val speech = remember(context, scope) {
        SignSpeech(scope, isMuted = {
            context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        }) { text -> context.speakSign(text) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { speech.stop() }
    return speech
}

private suspend fun Context.speakSign(text: String): Boolean {
    val ready = CompletableDeferred<Int>()
    val tts = TextToSpeech(this) { ready.complete(it) }
    try {
        if (withTimeoutOrNull(ENGINE_START_MILLIS) { ready.await() } != TextToSpeech.SUCCESS) return false
        if (!withContext(Dispatchers.IO) { tts.chooseVoice(detectLanguage(this@speakSign, text)) }) return false
        // Submit only one part at a time, even for a multi-megabyte paste.
        // Android 8 rejects input equal to the advertised maximum.
        for (part in speechParts(text, TextToSpeech.getMaxSpeechInputLength() - 1)) {
            if (!tts.readPart(part)) return false
        }
        return true
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            try { tts.stop() } finally { tts.shutdown() }
        }
    }
}

private suspend fun TextToSpeech.readPart(part: String): Boolean {
    val token = UUID.randomUUID().toString()
    val finished = CompletableDeferred<Boolean>()
    val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String) = Unit
        override fun onDone(id: String) { if (id == token) finished.complete(true) }
        @Deprecated("Engines report errors through this overload too")
        override fun onError(id: String) { if (id == token) finished.complete(false) }
        override fun onStop(id: String, interrupted: Boolean) { if (id == token) finished.complete(false) }
    }
    if (setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) return false
    if (speak(part, TextToSpeech.QUEUE_ADD, null, token) != TextToSpeech.SUCCESS) return false
    // Allow slow voices to finish, but recover if the engine disappears without a callback.
    return withTimeoutOrNull(30_000L + part.length * 500L) { finished.await() } ?: false
}

private fun TextToSpeech.chooseVoice(language: Locale?): Boolean {
    val preferred = defaultVoice
    val target = language ?: preferred?.locale ?: Locale.getDefault()
    val installed = voices.orEmpty().filter {
        // Language aliases can select a server voice even when marked offline.
        it.locale.language == target.language && !it.isNetworkConnectionRequired &&
            "legacySetLanguageVoice" !in it.features && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
    }
    val best = installed.firstOrNull { it == preferred } ?: installed.firstOrNull { it.locale == target }
        ?: installed.firstOrNull() ?: return false
    return setVoice(best) == TextToSpeech.SUCCESS
}

/** The language of [text] if the system's classifier is confident of it; null before Android 10. */
private fun detectLanguage(context: Context, text: String): Locale? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val found = try {
        val classifier = context.getSystemService(TextClassificationManager::class.java).textClassifier
        val sample = text.substring(0, text.signBoundary(minOf(500, text.length)))
        classifier.detectLanguage(TextLanguage.Request.Builder(sample).build())
    } catch (_: RuntimeException) {
        return null
    }
    if (found.localeHypothesisCount == 0) return null
    val best = found.getLocale(0)
    return best.toLocale().takeIf { found.getConfidenceScore(best) >= LANGUAGE_CONFIDENCE }
}

/** [text] in parts of at most [limit] characters, split at white space where there is some. Blank parts are left out. */
internal fun speechParts(text: String, limit: Int): Sequence<String> = sequence {
    require(limit >= 2)
    var start = 0
    while (start < text.length) {
        val end = if (text.length - start <= limit) text.length else {
            val space = (start + limit downTo start + limit / 2 + 1).firstOrNull { text[it].isWhitespace() }
            text.signBoundary(space ?: start + limit)
        }
        val part = text.substring(start, end)
        if (part.isNotBlank()) yield(part)
        start = end
    }
}
