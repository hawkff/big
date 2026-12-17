package xyz.serenitty.big.library

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.Writer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// Leave Binder headroom for the chooser and other transactions in the process.
private const val INLINE_SHARE_LIMIT = 16 * 1024
private const val SHARE_DIRECTORY = "library-share"
private val preparingShares = mutableSetOf<File>()

class LibraryShareProvider : FileProvider()

internal suspend fun libraryShareIntent(context: Context, text: String): Intent =
    if (text.length <= INLINE_SHARE_LIMIT) textShareIntent(text)
    else fileShareIntent(context, inlineSmallFile = false) { it.write(text) }

internal suspend fun libraryHistoryShareIntent(context: Context, writeHistory: suspend (Writer) -> Unit): Intent =
    fileShareIntent(context, inlineSmallFile = true, write = writeHistory)

private fun textShareIntent(text: String) = Intent(Intent.ACTION_SEND).apply {
    type = "text/plain"
    putExtra(Intent.EXTRA_TEXT, text)
}

private suspend fun fileShareIntent(
    context: Context,
    inlineSmallFile: Boolean,
    write: suspend (Writer) -> Unit,
): Intent {
    var candidate: File? = null
    try {
        return withContext(Dispatchers.IO) {
            val file = newShareFile(context).also { candidate = it }
            try {
                file.bufferedWriter(Charsets.UTF_8).use { write(it) }
                if (inlineSmallFile && file.length() <= INLINE_SHARE_LIMIT) {
                    textShareIntent(file.readText(Charsets.UTF_8)).also { file.delete() }
                } else {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.library.share", file, "sign.txt")
                    file.setLastModified(System.currentTimeMillis())
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(null, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            } finally {
                synchronized(preparingShares) { preparingShares.remove(file) }
            }
        }
    } catch (failure: Throwable) {
        // Also clean up when cancellation drops the completed intent on the way back to Main.
        candidate?.let { file -> withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
        throw failure
    }
}

private fun newShareFile(context: Context): File = synchronized(preparingShares) {
    val directory = File(context.cacheDir, SHARE_DIRECTORY)
    check(directory.mkdirs() || directory.isDirectory)
    val expiry = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    directory.listFiles()?.forEach { if (it !in preparingShares && it.lastModified() < expiry) it.delete() }
    File.createTempFile("sign-", ".txt", directory).also { preparingShares.add(it) }
}
