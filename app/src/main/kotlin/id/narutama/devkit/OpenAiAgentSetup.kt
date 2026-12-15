package id.narutama.devkit

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.security.KeystorePairingVault
import org.json.JSONObject
import java.net.URI

data class OpenAiAgentSetup(
    val baseUrl: String = "",
    val model: String = "",
    val hasSavedKey: Boolean = false,
    val launchProjectId: String? = null,
    val saving: Boolean = false,
    val error: String? = null
)

internal class OpenAiAgentSettings(context: Context) {
    private val vault = KeystorePairingVault(
        context, keyAlias = "narutama_openai_agent_aes256", storeName = "narutama_openai_agent"
    )

    fun read(): OpenAiAgentConfig? = vault.readToken("config")?.let {
        val json = JSONObject(it)
        OpenAiAgentConfig(json.getString("baseUrl"), json.getString("model"), json.getString("apiKey"))
    }

    fun save(baseUrl: String, model: String, apiKey: String): OpenAiAgentConfig {
        val url = baseUrl.trim().trimEnd('/')
        val parsed = runCatching { URI(url) }.getOrNull()
        val host = parsed?.host?.lowercase()
        val loopback = host in setOf("localhost", "127.0.0.1", "[::1]")
        require(
            url.length <= 2048 && url.all { it.code in 33..126 } && parsed != null &&
                host != null && parsed.rawUserInfo == null && parsed.rawQuery == null && parsed.rawFragment == null &&
                (parsed.port == -1 || parsed.port in 1..65535) &&
                (parsed.scheme.equals("https", ignoreCase = true) ||
                    (parsed.scheme.equals("http", ignoreCase = true) && loopback))
        ) { "Use an HTTPS base URL or an HTTP loopback address." }
        val modelId = model.trim()
        require(modelId.isNotEmpty() && modelId.length <= 256 && modelId.none(Char::isISOControl)) {
            "Enter the provider's model ID."
        }
        val typedKey = apiKey.trim()
        require(typedKey.length <= 4096 && typedKey.all { it.code in 33..126 }) { "Enter a valid API key." }
        val previous = read()
        val key = typedKey.ifEmpty { previous?.takeIf { it.baseUrl == url }?.apiKey.orEmpty() }
        val config = OpenAiAgentConfig(url, modelId, key)
        vault.storeToken("config", JSONObject()
            .put("baseUrl", config.baseUrl)
            .put("model", config.model)
            .put("apiKey", config.apiKey)
            .toString())
        return config
    }
}

@Composable
internal fun OpenAiAgentSetupDialog(
    setup: OpenAiAgentSetup,
    onDismiss: () -> Unit,
    onSave: (baseUrl: String, model: String, apiKey: String) -> Unit
) {
    var baseUrl by remember { mutableStateOf(setup.baseUrl) }
    var model by remember { mutableStateOf(setup.model) }
    var apiKey by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!setup.saving) onDismiss() },
        title = { Text("Streaming API Coding Agent") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        Triple("OpenAI", "https://api.openai.com/v1", "gpt-4.1-mini"),
                        Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
                        Triple("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-4-20250514"),
                        Triple("OpenRouter", "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-4"),
                        Triple("Ollama", "http://127.0.0.1:11434/v1", "qwen2.5-coder:7b")
                    ).forEach { (label, presetUrl, presetModel) ->
                        FilterChip(
                            selected = baseUrl.trim().trimEnd('/') == presetUrl,
                            onClick = {
                                baseUrl = presetUrl
                                if (model.isBlank() || model == setup.model) model = presetModel
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    placeholder = { Text("https://api.example.com/v1") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key") },
                    supportingText = {
                        Text(
                            if (setup.hasSavedKey && baseUrl.trim().trimEnd('/') == setup.baseUrl)
                                "Leave blank to keep the saved key."
                            else "Leave blank if your provider does not require a key."
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                setup.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(baseUrl, model, apiKey) },
                enabled = !setup.saving && baseUrl.isNotBlank() && model.isNotBlank()
            ) {
                Text(if (setup.launchProjectId == null) "Save" else "Save and open")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !setup.saving) { Text("Cancel") } }
    )
}
