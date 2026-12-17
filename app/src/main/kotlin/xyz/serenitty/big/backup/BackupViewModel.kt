package xyz.serenitty.big.backup

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import xyz.serenitty.big.R
import xyz.serenitty.big.contract.FeatureActions
import xyz.serenitty.big.contract.SignBackup
import java.nio.charset.CharacterCodingException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal enum class BackupWork { EXPORT, IMPORT, RESTORE }

internal class BackupImportRequest {
    val pickerKey = "backup-import-${UUID.randomUUID()}"
}

internal sealed interface BackupStep {
    data object Idle : BackupStep
    class PickingImport(val request: BackupImportRequest) : BackupStep
    class ReadyToExport(val bytes: BackupBytes) : BackupStep {
        val pickerKey = "backup-export-${UUID.randomUUID()}"
    }
    class PickingExport(val request: ReadyToExport) : BackupStep
    class Working(val task: BackupWork) : BackupStep
    class ReadyToPreview(val backup: SignBackup) : BackupStep
    class Preview(val backup: SignBackup, val expectedRevision: Long) : BackupStep
    data object Restored : BackupStep
    class Message(val text: Int) : BackupStep
}

// Share one read slot across activities, even if a previous provider does not respond to cancellation.
private val backupSource = BackupSource()

// Activity-scoped, not saved state: no document contents survive process death.
internal class BackupViewModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private var job: Job? = null
    private val currentStep = MutableStateFlow<BackupStep>(BackupStep.Idle)
    val steps = currentStep.asStateFlow()
    var step: BackupStep
        get() = currentStep.value
        private set(value) { currentStep.value = value }
    var nextImportRequest = BackupImportRequest()
        private set

    val canStart: Boolean get() = step is BackupStep.Idle || step is BackupStep.Message

    fun startExport(includeContent: Boolean, exportBackup: suspend (Boolean) -> SignBackup) {
        if (!canStart) return
        work(BackupWork.EXPORT, R.string.backup_export_failed) {
            val backup = exportBackup(includeContent)
            check((backup.content != null) == includeContent)
            val bytes = runInterruptible(Dispatchers.IO) { BackupCodec.encode(backup) }
            BackupStep.ReadyToExport(bytes)
        }
    }

    fun pickExport(request: BackupStep.ReadyToExport): Boolean {
        if (step !== request) return false
        step = BackupStep.PickingExport(request)
        return true
    }

    fun finishExport(request: BackupStep.ReadyToExport, uri: Uri?) {
        if ((step as? BackupStep.PickingExport)?.request !== request) return
        if (uri == null) {
            step = BackupStep.Idle
            return
        }
        work(BackupWork.EXPORT, R.string.backup_export_failed) {
            val operation = currentCoroutineContext()
            runInterruptible(Dispatchers.IO) {
                operation.ensureActive()
                resolver.openBackupDestination(uri).use { descriptor ->
                    writeBackupToEmptyDocument(descriptor) { output ->
                        operation.ensureActive()
                        request.bytes.writeTo(output)
                        operation.ensureActive()
                    }
                }
            }
            BackupStep.Message(R.string.backup_exported)
        }
    }

    fun pickImport(request: BackupImportRequest): Boolean {
        if (!canStart || nextImportRequest !== request) return false
        step = BackupStep.PickingImport(request)
        nextImportRequest = BackupImportRequest()
        return true
    }

    fun finishImport(request: BackupImportRequest, uri: Uri?) {
        if ((step as? BackupStep.PickingImport)?.request !== request) return
        if (uri == null) {
            step = BackupStep.Idle
            return
        }
        work(BackupWork.IMPORT, R.string.backup_import_failed) {
            val backup = backupSource.read { signal -> resolver.openFileDescriptor(uri, "r", signal) }
            BackupStep.ReadyToPreview(backup)
        }
    }

    fun cancelImport() {
        if ((step as? BackupStep.Working)?.task == BackupWork.IMPORT) leaveSettings()
    }

    fun pickerUnavailable() {
        step = BackupStep.Message(R.string.backup_picker_unavailable)
    }

    fun showPreview(revision: Long) {
        val ready = step as? BackupStep.ReadyToPreview ?: return
        step = BackupStep.Preview(ready.backup, revision)
    }

    fun dismissPreview() {
        if (step is BackupStep.Preview) step = BackupStep.Idle
    }

    fun confirmRestore(actions: FeatureActions) {
        val preview = step as? BackupStep.Preview ?: return
        work(BackupWork.RESTORE, R.string.backup_restore_failed) {
            actions.restoreBackup(preview.backup, preview.expectedRevision)
            BackupStep.Restored
        }
    }

    fun consumeRestore(): Boolean {
        if (step != BackupStep.Restored) return false
        step = BackupStep.Idle
        return true
    }

    fun leaveSettings() {
        // Confirmation is already accepted, whereas unfinished I/O or a preview can be discarded.
        if ((step as? BackupStep.Working)?.task == BackupWork.RESTORE) return
        job?.cancel()
        job = null
        step = BackupStep.Idle
    }

    private fun work(task: BackupWork, failure: Int, action: suspend () -> BackupStep) {
        val working = BackupStep.Working(task)
        step = working
        job = viewModelScope.launch {
            val result = try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = when {
                    error is UnsafeBackupDestination -> R.string.backup_destination_unsafe
                    error is UnsupportedBackupSource -> R.string.backup_source_unsupported
                    error is BackupSourceBusy -> R.string.backup_source_busy
                    error is BackupLimitExceeded ->
                        if (error.isByteLimit) R.string.backup_bytes_limit else R.string.backup_items_limit
                    task == BackupWork.IMPORT &&
                        (error is IllegalArgumentException || error is CharacterCodingException) -> R.string.backup_invalid
                    else -> failure
                }
                BackupStep.Message(message)
            }
            if (step === working) step = result
        }
    }
}
