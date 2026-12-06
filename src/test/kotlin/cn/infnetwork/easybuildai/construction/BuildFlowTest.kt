package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.SessionStore
import com.google.gson.JsonParser
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.test.*

class BuildFlowTest {
    @TempDir lateinit var root: Path
    private val actor = UUID.randomUUID()
    private fun store() = SessionStore(root.resolve("sessions.properties"))
    private fun session(s: SessionStore) = assertNotNull(s.create(actor, UUID.randomUUID(), UUID.randomUUID(), BuildRegion(0, 0, 0, 31, 15, 23)))
    private class FakeWorld : WorldAccess {
        val blocks = mutableMapOf<String, String>()
        var tile: String? = null
        var writes = 0
        var failAfter = Int.MAX_VALUE
        override fun canonical(state: String): String { require(state in setOf("minecraft:stone", "minecraft:air", "minecraft:dirt")); return state }
        override fun validate(session: BuildSession) = Unit
        override fun read(session: BuildSession, block: Voxel) = ObservedBlock(blocks[block.key()] ?: "minecraft:air", block.key() == tile)
        override fun write(session: BuildSession, block: Voxel, state: String) {
            check(writes < failAfter) { "simulated interruption" }
            blocks[block.key()] = state; writes++
        }
        override fun release() = Unit
    }
    private fun engine(s: SessionStore, world: FakeWorld) = BuildEngine(s, world, Executor { it.run() },
        { _, _ -> CompletableFuture.completedFuture(Unit) }, 1, 100000000)
    private fun drain(e: BuildEngine, s: SessionStore) {
        repeat(500) { e.tick() }
        assertFalse(s.db.list("task", BuildTask::class.java).any { it.busy() })
    }
    private fun plan(s: SessionStore, session: BuildSession, vararg blocks: Voxel): Plan {
        val plan = Plan(UUID.randomUUID(), session.id, blocks.toList(), 1)
        BuildOperations(s).plan(plan)
        return plan
    }
    @Test fun `preflight rejects whole task with zero writes when later target has tile entity`() {
        store().use { s ->
            val session = session(s); val world = FakeWorld(); world.tile = "1,0,0"
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"), Voxel(1, 0, 0, "minecraft:dirt"))
            BuildOperations(s).execute(session, actor, p.id)
            engine(s, world).use { drain(it, s) }
            assertEquals(0, world.writes)
            assertEquals("FAILED", BuildOperations(s).tasks(session.id).single().state)
        }
    }
    @Test fun `finish stops later batches retains written blocks and releases region`() {
        store().use { s ->
            val session = session(s); val world = FakeWorld(); val ops = BuildOperations(s)
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"), Voxel(1, 0, 0, "minecraft:dirt"))
            ops.execute(session, actor, p.id)
            engine(s, world).use { e ->
                while (world.writes == 0) e.tick()
                ops.finish(actor, session.id)
                drain(e, s)
            }
            assertEquals(1, world.writes)
            assertEquals("minecraft:stone", world.blocks["0,0,0"])
            assertEquals("CLOSED", s.find(session.id)?.state)
            assertFalse(s.conflicts(session.world, session.region))
            assertFailsWith<IllegalArgumentException> { ops.plan(p) }
            assertEquals("CLOSED", ops.finish(actor, session.id))
        }
    }
    @Test fun `late approval cannot restart a stopped task after reopen`() {
        store().use { s ->
            val session = session(s)
            val ops = BuildOperations(s)
            val world = FakeWorld()
            val approval = CompletableFuture<Unit>()
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"))
            ops.execute(session, actor, p.id)
            BuildEngine(s, world, Executor { it.run() }, { _, _ -> approval }, 1, 100000000).use { e ->
                e.tick()
                assertFailsWith<IllegalArgumentException> { ops.finish(UUID.randomUUID(), session.id) }
                assertEquals("CLOSED", ops.finish(actor, session.id))
                val closed = assertNotNull(s.find(session.id))
                val occupant = assertNotNull(s.create(actor, session.server, session.world, session.region))
                assertFailsWith<IllegalArgumentException> { ops.reopen(closed) }
                ops.finish(actor, occupant.id)
                assertEquals("ACTIVE", ops.reopen(closed).state)
                approval.complete(Unit)
                drain(e, s)
                assertEquals("STOPPED", ops.tasks(session.id).single().state)
                assertEquals(0, world.writes)
            }
        }
    }
    @Test fun `durable request receipt and plan acceptance prevent duplicate enqueue across restart`() {
        val id: UUID
        val request = UUID.randomUUID()
        var accepted = ""
        store().use { s ->
            val session = session(s); id = session.id
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone")); val ops = BuildOperations(s)
            accepted = ops.retry(actor, id, "execute", request, "digest") { ops.execute(session, actor, p.id) }.toString()
            assertEquals(accepted, ops.execute(session, actor, p.id).toString())
        }
        store().use { s ->
            val ops = BuildOperations(s)
            assertEquals(accepted, ops.retry(actor, id, "execute", request, "digest") { error("must not repeat") }.toString())
            assertEquals(1, ops.tasks(id).size)
            assertFailsWith<IllegalArgumentException> { ops.retry(actor, id, "execute", request, "different") { error("must reject") } }
        }
    }
    @Test fun `checkpoint restoration removes later positions and preserves human changes`() {
        store().use { s ->
            val session = session(s); val world = FakeWorld(); val ops = BuildOperations(s)
            engine(s, world).use { e ->
                val a = plan(s, session, Voxel(0, 0, 0, "minecraft:stone")); ops.execute(session, actor, a.id); drain(e, s)
                val first = UUID.fromString(ops.commit(session, actor, "first").get("commit_id").asString)
                val b = plan(s, session, Voxel(0, 0, 0, "minecraft:dirt"), Voxel(1, 0, 0, "minecraft:stone"), Voxel(2, 0, 0, "minecraft:stone"))
                ops.execute(session, actor, b.id); drain(e, s)
                ops.commit(session, actor, "second")
                val tasksBefore = ops.tasks(session.id)
                val stateBefore = s.find(session.id)
                val (_, changes) = ops.previewRestore(actor, session.id, first)
                assertEquals("minecraft:stone", changes.single { it.block.x == 0 }.after)
                assertEquals("minecraft:air", changes.single { it.block.x == 1 }.after)
                assertEquals(tasksBefore, ops.tasks(session.id))
                assertEquals(stateBefore, s.find(session.id))
                assertEquals("minecraft:dirt", world.blocks["0,0,0"])
                assertFailsWith<IllegalArgumentException> { ops.previewRestore(UUID.randomUUID(), session.id, first) }
                world.blocks["2,0,0"] = "minecraft:dirt"
                ops.restore(session, actor, first); drain(e, s)
                assertEquals("minecraft:stone", world.blocks["0,0,0"])
                assertEquals("minecraft:air", world.blocks["1,0,0"])
                assertEquals("minecraft:dirt", world.blocks["2,0,0"])
                assertEquals(1, ops.tasks(session.id).last().conflicts)
                assertEquals(2, ops.history(session.id).size)
                assertFailsWith<IllegalArgumentException> { ops.access(UUID.randomUUID(), session.id) }
                assertEquals(session.id, ops.access(UUID.randomUUID(), session.id, true).id)
            }
        }
    }
    @Test fun `checkpoint identities and retry receipts survive restart before restoring an older version`() {
        val world = FakeWorld()
        val sessionId: UUID
        val first: UUID
        val second: UUID
        val commitRequest = UUID.randomUUID()
        val restoreRequest = UUID.randomUUID()
        val restoreReceipt: String
        store().use { s ->
            val session = session(s); sessionId = session.id; val ops = BuildOperations(s)
            engine(s, world).use { e ->
                val a = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"))
                ops.execute(session, actor, a.id); drain(e, s)
                first = UUID.fromString(ops.commit(session, actor, "first").get("commit_id").asString)
                val b = plan(s, session, Voxel(0, 0, 0, "minecraft:dirt"),
                    Voxel(1, 0, 0, "minecraft:stone"), Voxel(2, 0, 0, "minecraft:stone"))
                ops.execute(session, actor, b.id); drain(e, s)
                second = UUID.fromString(ops.retry(actor, sessionId, "commit", commitRequest, "second") {
                    ops.commit(session, actor, "second")
                }.get("commit_id").asString)
            }
            ops.finish(actor, session.id)
        }
        store().use { s ->
            val ops = BuildOperations(s); val session = assertNotNull(s.find(sessionId))
            assertEquals("CLOSED", session.state)
            assertEquals(listOf(first, second), ops.history(sessionId).map { it.id })
            assertEquals(first, ops.history(sessionId).last().parent)
            assertEquals(second.toString(), ops.retry(actor, sessionId, "commit", commitRequest, "second") {
                error("must not create another checkpoint")
            }.get("commit_id").asString)
            world.blocks["2,0,0"] = "minecraft:dirt"
            restoreReceipt = ops.retry(actor, sessionId, "restore", restoreRequest, first.toString()) {
                ops.restore(session, actor, first)
            }.toString()
            engine(s, world).use { drain(it, s) }
            assertEquals("minecraft:stone", world.blocks["0,0,0"])
            assertEquals("minecraft:air", world.blocks["1,0,0"])
            assertEquals("minecraft:dirt", world.blocks["2,0,0"])
            assertEquals(1, ops.tasks(sessionId).last().conflicts)
        }
        store().use { s ->
            val ops = BuildOperations(s)
            assertEquals(restoreReceipt, ops.retry(actor, sessionId, "restore", restoreRequest, first.toString()) {
                error("must not enqueue another restore")
            }.toString())
            assertEquals(1, ops.tasks(sessionId).count { it.kind == "RESTORE" })
            assertEquals(listOf(first, second), ops.history(sessionId).map { it.id })
            assertEquals("CLOSED", s.find(sessionId)?.state)
        }
    }

