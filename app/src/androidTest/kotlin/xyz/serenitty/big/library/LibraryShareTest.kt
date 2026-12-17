package xyz.serenitty.big.library

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryShareTest {
    @Test
    fun oversizedHistoryUsesGrantedCacheUriWithExactUtf8Text() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fragment = "  🚉 Station\n\nخط\r\n"
        val message = fragment.repeat(50_000)
        val send = libraryHistoryShareIntent(context) { writer ->
            repeat(50_000) { writer.write(fragment) }
        }
        val uri = send.streamUri()
        try {
            val other = libraryShareIntent(context, message).streamUri()
            try {
                assertNotEquals(uri, other)
                assertEquals("text/plain", send.type)
                assertNull(send.getStringExtra(Intent.EXTRA_TEXT))
                assertEquals("${context.packageName}.library.share", uri.authority)
                assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
                val chooser = Intent.createChooser(send, null)
                assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertEquals(message, context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() })
            } finally {
                context.contentResolver.delete(other, null, null)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun failedOrCancelledHistoryWritingLeavesNoPartialCacheFile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = context.cacheDir.resolve("library-share")
        fun files() = directory.list()?.toSet().orEmpty()
        val before = files()

        val failure = runCatching {
            libraryHistoryShareIntent(context) { writer ->
                writer.write("partial")
                throw IOException("Test write failure")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue((files() - before).isEmpty())

        val started = CompletableDeferred<Unit>()
        val pending = launch {
            libraryHistoryShareIntent(context) { writer ->
                writer.write("partial")
                started.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(5_000) { started.await() }
        pending.cancelAndJoin()
        assertTrue((files() - before).isEmpty())
    }

    private fun Intent.streamUri(): Uri = checkNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
}
