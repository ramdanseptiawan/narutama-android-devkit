package id.narutama.devkit.core.runtimetermux

import android.database.sqlite.SQLiteConstraintException

import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.database.RuntimeConnectionRecord
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileRevision
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.InstallerState
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.ProjectSearchMatch
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.RuntimeCapabilities
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.runtimeapi.PairingEnrollment
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import id.narutama.devkit.core.security.KeystorePairingVault
import id.narutama.devkit.core.security.PinnedLoopbackTls
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Full-mode authenticated loopback pinned-TLS HTTP + WebSocket client talking to `devkitd`
 * running inside the Standalone APK on unrooted Android ARM64.
 */
class EmbeddedBridgeBackend(
    private val database: NarutamaDatabase,
    private val pairingVault: KeystorePairingVault,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RuntimeBackend {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var cachedClient: Pair<String, OkHttpClient>? = null

    @Serializable
    private data class PairReqDto(
        val oneTimeSecret: String,
        val clientName: String,
        val expectedCertSha256: String,
        val nonce: String
    )

    @Serializable
    private data class PairRespDto(
        val clientId: String,
        val accessToken: String,
        val certFingerprintSha256: String,
        val bridgeProtocolVersion: Int
    )

    @Serializable
    private data class FileActionDto(
        val action: String,
        val path: String = "",
        val toPath: String = "",
        val content: String = ""
    )

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun activeConnection(): Triple<RuntimeConnectionRecord, String, OkHttpClient> {
        val conn = database.getLatestRuntimeConnection()
            ?: throw IllegalStateException("Termux bridge is not paired. Complete TLS pairing in Environment / Onboarding.")
        val token = pairingVault.readToken(conn.id)
            ?: throw IllegalStateException("Keystore pairing credential missing or revoked. Please re-pair with Termux bridge.")
        val fingerprint = PinnedLoopbackTls.normalizeFingerprint(conn.fingerprintSha256)
        val client = cachedClient?.takeIf { it.first == fingerprint }?.second
            ?: PinnedLoopbackTls.buildPinnedClient(fingerprint).also { cachedClient = fingerprint to it }
        return Triple(conn, token, client)
    }

    private fun Request.Builder.authorized(token: String): Request.Builder =
        header("Authorization", "Bearer $token")
            .header("X-Narutama-Protocol", "1")

    override suspend fun pairWithBridge(
        endpoint: String,
        expectedFingerprintSha256: String,
        oneTimeSecret: String
    ): PairingEnrollment = withContext(ioDispatcher) {
        val (host, port) = PinnedLoopbackTls.validateLoopbackEndpoint(endpoint)
        val normalizedFp = PinnedLoopbackTls.normalizeFingerprint(expectedFingerprintSha256)
        val client = PinnedLoopbackTls.buildPinnedClient(normalizedFp)
        val baseUrl = "https://$host:$port"

        val payload = json.encodeToString(
            PairReqDto(
                oneTimeSecret = oneTimeSecret.trim(),
                clientName = "Narutama-Android-APK-v1",
                expectedCertSha256 = normalizedFp,
                nonce = UUID.randomUUID().toString()
            )
        )
        val req = Request.Builder()
            .url("$baseUrl/v1/pair")
            .post(payload.toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Bridge pairing failed (HTTP ${resp.code}): verify fingerprint & one-time secret.")
            }
            val dto = json.decodeFromString<PairRespDto>(resp.body?.string().orEmpty())
            val connId = dto.clientId.ifBlank { UUID.randomUUID().toString() }
            pairingVault.storeToken(connId, dto.accessToken)
            val record = RuntimeConnectionRecord(
                id = connId,
                backendType = "TERMUX_TLS_BRIDGE",
                endpoint = baseUrl,
                fingerprintSha256 = normalizedFp,
                protocolVersion = dto.bridgeProtocolVersion,
                lastSeenEpochMs = System.currentTimeMillis(),
                status = "PAIRED"
            )
            database.upsertRuntimeConnection(record)
            cachedClient = normalizedFp to client
            PairingEnrollment(
                connectionId = connId,
                endpoint = baseUrl,
                certFingerprintSha256 = normalizedFp,
                protocolVersion = dto.bridgeProtocolVersion
            )
        }
    }

    override suspend fun revokeBridgePairing() {
        withContext(ioDispatcher) {
            runCatching {
                val (conn, token, client) = activeConnection()
                val req = Request.Builder()
                    .url("${conn.endpoint}/v1/clients/revoke")
                    .authorized(token)
                    .post("{}".toRequestBody(jsonMedia))
                    .build()
                client.newCall(req).execute().close()
            }
            pairingVault.revokeAll()
            database.clearRuntimeConnections()
            cachedClient = null
        }
    }

    override suspend fun capabilities(): RuntimeCapabilities = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/capabilities")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Bridge capabilities HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun doctor(): DoctorReport = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/doctor")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Bridge doctor HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun listProfiles(): List<ToolchainProfile> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder().url("${conn.endpoint}/v1/tools/profiles").authorized(token).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Runtime profiles HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun listComponents(): List<InstalledComponent> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder().url("${conn.endpoint}/v1/tools").authorized(token).get().build()
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) error("Runtime tools HTTP ${response.code}")
            json.decodeFromString(response.body?.string().orEmpty())
        }
    }

    override suspend fun installOrRepairComponent(componentId: String): InstalledComponent =
        listComponents().firstOrNull { it.id == componentId && it.state == InstallerState.READY }
            ?: error("Reinstall the bundled APK to repair a missing component.")

    override suspend fun listProjects(): List<Project> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder().url("${conn.endpoint}/v1/projects").authorized(token).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("List projects HTTP ${resp.code}")
            val list = json.decodeFromString<List<Project>>(resp.body?.string().orEmpty())
            list.forEach { database.upsertProject(it) }
            list
        }
    }

    override suspend fun clearCaches(): Long = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/cache/clear")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newBuilder().readTimeout(120, TimeUnit.SECONDS).build().newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val message = runCatching {
                    json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                error(message ?: "Could not clear caches (HTTP ${resp.code}).")
            }
            runCatching {
                json.parseToJsonElement(body).jsonObject["clearedBytes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            }.getOrNull() ?: 0L
        }
    }

    override suspend fun createTemplateProject(
        displayName: String,
        packageName: String,
        template: ProjectTemplate,
        profileId: String
    ): Project = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val body = json.encodeToString(
            mapOf(
                "mode" to "TEMPLATE",
                "displayName" to displayName,
                "packageName" to packageName,
                "templateId" to template.id,
                "profileId" to profileId
            )
        )
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects")
            .authorized(token)
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Create project HTTP ${resp.code}: ${resp.body?.string()}")
            json.decodeFromString<Project>(resp.body?.string().orEmpty()).also { database.upsertProject(it) }
        }
    }

    override suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String?,
        accessToken: String?,
        shallow: Boolean
    ): Project = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val body = json.encodeToString(
            mapOf(
                "mode" to "CLONE",
                "displayName" to displayName,
                "httpsUrl" to httpsUrl,
                "profileId" to profileId,
                "branch" to branch,
                "accessToken" to accessToken
            )
        )
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects")
            .authorized(token)
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newBuilder().readTimeout(130, TimeUnit.SECONDS).build().newCall(req).execute().use { resp ->
            val response = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val message = runCatching {
                    json.parseToJsonElement(response).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                error(message ?: "Clone failed (HTTP ${resp.code}).")
            }
            json.decodeFromString<Project>(response).also { database.upsertProject(it) }
        }
    }

    override suspend fun registerImportedFolder(projectId: String, folderName: String): Project = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val body = json.encodeToString(mapOf("mode" to "FOLDER", "projectId" to projectId, "folderName" to folderName))
        val request = Request.Builder().url("${conn.endpoint}/v1/projects").authorized(token)
            .post(body.toRequestBody(jsonMedia)).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Could not register the selected folder (HTTP ${response.code}).")
            json.decodeFromString<Project>(response.body?.string().orEmpty()).also { database.upsertProject(it) }
        }
    }

    override suspend fun setProjectTrust(projectId: String, trustState: TrustState): Project =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("trustState" to trustState.name))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/trust")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Update trust HTTP ${resp.code}")
                json.decodeFromString<Project>(resp.body?.string().orEmpty()).also { database.upsertProject(it) }
            }
        }

    override suspend fun renameProject(projectId: String, displayName: String): Project =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("displayName" to displayName.trim()))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId")
                .authorized(token)
                .patch(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Rename project HTTP ${resp.code}")
                json.decodeFromString<Project>(resp.body?.string().orEmpty()).also { database.upsertProject(it) }
            }
        }

    override suspend fun searchInFiles(
        projectId: String,
        query: String,
        caseSensitive: Boolean
    ): List<ProjectSearchMatch> = withContext(ioDispatcher) {
        if (query.isEmpty()) return@withContext emptyList()
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/search?q=${enc(query)}&caseSensitive=$caseSensitive")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Search HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean) {
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId?deleteFiles=$deleteCanonicalFiles")
                .authorized(token)
                .delete()
                .build()
            client.newCall(req).execute().close()
            database.deleteProjectMetadata(projectId)
        }
    }

    override suspend fun listFiles(
        projectId: String,
        relativePath: String,
        recursive: Boolean
    ): List<FileEntry> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/files?path=${enc(relativePath)}&recursive=$recursive")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("List files HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun readFile(projectId: String, relativePath: String): FileSnapshot =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/file?path=${enc(relativePath)}")
                .authorized(token)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Read file HTTP ${resp.code}")
                val etag = resp.header("ETag")?.trim('"') ?: ""
                val text = resp.body?.string().orEmpty()
                FileSnapshot(
                    projectId = projectId,
                    relativePath = relativePath,
                    content = text,
                    sizeBytes = text.toByteArray().size.toLong(),
                    revision = etag
                )
            }
        }

    override suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean
    ): FileRevision = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val ifMatch = if (forceOverwrite || expectedRevision.isBlank()) "*" else expectedRevision
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/file?path=${enc(relativePath)}")
            .authorized(token)
            .header("If-Match", ifMatch)
            .put(content.toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 412) {
                val actualRev = resp.header("ETag")?.trim('"') ?: "external"
                throw DevKitException.ConflictRevisionException(relativePath, expectedRevision, actualRev)
            }
            if (!resp.isSuccessful) throw IllegalStateException("Write file HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun performFileAction(projectId: String, action: FileAction) {
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val dto = when (action) {
                is FileAction.CreateFile -> FileActionDto("CREATE_FILE", path = action.relativePath, content = action.initialContent)
                is FileAction.CreateDirectory -> FileActionDto("CREATE_DIR", path = action.relativePath)
                is FileAction.Rename -> FileActionDto("RENAME", path = action.fromRelativePath, toPath = action.toRelativePath)
                is FileAction.Delete -> FileActionDto("DELETE", path = action.relativePath)
            }
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/file-actions")
                .authorized(token)
                .post(json.encodeToString(dto).toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("File action HTTP ${resp.code}")
            }
        }
    }

    override suspend fun gitStatus(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/status")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Git status HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun gitDiff(projectId: String): GitDiff = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/diff")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Git diff HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun gitStageAll(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/stage")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            readGitMutationStatus(resp, "stage")
        }
    }

    override suspend fun gitStageFile(projectId: String, relativePath: String): GitStatus =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("path" to relativePath))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/git/stage")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "stage") }
        }

    override suspend fun gitUnstageFile(projectId: String, relativePath: String): GitStatus =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("path" to relativePath))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/git/unstage")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "unstage") }
        }

    override suspend fun gitDiscardFile(projectId: String, relativePath: String): GitStatus =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("path" to relativePath))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/git/discard")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "discard") }
        }

    override suspend fun gitBranches(projectId: String): GitBranchesInfo = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/branches")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Git branches HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun gitCheckoutBranch(projectId: String, branch: String, create: Boolean): GitStatus =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = """{"branch":${json.encodeToString(branch)},"create":$create}"""
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/git/checkout")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "checkout") }
        }

    override suspend fun gitLog(projectId: String, limit: Int): List<GitCommitSummary> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/log?limit=$limit")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Git log HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun gitPull(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/pull")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "pull") }
    }

    override suspend fun gitPush(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/git/push")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp -> readGitMutationStatus(resp, "push") }
    }

    override suspend fun gitCommit(projectId: String, message: String): GitStatus =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("message" to message))
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/projects/$projectId/git/commit")
                .authorized(token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                readGitMutationStatus(resp, "commit")
            }
        }

    private fun readGitMutationStatus(response: okhttp3.Response, action: String): GitStatus {
        val body = response.body?.string().orEmpty()
        if (response.isSuccessful) return json.decodeFromString(body)
        val message = runCatching {
            json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        error(message ?: "Git $action HTTP ${response.code}")
    }

    override suspend fun projectBuildModel(projectId: String): ProjectBuildModel? = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val request = Request.Builder()
            .url("${conn.endpoint}/v1/projects/$projectId/build-model")
            .authorized(token)
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) json.decodeFromString<ProjectBuildModel>(response.body?.string().orEmpty())
            else null
        }
    }

    override suspend fun startBuild(request: BuildRequest): JobId = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/builds")
            .authorized(token)
            .post(json.encodeToString(request).toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 403) throw DevKitException.UntrustedProjectException(request.projectId)
            if (resp.code == 409) throw DevKitException.BusyBuildLockException("active-bridge-job")
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty()
                val message = runCatching {
                    json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                error(message ?: "Could not start the build (HTTP ${resp.code}).")
            }
            val map = json.decodeFromString<Map<String, String>>(resp.body?.string().orEmpty())
            JobId(map["jobId"] ?: error("Missing jobId"))
        }
    }

    override suspend fun jobStatus(id: JobId): JobSnapshot = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/jobs/${id.value}")
            .authorized(token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Job status HTTP ${resp.code}")
            json.decodeFromString<JobSnapshot>(resp.body?.string().orEmpty()).also {
                database.upsertBuildJob(it)
            }
        }
    }

    override fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = flow {
        val (conn, token, baseClient) = activeConnection()
        val streamClient = baseClient.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/jobs/${id.value}/events?after=$afterSequence")
            .authorized(token)
            .get()
            .build()
        streamClient.newCall(req).execute().use { resp ->
            val reader = resp.body?.charStream()?.buffered() ?: return@use
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.removePrefix("data:").trim()
                if (trimmed.startsWith("{")) {
                    val ev = json.decodeFromString<JobEvent>(trimmed)
                    ev.artifact?.let { cacheArtifact(it) }
                    emit(ev)
                }
                line = reader.readLine()
            }
        }
    }.flowOn(ioDispatcher)

    override suspend fun cancelJob(id: JobId): JobSnapshot = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/jobs/${id.value}/cancel")
            .authorized(token)
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Cancel job HTTP ${resp.code}")
            json.decodeFromString(resp.body?.string().orEmpty())
        }
    }

    override suspend fun listArtifacts(projectId: String?): List<Artifact> = withContext(ioDispatcher) {
        runCatching {
            val (conn, token, client) = activeConnection()
            val q = if (projectId != null) "?projectId=${enc(projectId)}" else ""
            val req = Request.Builder().url("${conn.endpoint}/v1/artifacts$q").authorized(token).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val list = json.decodeFromString<List<Artifact>>(resp.body?.string().orEmpty())
                list.forEach { cacheArtifact(it) }
                list
            }
        }.getOrElse { database.listArtifacts(projectId) }
    }

    private suspend fun cacheArtifact(artifact: Artifact) {
        try {
            database.upsertArtifact(artifact)
        } catch (_: SQLiteConstraintException) {
            // The bridge may retain a build whose parent job is missing from the local cache.
        }
    }

    override suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/artifacts/$artifactId")
                .authorized(token)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Stream artifact HTTP ${resp.code}")
                destinationFile.parentFile?.mkdirs()
                resp.body?.byteStream()?.use { input ->
                    destinationFile.outputStream().use { out -> input.copyTo(out) }
                }
                destinationFile
            }
        }

    override suspend fun listAgents(): List<AgentAdapterInfo> = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder().url("${conn.endpoint}/v1/agents").authorized(token).get().build()
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) error("Agent inventory HTTP ${response.code}")
            json.decodeFromString(response.body?.string().orEmpty())
        }
    }

    override suspend fun installAgent(agentId: AgentId): AgentAdapterInfo =
        error("This agent is not bundled with Narutama.")

    override suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo =
        error("This agent does not support managed authentication in Narutama.")

    override suspend fun listTerminalSessions(projectId: String?): List<TerminalSession> =
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val q = if (projectId != null) "?projectId=${enc(projectId)}" else ""
            val req = Request.Builder().url("${conn.endpoint}/v1/terminals$q").authorized(token).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                json.decodeFromString(resp.body?.string().orEmpty())
            }
        }

    override suspend fun startTerminal(request: TerminalRequest): TerminalId = withContext(ioDispatcher) {
        val (conn, token, client) = activeConnection()
        val req = Request.Builder()
            .url("${conn.endpoint}/v1/terminals")
            .authorized(token)
            .post(json.encodeToString(request).toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 403) throw DevKitException.UntrustedProjectException(request.projectId)
            if (!resp.isSuccessful) throw IllegalStateException("Start terminal HTTP ${resp.code}: ${resp.body?.string()}")
            val map = json.decodeFromString<Map<String, String>>(resp.body?.string().orEmpty())
            TerminalId(map["sessionId"] ?: error("Missing sessionId"))
        }
    }

    override suspend fun stageBuildDiagnostic(session: TerminalId, job: JobId, prompt: String) {
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val body = json.encodeToString(mapOf("jobId" to job.value, "prompt" to prompt))
            val request = Request.Builder().url("${conn.endpoint}/v1/terminals/${session.value}/diagnostic")
                .authorized(token).post(body.toRequestBody(jsonMedia)).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = runCatching {
                        json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    error(message ?: "Could not insert the diagnostic (HTTP ${response.code}).")
                }
            }
        }
    }

    override suspend fun attachTerminal(id: TerminalId): TerminalConnection = withContext(ioDispatcher) {
        val (conn, token, baseClient) = activeConnection()
        val wsClient = baseClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val wsUrl = conn.endpoint.replaceFirst("https://", "wss://") + "/v1/terminals/${id.value}/stream"
        val outputFlow = MutableSharedFlow<ByteArray>(
            replay = 32,
            extraBufferCapacity = 512,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val controlFlow = MutableSharedFlow<String>(replay = 4, extraBufferCapacity = 32)

        val req = Request.Builder()
            .url(wsUrl)
            .authorized(token)
            .build()

        val ws = wsClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val hello = """{"type":"hello","protocol":1,"sessionId":"${id.value}","afterSeq":0}"""
                    webSocket.send(hello)
                    controlFlow.tryEmit("CONNECTED")
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val arr = bytes.toByteArray()
                    // Binary frame protocol: [0x01][8-byte big-endian seq][raw PTY bytes]
                    if (arr.size > 9 && arr[0] == 0x01.toByte()) {
                        outputFlow.tryEmit(arr.copyOfRange(9, arr.size))
                    } else {
                        outputFlow.tryEmit(arr)
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    controlFlow.tryEmit(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    controlFlow.tryEmit("DISCONNECTED:$reason")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    controlFlow.tryEmit("ERROR:${t.message}")
                }
            }
        )

        object : TerminalConnection {
            override val sessionId: TerminalId = id
            override val outputBytes: Flow<ByteArray> = outputFlow
            override val statusEvents: Flow<String> = controlFlow

            override suspend fun sendInput(bytes: ByteArray) {
                val frame = ByteBuffer.allocate(9 + bytes.size)
                    .put(0x00.toByte())
                    .putLong(0L)
                    .put(bytes)
                    .array()
                ws.send(frame.toByteString())
            }

            override suspend fun resize(cols: Int, rows: Int) {
                ws.send("""{"type":"resize","cols":$cols,"rows":$rows}""")
            }

            override fun close() {
                ws.close(1000, "Client detached")
            }
        }
    }

    override suspend fun stopTerminal(id: TerminalId) {
        withContext(ioDispatcher) {
            val (conn, token, client) = activeConnection()
            val req = Request.Builder()
                .url("${conn.endpoint}/v1/terminals/${id.value}/stop")
                .authorized(token)
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().close()
        }
    }
}
