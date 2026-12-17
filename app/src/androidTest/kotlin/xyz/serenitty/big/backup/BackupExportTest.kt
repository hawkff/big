package xyz.serenitty.big.backup

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.BACKUP_FORMAT
import xyz.serenitty.big.contract.BACKUP_VERSION
import xyz.serenitty.big.contract.SignBackup
import xyz.serenitty.big.contract.SignPreferences
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupExportTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val backup = SignBackup(BACKUP_FORMAT, BACKUP_VERSION, SignPreferences())

    @Test
    fun existingNonemptyDestinationIsNotOverwrittenOrDeleted() = runBlocking {
        withLocalDocument { file ->
            val existing = BackupCodec.encode(backup.copy(settings = SignPreferences(pureBlack = true)))
            file.outputStream().use(existing::writeTo)
            val original = file.readBytes()
            withContext(Dispatchers.Main) {
                val model = BackupViewModel(application)
                val request = model.preparePicker()
                model.finishExport(request, Uri.fromFile(file))
                val message = withTimeout(5_000) {
                    model.steps.filterIsInstance<BackupStep.Message>().first()
                }
                assertEquals(R.string.backup_destination_unsafe, message.text)
            }
            assertTrue(original.contentEquals(file.readBytes()))
        }
    }

    @Test
    fun canceledOrOrphanedResultCannotBeReusedOrConsumeAnotherPickerRequest() = runBlocking {
        withLocalDocument { file ->
            val uri = Uri.fromFile(file)
            withContext(Dispatchers.Main) {
                val model = BackupViewModel(application)
                val canceled = model.preparePicker()
                model.finishExport(canceled, null)
                assertSame(BackupStep.Idle, model.step)
                model.finishExport(canceled, uri)
                assertSame(BackupStep.Idle, model.step)

                val active = model.preparePicker()
                assertNotEquals(canceled.pickerKey, active.pickerKey)
                model.finishExport(canceled, uri)
                model.finishExport(canceled, null)
                assertSame(active, (model.step as BackupStep.PickingExport).request)

                val recreated = BackupViewModel(application)
                recreated.finishExport(active, uri)
                assertSame(BackupStep.Idle, recreated.step)
                model.leaveSettings()
            }
            assertTrue(file.isFile)
            assertEquals(0L, file.length())
        }
    }

    @Test
    fun emptySeekableDestinationReceivesBackupOnTheVerifiedHandle() = runBlocking {
        withLocalDocument { file ->
            application.contentResolver.openBackupDestination(Uri.fromFile(file)).use { descriptor ->
                writeBackupToEmptyDocument(descriptor, BackupCodec.encode(backup)::writeTo)
            }
            assertEquals(backup, file.inputStream().use(BackupCodec::decode))
        }
    }

    @Test
    fun failedWriteTruncatesOnlyItsInitiallyEmptyDestination() = runBlocking {
        withLocalDocument { file ->
            application.contentResolver.openBackupDestination(Uri.fromFile(file)).use { descriptor ->
                val interrupted = IOException("interrupted write")
                assertSame(interrupted, assertThrows(IOException::class.java) {
                    writeBackupToEmptyDocument(descriptor) { output ->
                        output.write("partial backup".encodeToByteArray())
                        throw interrupted
                    }
                })
            }
            assertTrue(file.isFile)
            assertEquals(0L, file.length())
        }
    }

    @Test
    fun nonseekableDescriptorIsRejectedBeforeWriting() {
        val (read, write) = ParcelFileDescriptor.createPipe()
        read.use {
            write.use {
                assertThrows(UnsafeBackupDestination::class.java) {
                    writeBackupToEmptyDocument(write) { error("Must not write to pipe") }
                }
            }
        }
    }

    private suspend fun BackupViewModel.preparePicker(): BackupStep.ReadyToExport {
        startExport(false) { backup }
        val prepared = withTimeout(5_000) {
            steps.filterIsInstance<BackupStep.ReadyToExport>().first()
        }
        assertTrue(pickExport(prepared))
        return prepared
    }

    private suspend fun withLocalDocument(test: suspend (File) -> Unit) {
        val file = File.createTempFile("backup-test", ".json", application.cacheDir)
        try {
            test(file)
        } finally {
            file.delete()
        }
    }
}