    @Test fun `restart interrupts queued tasks without rerunning and rollback preserves later manual edits`() {
        val id: UUID; val taskId: UUID
        val world = FakeWorld()
        store().use { s ->
            val session = session(s); id = session.id; val ops = BuildOperations(s)
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"), Voxel(1, 0, 0, "minecraft:dirt"))
            taskId = UUID.fromString(ops.execute(session, actor, p.id).get("task_id").asString)
            engine(s, world).use { e -> while (world.writes == 0) e.tick() }
        }
        store().use { s ->
            val ops = BuildOperations(s)
            engine(s, world).use { e ->
                e.recover()
                assertEquals("INTERRUPTED", ops.tasks(id).single().state)
                world.blocks["0,0,0"] = "minecraft:dirt"
                ops.rollback(assertNotNull(s.find(id)), actor, taskId); drain(e, s)
                assertEquals("minecraft:dirt", world.blocks["0,0,0"])
                assertEquals(1, ops.tasks(id).last().conflicts)
            }
        }
    }
    @Test fun `trash is private durable and expired trash is purged with its history`() {
        val id: UUID
        val request = UUID.randomUUID()
        var commit = ""
        store().use { s ->
            val session = session(s)
            id = session.id
            val ops = BuildOperations(s)
            val planned = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"))
            ops.execute(session, actor, planned.id)
            assertFailsWith<IllegalArgumentException> { ops.moveToTrash(actor, id) }
            engine(s, FakeWorld()).use { drain(it, s) }
            commit = ops.retry(actor, id, "commit", request, "same") {
                ops.commit(session, actor, "saved")
            }.toString()
            assertFailsWith<IllegalArgumentException> { ops.moveToTrash(UUID.randomUUID(), id) }
            ops.moveToTrash(actor, id)
            assertNull(s.find(id))
            assertTrue(s.all().isEmpty())
            val occupant = assertNotNull(s.create(actor, session.server, session.world, session.region))
            ops.finish(actor, occupant.id)
        }
        store().use { s ->
            val ops = BuildOperations(s)
            assertEquals("DELETED", s.findIncludingDeleted(id)?.state)
            assertFailsWith<IllegalArgumentException> { ops.retry(actor, id, "commit", request, "same") { error("hidden") } }
            assertFailsWith<IllegalArgumentException> { ops.undelete(UUID.randomUUID(), id) }
            ops.undelete(actor, id)
            assertEquals("CLOSED", s.find(id)?.state)
            assertEquals(1, ops.tasks(id).size)
            assertEquals(1, ops.history(id).size)
            assertEquals(commit, ops.retry(actor, id, "commit", request, "same") { error("duplicate") }.toString())
            ops.moveToTrash(actor, id)
            assertTrue(ops.clean(0, Long.MAX_VALUE).isEmpty())
            assertContains(ops.clean(1, System.currentTimeMillis() + 172800000), id)
            assertNull(s.findIncludingDeleted(id))
            assertTrue(ops.history(id).isEmpty())
            assertTrue(ops.tasks(id).isEmpty())
            assertFailsWith<IllegalArgumentException> { ops.undelete(actor, id) }
        }
    }

