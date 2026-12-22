package id.narutama.devkit.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarutamaDatabaseMigrationTest {

    @Test
    fun `migration from v1 to v2 creates missing performance indices`() {
        val statements = NarutamaDatabase.migrationStatements(1, NarutamaDatabase.SCHEMA_VERSION)
        assertEquals(2, statements.size)
        assertTrue(statements.any { it.contains("idx_artifacts_project_created") })
        assertTrue(statements.any { it.contains("idx_editor_drafts_project_path") })
    }

    @Test
    fun `migration with same version returns empty statements`() {
        val statements = NarutamaDatabase.migrationStatements(
            NarutamaDatabase.SCHEMA_VERSION,
            NarutamaDatabase.SCHEMA_VERSION
        )
        assertTrue(statements.isEmpty())
    }
}
