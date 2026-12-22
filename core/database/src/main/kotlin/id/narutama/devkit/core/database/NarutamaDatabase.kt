package id.narutama.devkit.core.database

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.TrustState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

data class RuntimeConnectionRecord(
    val id: String,
    val backendType: String,
    val endpoint: String,
    val fingerprintSha256: String,
    val protocolVersion: Int,
    val lastSeenEpochMs: Long,
    val status: String
)

data class EditorDraftRecord(
    val id: String,
    val projectId: String,
    val relativePath: String,
    val baseRevision: String,
    val draftContent: String,
    val updatedAtEpochMs: Long
)

/**
 * Local metadata persistence implementing all 10 schema tables, foreign keys, and indices
 * specified in architecture.md §13. Zero plaintext credentials or tokens are stored here.
 */
class NarutamaDatabase(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, SCHEMA_VERSION) {

    internal data class Migration(
        val fromVersion: Int,
        val toVersion: Int,
        val statements: List<String>
    )

    companion object {
        const val DATABASE_NAME = "narutama_devkit.db"
        const val SCHEMA_VERSION = 2

        internal val MIGRATIONS: List<Migration> = listOf(
            Migration(
                fromVersion = 1,
                toVersion = 2,
                statements = listOf(
                    "CREATE INDEX IF NOT EXISTS idx_artifacts_project_created ON artifacts(project_id, created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_editor_drafts_project_path ON editor_drafts(project_id, relative_path)"
                )
            )
        )

        internal fun migrationStatements(oldVersion: Int, newVersion: Int): List<String> {
            val sql = mutableListOf<String>()
            var current = oldVersion
            while (current < newVersion) {
                val next = MIGRATIONS.firstOrNull { it.fromVersion == current }
                    ?: error("Missing NarutamaDatabase migration from version $current to $newVersion")
                sql += next.statements
                current = next.toVersion
            }
            return sql
        }
    }

