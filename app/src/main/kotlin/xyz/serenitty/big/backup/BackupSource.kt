package xyz.serenitty.big.backup

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import xyz.serenitty.big.contract.SignBackup
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal class UnsupportedBackupSource : IOException()
internal class BackupSourceBusy : IOException()

internal class BackupSource(private val decode: (InputStream) -> SignBackup = BackupCodec::decode) {
    private val busy = AtomicBoolean()
    private val io = CoroutineScope(Dispatchers.IO)

    suspend fun read(open: (CancellationSignal) -> ParcelFileDescriptor?): SignBackup =
        suspendCancellableCoroutine { result ->
            if (!busy.compareAndSet(false, true)) {
                result.resumeWithException(BackupSourceBusy())
                return@suspendCancellableCoroutine
            }
            val signal = CancellationSignal()
            val descriptor = AtomicReference<ParcelFileDescriptor?>()
            val owner = Closeable { descriptor.getAndSet(null)?.close() }
            val stopping = CompletableDeferred<Boolean>()
            result.invokeOnCancellation { stopping.complete(true) }

            // Returning to the caller must not wait for an uncooperative provider or its cleanup.
            io.launch {
                val cancel = launch {
                    if (stopping.await()) {
                        launch { runCatching { signal.cancel() } }
                        launch { runCatching { owner.close() } }
                    }
                }
                val outcome = try {
                    runCatching {
                        owner.use {
                            if (!result.isActive) throw CancellationException()
                            val opened = open(signal) ?: throw IOException()
                            descriptor.set(opened)
                            if (!result.isActive) throw CancellationException()
                            val fd = opened.fileDescriptor
                            try {
                                // Closing an arbitrary blocked pipe read is not portable across providers.
                                if (!OsConstants.S_ISREG(Os.fstat(fd).st_mode)) throw UnsupportedBackupSource()
                                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                            } catch (_: ErrnoException) {
                                throw UnsupportedBackupSource()
                            }
                            FileInputStream(fd).use(decode)
                        }
                    }
                } finally {
                    stopping.complete(false)
                    cancel.join()
                    // A provider that ignores cancellation can strand only this one operation.
                    busy.set(false)
                }
                result.resumeWith(outcome)
            }
        }
}