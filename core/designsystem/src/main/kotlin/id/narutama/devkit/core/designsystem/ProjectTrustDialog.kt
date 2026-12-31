package id.narutama.devkit.core.designsystem

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.TrustState

@Composable
fun ProjectTrustDialog(project: Project, onDismiss: () -> Unit, onChoose: (TrustState) -> Unit) {
    val trusted = project.trustState == TrustState.TRUSTED_EXECUTION
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (trusted) "Revoke project trust?" else "Trust this project?") },
        text = {
            Text(
                "${project.displayName}\n${project.remoteUrl ?: "Local project"}\n\n" +
                    if (trusted) {
                        "Switching to read-only requests cancellation of the current build and stops project terminals. Save your work first."
                    } else {
                        "Gradle scripts and plugins can execute code. Builds, Git, terminals and AI tools can read or change other projects and files available to Narutama. Only enable execution for code you trust."
                    }
            )
        },
        confirmButton = {
            Button(onClick = {
                onChoose(if (trusted) TrustState.REVOKED else TrustState.TRUSTED_EXECUTION)
                onDismiss()
            }) { Text(if (trusted) "Revoke trust" else "Trust & enable execution") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(if (trusted) "Cancel" else "Keep read-only") }
        }
    )
}