    @Test fun `cleanup disabled by zero and removes session and all data atomically when expired`() {
        store().use { s ->
            val session = session(s); val ops = BuildOperations(s)
            ops.commit(session, actor, "checkpoint")
            assertTrue(ops.clean(0, Long.MAX_VALUE).isEmpty())
            assertNotNull(s.find(session.id))
            assertEquals(listOf(session.id), ops.clean(1, System.currentTimeMillis() + 172800000))
            assertNull(s.find(session.id)); assertTrue(ops.history(session.id).isEmpty())
        }
    }
    @Test fun `retention only enables for explicit positive integers and never removes busy sessions`() {
        for (value in listOf(null, "", " ", 0, "0")) assertEquals(0, HistoryRetention.parse(value))
        assertEquals(30, HistoryRetention.parse(30))
        for (value in listOf(-1, 1.5, "1.5", "forever")) assertFails { HistoryRetention.parse(value) }
        store().use { s ->
            val session = session(s); val ops = BuildOperations(s)
            val p = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"))
            ops.execute(session, actor, p.id)
            val future = System.currentTimeMillis() + 172800000
            assertTrue(ops.clean(1, future).isEmpty())
            assertNotNull(s.find(session.id))
            ops.finish(actor, session.id)
            assertEquals(listOf(session.id), ops.clean(1, future))
        }
    }

