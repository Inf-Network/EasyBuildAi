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
        assertTrue(prompt.contains("https://build.example.net/ebai"))
        assertTrue(prompt.contains(session.id.toString()))
        assertTrue(prompt.contains("由我在游戏内运行 /ebai finish"))
        assertTrue(prompt.contains("(0, 0, 0) 到 (31, 15, 23)，包含两个端点"))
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