    private val invalidations = MutableSharedFlow<String>(extraBufferCapacity = 32)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE runtime_connections (
                id TEXT PRIMARY KEY,
                backend_type TEXT NOT NULL,
                endpoint TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                protocol_version INTEGER NOT NULL,
                last_seen INTEGER NOT NULL,
                status TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE projects (
                id TEXT PRIMARY KEY,
                runtime_id TEXT NOT NULL,
                display_name TEXT NOT NULL,
                package_name TEXT NOT NULL,
                relative_root_id TEXT NOT NULL,
                template_id TEXT NOT NULL,
                profile_id TEXT NOT NULL,
                trust_state TEXT NOT NULL,
                git_branch TEXT NOT NULL,
                remote_url TEXT,
                created_at INTEGER NOT NULL,
                last_opened_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_projects_last_opened ON projects(last_opened_at DESC)")

        db.execSQL(
            """
            CREATE TABLE toolchain_profiles (
                id TEXT PRIMARY KEY,
                manifest_version INTEGER NOT NULL,
                jdk TEXT NOT NULL,
                gradle TEXT NOT NULL,
                agp TEXT NOT NULL,
                sdk INTEGER NOT NULL,
                build_tools TEXT NOT NULL,
                aapt2_version TEXT NOT NULL,
                verification_state TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE installed_components (
                id TEXT PRIMARY KEY,
                runtime_id TEXT NOT NULL,
                type TEXT NOT NULL,
                version TEXT NOT NULL,
                manifest_digest TEXT NOT NULL,
                state TEXT NOT NULL,
                last_doctor_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE agent_installations (
                id TEXT PRIMARY KEY,
                runtime_id TEXT NOT NULL,
                agent_id TEXT NOT NULL,
                adapter_id TEXT NOT NULL,
                version TEXT NOT NULL,
                capability_json TEXT NOT NULL,
                status TEXT NOT NULL,
                auth_state TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE build_jobs (
                id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
                profile_id TEXT NOT NULL,
                task TEXT NOT NULL,
                command_argv TEXT NOT NULL,
                status TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                finished_at INTEGER,
                exit_code INTEGER,
                last_seq INTEGER NOT NULL,
                error_code TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_jobs_project_started ON build_jobs(project_id, started_at DESC)")

        db.execSQL(
            """
            CREATE TABLE artifacts (
                id TEXT PRIMARY KEY,
                job_id TEXT NOT NULL REFERENCES build_jobs(id) ON DELETE CASCADE,
                project_id TEXT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
                variant TEXT NOT NULL,
                type TEXT NOT NULL,
                file_name TEXT NOT NULL,
                relative_ref TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                verification_state INTEGER NOT NULL,
                reused INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_artifacts_project_created ON artifacts(project_id, created_at DESC)")
        db.execSQL(
            """
            CREATE TABLE terminal_sessions (
                id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
                agent_id TEXT NOT NULL,
                runtime_session_id TEXT NOT NULL,
                status TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                last_attached_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_sessions_project_status ON terminal_sessions(project_id, status)")

        db.execSQL(
            """
            CREATE TABLE editor_drafts (
                id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
                relative_path TEXT NOT NULL,
                base_revision TEXT NOT NULL,
                draft_content TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_editor_drafts_project_path ON editor_drafts(project_id, relative_path)")
        db.execSQL(
            """
            CREATE TABLE doctor_checks (
                id TEXT PRIMARY KEY,
                runtime_id TEXT NOT NULL,
                component_id TEXT NOT NULL,
                status TEXT NOT NULL,
                sanitized_message TEXT NOT NULL,
                checked_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        val statements = migrationStatements(oldVersion, newVersion)
        if (statements.isEmpty()) return
        db.transaction(exclusive = true) {
            statements.forEach { execSQL(it) }
        }
    }

    /**
     * Reconciles stale jobs after process death without auto-restarting commands (architecture.md §14).
     */
    suspend fun reconcileStaleJobsOnStartup() = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("status", JobStatus.INTERRUPTED.name)
            put("finished_at", System.currentTimeMillis())
        }
        writableDatabase.update(
            "build_jobs",
            cv,
            "status IN (?, ?, ?)",
            arrayOf(JobStatus.QUEUED.name, JobStatus.RUNNING.name, JobStatus.CANCELLING.name)
        )
        invalidations.tryEmit("build_jobs")
    }

    suspend fun upsertProject(project: Project) = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("id", project.id)
            put("runtime_id", project.runtimeId)
            put("display_name", project.displayName)
            put("package_name", project.packageName)
            put("relative_root_id", project.relativeRootId)
            put("template_id", project.templateId)
            put("profile_id", project.profileId)
            put("trust_state", project.trustState.name)
            put("git_branch", project.gitBranch)
            put("remote_url", project.remoteUrl?.let { SecretRedactor.redact(it) })
            put("created_at", project.createdAtEpochMs)
            put("last_opened_at", project.lastOpenedAtEpochMs)
        }
        upsertWithoutReplacing("projects", project.id, cv)
        invalidations.tryEmit("projects")
    }

    suspend fun deleteProjectMetadata(projectId: String) = withContext(ioDispatcher) {
        writableDatabase.delete("projects", "id = ?", arrayOf(projectId))
        invalidations.tryEmit("projects")
    }

    suspend fun listProjects(): List<Project> = withContext(ioDispatcher) {
        val out = mutableListOf<Project>()
        readableDatabase.rawQuery("SELECT * FROM projects ORDER BY last_opened_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out += Project(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    runtimeId = c.getString(c.getColumnIndexOrThrow("runtime_id")),
                    displayName = c.getString(c.getColumnIndexOrThrow("display_name")),
                    packageName = c.getString(c.getColumnIndexOrThrow("package_name")),
                    relativeRootId = c.getString(c.getColumnIndexOrThrow("relative_root_id")),
                    templateId = c.getString(c.getColumnIndexOrThrow("template_id")),
                    profileId = c.getString(c.getColumnIndexOrThrow("profile_id")),
                    trustState = runCatching {
                        TrustState.valueOf(c.getString(c.getColumnIndexOrThrow("trust_state")))
                    }.getOrDefault(TrustState.UNTRUSTED_READ_ONLY),
                    gitBranch = c.getString(c.getColumnIndexOrThrow("git_branch")),
                    remoteUrl = c.getString(c.getColumnIndexOrThrow("remote_url")),
                    createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at")),
                    lastOpenedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("last_opened_at"))
                )
            }
        }
        out
    }

    fun observeProjects(): Flow<List<Project>> = flow {
        invalidations.onStart { emit("projects") }.collect { table ->
            if (table == "projects") emit(listProjects())
        }
    }.flowOn(ioDispatcher)

    suspend fun upsertBuildJob(job: JobSnapshot, errorCode: String? = null) = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("id", job.id.value)
            put("project_id", job.projectId)
            put("profile_id", job.profileId)
            put("task", job.task.name)
            put("command_argv", job.commandArgv.joinToString(" "))
            put("status", job.status.name)
            put("started_at", job.startedAtEpochMs)
            if (job.finishedAtEpochMs != null) put("finished_at", job.finishedAtEpochMs) else putNull("finished_at")
            if (job.exitCode != null) put("exit_code", job.exitCode) else putNull("exit_code")
            put("last_seq", job.lastSeq)
            put("error_code", errorCode)
        }
        upsertWithoutReplacing("build_jobs", job.id.value, cv)
        invalidations.tryEmit("build_jobs")
    }

    suspend fun upsertArtifact(artifact: Artifact) = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("id", artifact.id)
            put("job_id", artifact.jobId)
            put("project_id", artifact.projectId)
            put("variant", artifact.variant)
            put("type", artifact.type)
            put("file_name", artifact.fileName)
            put("relative_ref", artifact.relativeRef)
            put("size_bytes", artifact.sizeBytes)
            put("sha256", artifact.sha256)
            put("verification_state", if (artifact.signatureVerified) 1 else 0)
            put("reused", if (artifact.reusedFromUpToDate) 1 else 0)
            put("created_at", artifact.createdAtEpochMs)
        }
        writableDatabase.insertWithOnConflict("artifacts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        invalidations.tryEmit("artifacts")
    }

    private fun upsertWithoutReplacing(table: String, id: String, values: ContentValues) {
        writableDatabase.transaction(exclusive = false) {
            if (update(table, values, "id = ?", arrayOf(id)) == 0) {
                insertOrThrow(table, null, values)
            }
        }
    }

    suspend fun listArtifacts(projectId: String? = null): List<Artifact> = withContext(ioDispatcher) {
        val out = mutableListOf<Artifact>()
        val sql = if (projectId != null) {
            "SELECT * FROM artifacts WHERE project_id = ? ORDER BY created_at DESC"
        } else {
            "SELECT * FROM artifacts ORDER BY created_at DESC"
        }
        val args = if (projectId != null) arrayOf(projectId) else null
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += Artifact(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    jobId = c.getString(c.getColumnIndexOrThrow("job_id")),
                    projectId = c.getString(c.getColumnIndexOrThrow("project_id")),
                    variant = c.getString(c.getColumnIndexOrThrow("variant")),
                    type = c.getString(c.getColumnIndexOrThrow("type")),
                    fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
                    relativeRef = c.getString(c.getColumnIndexOrThrow("relative_ref")),
                    sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
                    sha256 = c.getString(c.getColumnIndexOrThrow("sha256")),
                    signatureVerified = c.getInt(c.getColumnIndexOrThrow("verification_state")) == 1,
                    reusedFromUpToDate = c.getInt(c.getColumnIndexOrThrow("reused")) == 1,
                    createdAtEpochMs = c.getLong(c.getColumnIndexOrThrow("created_at"))
                )
            }
        }
        out
    }

    suspend fun upsertRuntimeConnection(record: RuntimeConnectionRecord) = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("id", record.id)
            put("backend_type", record.backendType)
            put("endpoint", record.endpoint)
            put("fingerprint", record.fingerprintSha256)
            put("protocol_version", record.protocolVersion)
            put("last_seen", record.lastSeenEpochMs)
            put("status", record.status)
        }
        writableDatabase.insertWithOnConflict("runtime_connections", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        invalidations.tryEmit("runtime_connections")
    }

    suspend fun getLatestRuntimeConnection(): RuntimeConnectionRecord? = withContext(ioDispatcher) {
        readableDatabase.rawQuery("SELECT * FROM runtime_connections ORDER BY last_seen DESC LIMIT 1", null).use { c ->
            if (!c.moveToFirst()) return@withContext null
            RuntimeConnectionRecord(
                id = c.getString(c.getColumnIndexOrThrow("id")),
                backendType = c.getString(c.getColumnIndexOrThrow("backend_type")),
                endpoint = c.getString(c.getColumnIndexOrThrow("endpoint")),
                fingerprintSha256 = c.getString(c.getColumnIndexOrThrow("fingerprint")),
                protocolVersion = c.getInt(c.getColumnIndexOrThrow("protocol_version")),
                lastSeenEpochMs = c.getLong(c.getColumnIndexOrThrow("last_seen")),
                status = c.getString(c.getColumnIndexOrThrow("status"))
            )
        }
    }

    suspend fun clearRuntimeConnections() = withContext(ioDispatcher) {
        writableDatabase.delete("runtime_connections", null, null)
        invalidations.tryEmit("runtime_connections")
    }

    suspend fun saveEditorDraft(draft: EditorDraftRecord) = withContext(ioDispatcher) {
        val cv = ContentValues().apply {
            put("id", draft.id)
            put("project_id", draft.projectId)
            put("relative_path", draft.relativePath)
            put("base_revision", draft.baseRevision)
            put("draft_content", draft.draftContent)
            put("updated_at", draft.updatedAtEpochMs)
        }
        writableDatabase.insertWithOnConflict("editor_drafts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun readEditorDraft(projectId: String, relativePath: String): EditorDraftRecord? = withContext(ioDispatcher) {
        val args = arrayOf(projectId, relativePath)
        val db = readableDatabase
        val key = db.rawQuery(
            "SELECT id, base_revision, updated_at, length(CAST(draft_content AS BLOB)) FROM editor_drafts " +
                "WHERE project_id = ? AND relative_path = ?",
            args
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@withContext null
            EditorDraftRecord(cursor.getString(0), projectId, relativePath, cursor.getString(1), "", cursor.getLong(2)) to
                cursor.getInt(3)
        }
        val content = java.io.ByteArrayOutputStream().apply {
            // Keep each cursor row within CursorWindow limits even for a large edited file.
            for (start in 1..key.second step 131_072) {
                db.rawQuery(
                    "SELECT substr(CAST(draft_content AS BLOB), ?, 131072) FROM editor_drafts " +
                        "WHERE project_id = ? AND relative_path = ?",
                    arrayOf(start.toString(), *args)
                ).use { cursor -> if (cursor.moveToFirst()) write(cursor.getBlob(0)) }
            }
        }.toByteArray().toString(Charsets.UTF_8)
        key.first.copy(draftContent = content)
    }

    suspend fun clearEditorDraft(projectId: String, relativePath: String) = withContext(ioDispatcher) {
        writableDatabase.delete(
            "editor_drafts",
            "project_id = ? AND relative_path = ?",
            arrayOf(projectId, relativePath)
        )
    }
}