    @Test fun `unconfirmed crash batch cannot enter checkpoint until rollback reconciles it`() {
        store().use { s ->
            val session = session(s); val world = FakeWorld(); val ops = BuildOperations(s)
            val voxel = Voxel(0, 0, 0, "minecraft:stone")
            val task = BuildTask(UUID.randomUUID(), session.id, actor, null, "BUILD", listOf(voxel),
                state = "RUNNING", pending = listOf(Change(voxel, "minecraft:air", "minecraft:stone")))
            s.db.put("task", task.id, session.id, task)
            s.db.put("base", session.id, session.id, ManagedBaseline(mapOf(voxel.key() to "minecraft:air")))
            // Simulates a crash after the world write but before its completion transaction.
            world.blocks[voxel.key()] = "minecraft:stone"
            engine(s, world).use { e ->
                e.recover()
                assertFailsWith<IllegalArgumentException> { ops.commit(session, actor, "unsafe") }
                ops.rollback(session, actor, task.id); drain(e, s)
                assertEquals("minecraft:air", world.blocks[voxel.key()])
                assertTrue(ops.tasks(session.id).first().pending.isEmpty())
                ops.commit(session, actor, "reconciled")
                assertEquals("minecraft:air", ops.history(session.id).single().states[voxel.key()])
            }
        }
    }

    @Test fun `shared chunk tasks are serial and block write budget holds per tick`() {
        store().use { s ->
            val session = session(s); val world = FakeWorld(); val ops = BuildOperations(s)
            val first = plan(s, session, Voxel(0, 0, 0, "minecraft:stone"), Voxel(1, 0, 0, "minecraft:stone"))
            val second = plan(s, session, Voxel(0, 0, 0, "minecraft:dirt"))
            ops.execute(session, actor, first.id); ops.execute(session, actor, second.id)
            engine(s, world).use { e ->
                repeat(100) {
                    val before = world.writes
                    e.tick()
                    assertTrue(world.writes - before <= 1)
                    val tasks = ops.tasks(session.id)
                    if (tasks[1].state != "QUEUED") assertEquals("COMPLETED", tasks[0].state)
                }
            }
            assertEquals("minecraft:dirt", world.blocks["0,0,0"])
            assertEquals(2, ops.tasks(session.id).count { it.state == "COMPLETED" })
        }
    }

    @Test fun `compiler rejects invalid coordinates duplicate entries and unsupported NBT`() {
        store().use { s ->
            val session = session(s); val compiler = PlanCompiler(10, 2); val world = FakeWorld()
            for (blocks in listOf(
                "[{\"x\":32,\"y\":0,\"z\":0,\"state\":\"minecraft:stone\"}]",
                "[{\"x\":0.5,\"y\":0,\"z\":0,\"state\":\"minecraft:stone\"}]",
                "[{\"x\":0,\"y\":0,\"z\":0,\"state\":\"minecraft:stone\",\"nbt\":{}}]",
                "[{\"x\":0,\"y\":0,\"z\":0,\"state\":\"mod:block\"}]",
            )) assertFails { compiler.compile(session, JsonParser.parseString("{\"version\":1,\"blocks\":$blocks}").asJsonObject, world::canonical) }
        }
    }
}
