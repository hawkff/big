package xyz.serenitty.big.backup

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.BackupContent
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignPreferences
import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupImportTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val backup = SignBackup(
        BACKUP_FORMAT, BACKUP_VERSION, SignPreferences(pureBlack = true),
        BackupContent("message\n雪", listOf("recent"), emptyList(), emptyList()),
    )

    @Test
    fun oldSuccessAndCancellationCannotAffectANewPickerRequest() = runBlocking {
        withContext(Dispatchers.Main) {
            val uri = Uri.parse("content://unused/old-backup.json")
            val model = BackupViewModel(application)
            val old = model.preparePicker()
            model.leaveSettings()
            val active = model.preparePicker()
            assertNotEquals(old.pickerKey, active.pickerKey)
            model.finishImport(old, uri)
            model.finishImport(old, null)
            assertSame(active, (model.step as BackupStep.PickingImport).request)

            val recreated = BackupViewModel(application)
            recreated.finishImport(active, uri)
            recreated.finishImport(active, null)
            assertSame(BackupStep.Idle, recreated.step)
            model.finishImport(active, null)
            model.finishImport(active, uri)
            assertSame(BackupStep.Idle, model.step)
        }
    }

    @Test
    fun localExportRoundTripsThroughTheImportViewModel() = runBlocking {
        withLocalDocument { file ->
            withContext(Dispatchers.Main) {
                val model = BackupViewModel(application)
                model.finishImport(model.preparePicker(), Uri.fromFile(file))
                val decoded = withTimeout(5_000) {
                    model.steps.filterIsInstance<BackupStep.ReadyToPreview>().first()
                }
                assertEquals(backup, decoded.backup)
            }
        }
    }

    @Test
    fun cancelClosesTheDescriptorWhileReadIsBlockedAndBoundsRetries() = runBlocking {
        withLocalDocument { file ->
            val reading = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            val providerCanceled = CompletableDeferred<Unit>()
            val releaseRead = CountDownLatch(1)
            val source = BackupSource { stream ->
                BackupCodec.decode(object : FilterInputStream(stream) {
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        reading.complete(Unit)
                        check(releaseRead.await(10, TimeUnit.SECONDS))
                        return super.read(bytes, offset, length)
                    }
                })
            }
            val reader = launch {
                source.read { signal ->
                    signal.setOnCancelListener { providerCanceled.complete(Unit) }
                    ParcelFileDescriptor.open(
                        file, ParcelFileDescriptor.MODE_READ_ONLY, Handler(Looper.getMainLooper()),
                    ) { closed.complete(Unit) }
                }
            }
            try {
                withTimeout(5_000) { reading.await() }
                withTimeout(5_000) {
                    reader.cancelAndJoin()
                    closed.await()
                    providerCanceled.await()
                    val retry = runCatching { source.read { error("Must not open a second descriptor") } }
                    assertTrue(retry.exceptionOrNull() is BackupSourceBusy)
                }
            } finally {
                releaseRead.countDown()
            }
            val decoded = withTimeout(5_000) {
                var restored: SignBackup? = null
                while (restored == null) {
                    try {
                        restored = source.read { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
                    } catch (_: BackupSourceBusy) {
                        delay(10)
                    }
                }
                restored
            }
            assertEquals(backup, decoded)
        }
    }

    @Test
    fun cancelSignalsAProviderWhileOpenIsBlocked() = runBlocking {
        val opening = CompletableDeferred<Unit>()
        val observedCancellation = CompletableDeferred<Unit>()
        val endOpen = CountDownLatch(1)
        val source = BackupSource()
        val reader = launch {
            source.read { signal ->
                signal.setOnCancelListener { endOpen.countDown() }
                opening.complete(Unit)
                check(endOpen.await(10, TimeUnit.SECONDS))
                if (signal.isCanceled) observedCancellation.complete(Unit)
                signal.throwIfCanceled()
                error("Must not finish a canceled open")
            }
        }
        try {
            withTimeout(5_000) {
                opening.await()
                reader.cancelAndJoin()
                observedCancellation.await()
            }
        } finally {
            endOpen.countDown()
        }
    }

    @Test
    fun pipeProviderIsRejectedWithoutReading() = runBlocking {
        val (read, writer) = ParcelFileDescriptor.createPipe()
        writer.use {
            val source = BackupSource { error("Must not read from a pipe") }
            val result = withTimeout(5_000) { runCatching { source.read { read } } }
            assertTrue(result.exceptionOrNull() is UnsupportedBackupSource)
        }
    }

    private fun BackupViewModel.preparePicker(): BackupImportRequest {
        val ready = nextImportRequest
        assertTrue(pickImport(ready))
        return ready
    }

    private suspend fun withLocalDocument(test: suspend (File) -> Unit) {
        val file = File.createTempFile("backup-test", ".json", application.cacheDir)
        try {
            val uri = Uri.fromFile(file)
            application.contentResolver.openBackupDestination(uri).use { descriptor ->
                writeBackupToEmptyDocument(descriptor, BackupCodec.encode(backup)::writeTo)
            }
            test(file)
        } finally {
            file.delete()
        }
    }
}
