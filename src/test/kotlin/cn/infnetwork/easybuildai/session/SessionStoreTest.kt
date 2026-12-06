package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionStoreTest {
    @TempDir lateinit var directory: Path
    private val player = UUID.randomUUID()
    private val server = UUID.randomUUID()
    private val world = UUID.randomUUID()
    private val region = BuildRegion(-20, -10, 4, 11, 5, 27)

    @Test fun `session survives restart with UUID identity and original negative coordinates`() {
        val path = directory.resolve("sessions.properties")
        val store = SessionStore(path)
        val session = assertNotNull(store.create(player, server, world, region))
        val restored = SessionStore(path)
        assertEquals(session, restored.find(session.id))
        assertTrue(restored.conflicts(world, region))
        assertNull(restored.create(player, server, world, region))
        assertTrue(Files.exists(directory.resolve("sessions.properties.db")))
        val prompt = session.prompt("https://build.example.net/ebai")
        assertTrue(prompt.contains("@infnetwork/easybuildai-mcp"))
        assertTrue(session.resumePrompt("https://build.example.net/ebai", "尚无任务").contains("@infnetwork/easybuildai-mcp"))
        assertTrue(prompt.contains("https://build.example.net/ebai"))
        assertTrue(prompt.contains(session.id.toString()))
        assertTrue(prompt.contains("施工完成后请告知我。"))
        assertTrue(prompt.contains("MCP 的 status 工具"))
        assertFalse(prompt.contains("(31, 15, 23)"))
        assertFalse(prompt.contains("read_heightmap"))
        assertFalse(prompt.contains("read_blocks"))
    }

    @Test fun `interim trash records load as closed without changing history or holding the region`() {
        val path = directory.resolve("sessions.properties")
        val original = SessionStore(path).use { store ->
            val session = assertNotNull(store.create(player, server, world, region))
            val operations = cn.infnetwork.easybuildai.construction.BuildOperations(store)
            operations.commit(session, player, "保留的版本")
            assertNotNull(store.find(session.id)).copy(state = "DELETED").also(store::save)
        }
        SessionStore(path).use { store ->
            val restored = assertNotNull(store.find(original.id))
            assertEquals(original.copy(state = "CLOSED"), restored)
            assertFalse(store.conflicts(world, region))
            val operations = cn.infnetwork.easybuildai.construction.BuildOperations(store)
            assertEquals("保留的版本", operations.history(original.id).single().message)
            assertEquals("ACTIVE", operations.reopen(restored).state)
        }
    }

    @Test fun `recovery filters identity and lifecycle without refreshing activity`() {
        SessionStore(directory.resolve("filter.properties")).use { store ->
            val session = assertNotNull(store.create(player, server, world, region))
            val other = session.copy(id = UUID.randomUUID(), player = UUID.randomUUID())
            val closed = session.copy(id = UUID.randomUUID(), state = "CLOSED")
            val foreign = session.copy(id = UUID.randomUUID(), server = UUID.randomUUID())
            listOf(other, closed, foreign).forEach(store::save)
            val operations = cn.infnetwork.easybuildai.construction.BuildOperations(store)
            val listed = operations.listSessions(player, server).getAsJsonArray("sessions")
            assertEquals(1, listed.size())
            assertEquals(session.id.toString(), listed[0].asJsonObject.get("id").asString)
            assertFailsWith<IllegalArgumentException> { operations.resume(player, other.id) }
            assertFailsWith<IllegalArgumentException> { operations.resume(player, closed.id) }
            operations.setRequirement(player, session.id, "保存的需求")
            val recovered = operations.resume(player, session.id)
            assertEquals(31, recovered.getAsJsonObject("relative_bounds").getAsJsonArray("max")[0].asInt)
            assertFailsWith<IllegalArgumentException> { operations.setRequirement(player, session.id, "x".repeat(16001)) }
            assertFailsWith<IllegalArgumentException> { operations.setRequirement(player, other.id, "不能覆盖") }
            assertEquals(session.activity, store.find(session.id)?.activity)
            assertEquals("保存的需求", store.find(session.id)?.requirement)
            assertTrue(operations.tasks(session.id).isEmpty())
        }
    }

    @Test fun `recovery retains explicitly saved requirement and original prompt identity`() {
        val path = directory.resolve("recovery.properties")
        val original = SessionStore(path).use { store ->
            val session = assertNotNull(store.create(player, server, world, region))
            assertNull(session.requirement)
            session.copy(requirement = "石头小屋，保留门前树木").also(store::save)
        }
        SessionStore(path).use { store ->
            val restored = assertNotNull(store.find(original.id))
            assertEquals(original, restored)
            val prompt = restored.resumePrompt("https://new.example/ebai", "RUNNING 4/12")
            assertTrue(prompt.contains(original.id.toString()))
            assertTrue(prompt.contains("https://new.example/ebai"))
            assertTrue(prompt.contains("MCP 的 status 工具"))
            assertTrue(prompt.contains("use_session（mode=resume）"))
            assertFalse(prompt.contains("(31, 15, 23)"))
            assertTrue(prompt.contains("RUNNING 4/12"))
            assertTrue(prompt.contains("避免重复施工"))
        }
    }

    @Test fun `expansion preserves the origin and two approved regions across restart`() {
        val path = directory.resolve("expand.properties")
        val expanded = SessionStore(path).use { store ->
            val original = assertNotNull(store.create(player, server, world, BuildRegion(15, 80, 0, 16, 82, 0)))
            val operations = cn.infnetwork.easybuildai.construction.BuildOperations(store)
            val detached = BuildRegion(19, 80, 0, 20, 82, 0)
            val additions = operations.prepareExpansion(original, listOf(detached))
            val first = operations.expand(original, additions)
            val west = ExpansionDirection.WEST.slabs(first.areas, 1)
            val result = operations.expand(first, west)
            assertEquals(original.region, result.region)
            assertTrue(result.containsRelative(-1, 0, 0))
            assertTrue(result.containsRelative(4, 0, 0))
            assertFalse(result.containsRelative(2, 0, 0))
            assertFalse(BuildRegion(14, 80, 0, 19, 80, 0).coveredBy(result.areas))
            assertTrue(BuildRegion(14, 80, 0, 16, 80, 0).coveredBy(result.areas))
            assertTrue(store.conflicts(world, detached))
            assertNotNull(store.create(player, server, world, BuildRegion(17, 80, 0, 18, 82, 0)))
            assertFailsWith<IllegalArgumentException> {
                operations.expand(result, listOf(BuildRegion(16, 80, 0, 18, 82, 0)))
            }
            assertFailsWith<IllegalArgumentException> { operations.expand(original, west) }
            result
        }
        SessionStore(path).use { store ->
            assertEquals(expanded, store.find(expanded.id))
        }
    }

    @Test fun `inclusive contact conflicts but adjacent block and other world do not`() {
        val store = SessionStore(directory.resolve("sessions.properties"))
        assertNotNull(store.create(player, server, world, region))
        assertTrue(store.conflicts(world, BuildRegion(11, 5, 27, 12, 6, 28)))
        assertFalse(store.conflicts(world, BuildRegion(12, -10, 4, 13, 5, 27)))
        assertFalse(store.conflicts(UUID.randomUUID(), region))
    }

    @Test fun `concurrent overlapping approvals create exactly one persisted session`() {
        val store = SessionStore(directory.resolve("sessions.properties"))
        val barrier = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val tasks = (1..2).map {
                executor.submit<BuildSession?> {
                    barrier.await(2, TimeUnit.SECONDS)
                    store.create(player, server, world, region)
                }
            }
            val results = tasks.map { it.get(3, TimeUnit.SECONDS) }.filterNotNull()
            assertEquals(1, results.size)
            assertEquals(results.single(), SessionStore(directory.resolve("sessions.properties")).find(results.single().id))
        } finally { executor.shutdownNow() }
    }

    @Test fun `persistence failure does not reserve region`() {
        val store = SessionStore(directory.resolve("sessions.properties"))
        val session = BuildSession(UUID.randomUUID(), player, server, world, region)
        assertFailsWith<IllegalStateException> {
            store.db.transaction { store.save(session); error("Simulated storage transaction failure") }
        }
        assertFalse(store.conflicts(world, region))
    }

    @Test fun `P2 properties migrate once and renamed closed sessions survive restart`() {
        val path = directory.resolve("sessions.properties")
        val id = UUID.randomUUID()
        Files.writeString(path, "version=1\n$id=$player,$server,$world,-20,-10,4,11,5,27\n")
        SessionStore(path).use { store ->
            val migrated = assertNotNull(store.find(id))
            assertEquals(region, migrated.region)
            store.save(migrated.copy(name = "我的城堡", state = "CLOSED"))
        }
        assertTrue(Files.exists(path))
        Files.writeString(path, "a changed legacy backup is never imported twice")
        SessionStore(path).use { store ->
            assertEquals("我的城堡", store.find(id)?.name)
            assertEquals("CLOSED", store.find(id)?.state)
            assertFalse(store.conflicts(world, region))
        }
    }

    @Test fun `corrupt storage fails closed rather than forgetting occupied regions`() {
        val path = directory.resolve("sessions.properties")
        Files.writeString(path, "version=1\n${UUID.randomUUID()}=broken\n")
        assertFailsWith<IllegalArgumentException> { SessionStore(path) }
    }
}
