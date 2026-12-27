package com.mobileagent.core.data.local

import androidx.room.EntityInsertionAdapter
import androidx.room.EntityUpsertionAdapter
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards against the SQLite/Room pitfall where `@Insert(onConflict = REPLACE)` on a parent table
 * executes `DELETE + INSERT`, silently triggering `ON DELETE CASCADE` and wiping child rows
 * (`execution_steps`, `messages`, `mcp_tools`).
 *
 * Inspects the KSP-generated `*_Impl` DAO classes to verify they use `EntityUpsertionAdapter`
 * (`INSERT` + `UPDATE`) instead of `EntityInsertionAdapter` (`INSERT OR REPLACE`).
 */
class DaoCascadeSafetyTest {

    @Test
    fun `parent DAO implementations with CASCADE children must use EntityUpsertionAdapter`() {
        val parentDaoImplNames = listOf(
            "com.mobileagent.core.data.local.SessionDao_Impl",
            "com.mobileagent.core.data.local.ExecutionRunDao_Impl",
            "com.mobileagent.core.data.local.McpServerDao_Impl",
        )
        for (implName in parentDaoImplNames) {
            val implClass = Class.forName(implName)
            val fieldTypes = implClass.declaredFields.map { it.type }
            assertTrue(
                "$implName must use EntityUpsertionAdapter (@Upsert) to avoid CASCADE deletes",
                fieldTypes.any { it == EntityUpsertionAdapter::class.java },
            )
            assertTrue(
                "$implName must not declare a standalone EntityInsertionAdapter (@Insert REPLACE)",
                fieldTypes.none { it == EntityInsertionAdapter::class.java },
            )
        }
    }

    @Test
    fun `room schema json is exported for migration verification`() {
        val schemaFile = java.io.File(
            "schemas/com.mobileagent.core.data.local.MobileAgentDatabase/2.json",
        )
        assertTrue(
            "Expected exported Room schema file at ${schemaFile.absolutePath}",
            schemaFile.isFile && schemaFile.length() > 0L,
        )
    }
}
