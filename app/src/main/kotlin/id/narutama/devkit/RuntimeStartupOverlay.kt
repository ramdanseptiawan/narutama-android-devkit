package id.narutama.devkit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.model.FileSnapshot

@Composable
internal fun RuntimeStartupOverlay(
    runtimeStartupProgress: RuntimeStartupProgress,
    runtimeStartupError: String?,
    onRetry: () -> Unit
) {
    val forge = LocalForgeColors.current
    Box(
        Modifier
            .fillMaxSize()
            .background(forge.canvasBg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = forge.elevatedCardBg,
            border = BorderStroke(1.dp, forge.hairlineBorder),
            modifier = Modifier
                .padding(24.dp)
                .fillMaxWidth()
        ) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_narutama_logo),
                    contentDescription = stringResource(R.string.studio_full_title),
                    tint = Color.Unspecified,
                    modifier = Modifier.size(56.dp)
                )
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                if (runtimeStartupError == null) {
                    Text(
                        text = runtimeStartupProgress.phaseTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = forge.cyanFocus
                    )
                    if (runtimeStartupProgress.progressFraction != null) {
                        LinearProgressIndicator(
                            progress = { runtimeStartupProgress.progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                            color = forge.cyanFocus,
                            trackColor = forge.hairlineBorder
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = forge.cyanFocus,
                            trackColor = forge.hairlineBorder
                        )
                    }
                    Text(
                        text = runtimeStartupProgress.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.mutedText
                    )
                } else {
                    Text(
                        text = stringResource(R.string.runtime_error_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = forge.coralError
                    )
                    Text(
                        text = runtimeStartupError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onRetry) { Text(stringResource(R.string.runtime_retry)) }
                }
            }
        }
    }
}

@Composable
internal fun UnsavedTabCloseDialog(
    relativePath: String,
    onDismiss: () -> Unit,
    onSaveAndClose: () -> Unit,
    onDiscardAndClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_unsaved_title, relativePath.substringAfterLast('/'))) },
        text = { Text(stringResource(R.string.dialog_unsaved_body)) },
        confirmButton = {
            TextButton(onClick = onSaveAndClose) {
                Text(stringResource(R.string.action_save_and_close))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                TextButton(onClick = onDiscardAndClose) { Text(stringResource(R.string.action_discard)) }
            }
        }
    )
}

@Composable
internal fun DiskConflictReviewDialog(
    file: FileSnapshot,
    onDismiss: () -> Unit,
    onSaveAsCopy: () -> Unit,
    onOverwriteDisk: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Disk version of ${file.relativePath.substringAfterLast('/')}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This file was modified externally on disk. Choose whether to save your draft as a separate copy or overwrite the disk version.")
                SelectionContainer {
                    Text(
                        file.content.ifEmpty { "Empty file" },
                        Modifier
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = onSaveAsCopy, enabled = !file.isBinary && !file.isReadOnlyLargeFile) {
                    Text(stringResource(R.string.action_save_as_copy))
                }
                TextButton(onClick = onOverwriteDisk, enabled = !file.isBinary && !file.isReadOnlyLargeFile) {
                    Text(stringResource(R.string.action_overwrite_disk))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}
