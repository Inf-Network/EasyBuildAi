package cn.infnetwork.easybuildai.storage

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.construction.BuildDatabase
import cn.infnetwork.easybuildai.construction.BuildOperations
import cn.infnetwork.easybuildai.construction.Plan
import cn.infnetwork.easybuildai.construction.Voxel
import cn.infnetwork.easybuildai.session.SessionStore
import org.jetbrains.exposed.sql.Database
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

@EnabledIfEnvironmentVariable(named = "EBAI_TEST_PG_URL", matches = ".+")
class PostgresDatabaseTest {
    @TempDir lateinit var root: Path
    private fun database() = BuildDatabase(Database.connect("jdbc:postgresql://${System.getenv("EBAI_TEST_PG_URL")}", user = "ebai_test", password = ""))
    @Test fun `postgres transaction retry checkpoint and restart preserve identity`() {
        val sessionId: UUID
        val request = UUID.randomUUID()
        val actor = UUID.randomUUID()
        var receipt = ""
        SessionStore(root.resolve("sessions.properties"), database()).use { store ->
            val session = assertNotNull(store.create(actor, UUID.randomUUID(), UUID.randomUUID(), BuildRegion(0, 0, 0, 31, 15, 23)))
            sessionId = session.id
            val operations = BuildOperations(store)
            val plan = Plan(UUID.randomUUID(), sessionId, listOf(Voxel(0, 0, 0, "minecraft:stone")), 1)
            receipt = operations.retry(actor, sessionId, "plan", request, "digest") { operations.plan(plan) }.toString()
            assertFailsWith<IllegalStateException> {
                store.db.transaction { store.save(session.copy(name = "must rollback")); error("rollback") }
            }
            assertEquals("未命名建筑", store.find(sessionId)?.name)
            operations.commit(session, actor, "postgres checkpoint")
        }
        SessionStore(root.resolve("sessions.properties"), database()).use { store ->
            val operations = BuildOperations(store)
            assertNotNull(store.find(sessionId))
            assertEquals(receipt, operations.retry(actor, sessionId, "plan", request, "digest") { error("duplicate") }.toString())
            assertEquals(1, operations.history(sessionId).size)
            store.db.transaction { operations.delete(sessionId, "test") }
            assertNull(store.find(sessionId))
            assertTrue(operations.history(sessionId).isEmpty())
        }
    }
}
