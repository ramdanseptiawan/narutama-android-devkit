package id.narutama.devkit

import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.security.KeystorePairingVault
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_KEYSTORE_BYTES = 512 * 1024

@Composable
internal fun ReleaseSigningDialog(
    title: String,
    onDismiss: () -> Unit,
    onGenerate: (BuildSigning?) -> Unit
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val vault = remember(context) {
        KeystorePairingVault(context, keyAlias = "narutama_release_keystore_aes256", storeName = "narutama_release_keystores")
    }
    var savedSigning by remember {
        mutableStateOf(
            vault.readToken("default_release")?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    Pair(
                        obj.optString("fileName", "Saved keystore"),
                        BuildSigning(
                            keyStoreBase64 = obj.getString("keyStoreBase64"),
                            alias = obj.getString("alias"),
                            storePassword = obj.getString("storePassword"),
                            keyPassword = obj.getString("keyPassword")
                        )
                    )
                }.getOrNull()
            }
        )
    }
    var saveToVault by remember { mutableStateOf(true) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var alias by remember { mutableStateOf("") }
    var storePassword by remember { mutableStateOf("") }
    var keyPassword by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            source = uri
            message = null
            fileName = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull() ?: "Keystore selected"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!reading) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Generate $title") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                savedSigning?.let { (savedName, saved) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = true,
                            onClick = { onGenerate(saved) },
                            label = { Text("Use saved: $savedName (${saved.alias})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            vault.revokeToken("default_release")
                            savedSigning = null
                        }) { Text("Forget") }
                    }
                }
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !reading) {
                    Text(fileName ?: "Choose keystore (.jks, .p12)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedTextField(
                    value = alias, onValueChange = { alias = it }, label = { Text("Key alias") },
                    singleLine = true, enabled = !reading, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = storePassword, onValueChange = { storePassword = it },
                    label = { Text("Keystore password") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true, enabled = !reading, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = keyPassword, onValueChange = { keyPassword = it },
                    label = { Text("Key password") }, visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("Leave blank to use the keystore password.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true, enabled = !reading, modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveToVault, onCheckedChange = { saveToVault = it }, enabled = !reading)
                    Text("Save encrypted in Android Keystore vault", style = MaterialTheme.typography.bodySmall)
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { onGenerate(null) }, enabled = !reading) {
                    Text("Use project signing")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = source != null && alias.isNotBlank() && !alias.trimStart().startsWith('-') && !reading,
                onClick = {
                    val uri = source ?: return@TextButton
                    reading = true
                    message = null
                    scope.launch {
                        try {
                            val encoded = withContext(Dispatchers.IO) {
                                val bytes = ByteArray(MAX_KEYSTORE_BYTES + 1)
                                try {
                                    val size = resolver.openInputStream(uri)?.use { stream ->
                                        var count = 0
                                        while (count < bytes.size) {
                                            val read = stream.read(bytes, count, bytes.size - count)
                                            if (read < 0) break
                                            count += read
                                        }
                                        count
                                    } ?: error("Could not open the keystore.")
                                    require(size in 1..MAX_KEYSTORE_BYTES) { "Choose a keystore between 1 byte and 512 KB." }
                                    Base64.encodeToString(bytes, 0, size, Base64.NO_WRAP)
                                } finally {
                                    bytes.fill(0)
                                }
                            }
                            val built = BuildSigning(encoded, alias.trim(), storePassword, keyPassword.ifEmpty { storePassword })
                            if (saveToVault) {
                                withContext(Dispatchers.IO) {
                                    vault.storeToken(
                                        "default_release",
                                        JSONObject()
                                            .put("fileName", fileName ?: "keystore")
                                            .put("keyStoreBase64", built.keyStoreBase64)
                                            .put("alias", built.alias)
                                            .put("storePassword", built.storePassword)
                                            .put("keyPassword", built.keyPassword)
                                            .toString()
                                    )
                                }
                            }
                            onGenerate(built)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: IllegalArgumentException) {
                            message = failure.message
                        } catch (_: Exception) {
                            message = "Could not read the keystore. Choose it again."
                        } finally {
                            reading = false
                        }
                    }
                }
            ) { Text(if (reading) "Reading…" else "Generate") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !reading) { Text("Cancel") } }
    )
}
