package xyz.serenitty.big.backup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import xyz.serenitty.big.R
import xyz.serenitty.big.appearance.GroupCard
import xyz.serenitty.big.appearance.Gutter
import xyz.serenitty.big.appearance.PageTop
import xyz.serenitty.big.appearance.SettingsActionRow
import xyz.serenitty.big.appearance.SettingsSectionHeader
import xyz.serenitty.big.appearance.SettingsSwitchRow
import xyz.serenitty.big.contract.BACKUP_MAX_BYTES
import xyz.serenitty.big.contract.BACKUP_MAX_ITEMS
import xyz.serenitty.big.contract.FeatureActions

@Composable
fun BackupControls(actions: FeatureActions, revision: Long, onRestored: () -> Unit) {
    val activity = checkNotNull(LocalActivity.current as? ComponentActivity)
    val model = remember(activity) { ViewModelProvider(activity)[BackupViewModel::class.java] }
    val lifecycle by activity.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val step = model.steps.collectAsStateWithLifecycle().value
    var includeMessages by rememberSaveable { mutableStateOf(false) }
    val currentRevision by rememberUpdatedState(revision)
    val restored by rememberUpdatedState(onRestored)

    DisposableEffect(activity, model) {
        onDispose { if (!activity.isChangingConfigurations) model.leaveSettings() }
    }
    val export = when (step) {
        is BackupStep.ReadyToExport -> step
        is BackupStep.PickingExport -> step.request
        else -> null
    }
    if (export != null) ExportDocumentPicker(activity, model, export)
    // Register before the tap, and retain that key while its picker is open.
    val importRequest = (step as? BackupStep.PickingImport)?.request ?: model.nextImportRequest
    val openDocument = rememberImportPicker(activity, model, importRequest)
    LaunchedEffect(step, foreground) {
        if (foreground) when (step) {
            is BackupStep.ReadyToPreview -> model.showPreview(currentRevision)
            BackupStep.Restored -> if (model.consumeRestore()) restored()
            else -> Unit
        }
    }

    SettingsSectionHeader(R.string.backup_title, PageTop)
    GroupCard {
        SettingsSwitchRow(
            R.string.backup_include_messages, includeMessages,
            supporting = stringResource(R.string.backup_include_messages_detail),
            enabled = model.canStart,
        ) { includeMessages = it }
        SettingsActionRow(
            Icons.Rounded.FileUpload, stringResource(R.string.backup_export),
            supporting = stringResource(R.string.backup_warning) + "\n" + stringResource(R.string.backup_chats_excluded),
            enabled = model.canStart,
        ) { model.startExport(includeMessages, actions::exportBackup) }
        SettingsActionRow(
            Icons.Rounded.FileDownload, stringResource(R.string.backup_import),
            enabled = model.canStart && openDocument != null,
        ) {
            if (openDocument != null && model.pickImport(importRequest)) launchPicker(model) {
                openDocument.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
        }
    }
    Column(Modifier.padding(horizontal = Gutter * 2, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.backup_limits, BACKUP_MAX_BYTES / (1024 * 1024), BACKUP_MAX_ITEMS),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        when (step) {
            is BackupStep.Message -> Text(
                text = stringResource(step.text),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            is BackupStep.Working -> {
                val working = stringResource(R.string.backup_working)
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = working })
                if (step.task == BackupWork.IMPORT) {
                    TextButton(onClick = model::cancelImport) { Text(stringResource(R.string.backup_cancel)) }
                }
            }
            else -> Unit
        }
    }
    if (step is BackupStep.Preview) {
        RestorePreview(step, onDismiss = model::dismissPreview, onConfirm = { model.confirmRestore(actions) })
    }
}

@Composable
private fun RestorePreview(preview: BackupStep.Preview, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_restore_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_replace_settings))
                val content = preview.backup.content
                if (content == null) {
                    Text(stringResource(R.string.backup_messages_stay))
                } else {
                    Text(stringResource(R.string.backup_replace_messages))
                    val current = if (content.current.isEmpty()) R.string.backup_current_empty else R.string.backup_current
                    Text(stringResource(current))
                    Text(stringResource(R.string.backup_recents, content.recents.size))
                    Text(stringResource(R.string.backup_favorites, content.favorites.size))
                    Text(stringResource(R.string.backup_decks, content.decks.size, content.decks.sumOf { it.slides.size }))
                }
                Text(stringResource(R.string.backup_chats_unchanged))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_cancel)) } },
        confirmButton = { Button(onClick = onConfirm) { Text(stringResource(R.string.backup_confirm_restore)) } },
    )
}

@Composable
private fun ExportDocumentPicker(activity: ComponentActivity, model: BackupViewModel, export: BackupStep.ReadyToExport) {
    val filename = stringResource(R.string.backup_filename)
    DisposableEffect(activity, model, export) {
        // Only a retained request registers its result key, including across configuration changes.
        val launcher = activity.activityResultRegistry.register(export.pickerKey, CreateBackupDocument()) {
            model.finishExport(export, it)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && model.pickExport(export)) {
                launchPicker(model) { launcher.launch(filename) }
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            launcher.unregister()
        }
    }
}

@Composable
private fun rememberImportPicker(
    activity: ComponentActivity,
    model: BackupViewModel,
    request: BackupImportRequest,
): ActivityResultLauncher<Array<String>>? {
    var launcher by remember(activity, request) { mutableStateOf<ActivityResultLauncher<Array<String>>?>(null) }
    DisposableEffect(activity, model, request) {
        val registered = activity.activityResultRegistry.register(request.pickerKey, ActivityResultContracts.OpenDocument()) {
            model.finishImport(request, it)
        }
        launcher = registered
        onDispose { registered.unregister() }
    }
    return launcher
}

private inline fun launchPicker(model: BackupViewModel, launch: () -> Unit) {
    try {
        launch()
    } catch (_: ActivityNotFoundException) {
        model.pickerUnavailable()
    } catch (_: SecurityException) {
        model.pickerUnavailable()
    }
}

private class CreateBackupDocument : ActivityResultContracts.CreateDocument("application/json") {
    override fun createIntent(context: Context, input: String): Intent = super.createIntent(context, input).putExtra(
        DocumentsContract.EXTRA_INITIAL_URI,
        DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads"),
    )
}
