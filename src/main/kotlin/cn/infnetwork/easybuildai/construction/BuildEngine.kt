package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.SessionStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Main-thread state machine. Only one task owns world access at a time (including shared chunks).
 * The durable intent precedes every batch. IO completion is observed at subsequent tick boundaries.
 */
internal class BuildEngine(
    private val store: SessionStore, private val world: WorldAccess, private val io: Executor,
    private val authorize: (BuildTask, BuildSession) -> CompletableFuture<Unit>,
    private val maxBlocks: Int, private val budgetNanos: Long,
    private val verify: (BuildTask, BuildSession) -> Unit = { _, _ -> },
) : AutoCloseable {
    private var task: BuildTask? = null
    private var validation = 0
    private var prepared: List<Change>? = null
    private var preparedCount = 0
    private var preparedConflicts = 0
    private var applied = 0
    private var appliedChanges = mutableListOf<Change>()
    private var pending: CompletableFuture<*>? = null
    private var afterIo: (() -> Unit)? = null
    private var stopped = false
    init { require(maxBlocks in 1..4096 && budgetNanos > 0) }
    fun hasWork() = task != null

    fun recover() = store.db.transaction {
        store.db.list("task", BuildTask::class.java).filter { it.busy() }.forEach {
            store.db.put("task", it.id, it.session, it.copy(state = "INTERRUPTED", error = "服务器重启，任务未继续；可回滚。"))
        }
        store.all().filter { it.state == "FINISHING" }.forEach { store.save(it.copy(state = "CLOSED")) }
    }
    fun tick() {
        if (stopped) return
        val waiting = pending
        if (waiting != null) {
            if (!waiting.isDone) return
            pending = null
            val callback = afterIo
            afterIo = null
            try { waiting.join(); callback?.invoke() } catch (failure: Exception) {
                afterIo = null
                task?.let { fail(it, failure) }
            }
            return
        }
        val current = task
        if (current == null) {
            val next = store.db.list("task", BuildTask::class.java).firstOrNull { it.state == "QUEUED" } ?: return
            val session = store.find(next.session) ?: return
            task = next
            validation = 0
            pending = authorize(next, session)
            afterIo = { persist(next.copy(state = "VALIDATING")) }
            return
        }
        val session = store.find(current.session) ?: return fail(current, IllegalStateException("会话已删除"))
        try {
            verify(current, session)
            world.validate(session)
            if (current.state == "VALIDATING") {
                if (shouldStop(current, session)) return complete(current.copy(state = "STOPPED"))
                scan(current, session)
            } else if (prepared != null) apply(current, session)
            else {
                if (shouldStop(current, session)) return complete(current.copy(state = "STOPPED"))
                prepare(current, session)
            }
        } catch (failure: Exception) { fail(current, failure) }
    }
    private fun shouldStop(current: BuildTask, session: BuildSession): Boolean =
        store.db.get("task", current.id, BuildTask::class.java)?.stopRequested == true ||
            (session.state != "ACTIVE" && current.kind == "BUILD")

    private fun scan(current: BuildTask, session: BuildSession) {
        val started = System.nanoTime()
        var count = 0
        var chunk: Pair<Int, Int>? = null
        while (validation < current.blocks.size && count < maxBlocks && System.nanoTime() - started < budgetNanos) {
            val b = current.blocks[validation]
            val key = chunk(session, b)
            if (chunk != null && chunk != key) break
            chunk = key
            require(!world.read(session, b).unrestorable) { "目标包含不能可靠恢复的现有方块实体；整单未写入" }
            world.canonical(b.state)
            validation++; count++
        }
        if (validation == current.blocks.size) persist(current.copy(state = "RUNNING"))
    }
    private fun prepare(current: BuildTask, session: BuildSession) {
        if (current.cursor == current.blocks.size) return complete(current.copy(state = "COMPLETED"))
        val started = System.nanoTime()
        val changes = mutableListOf<Change>()
        var count = 0
        var conflicts = 0
        val first = chunk(session, current.blocks[current.cursor])
        while (current.cursor + count < current.blocks.size && count < maxBlocks && System.nanoTime() - started < budgetNanos) {
            val block = current.blocks[current.cursor + count]
            if (chunk(session, block) != first) break
            val observed = world.read(session, block)
            require(!observed.unrestorable) { "目标出现方块实体，已停止后续批次" }
            val expected = current.expected[block.key()]
            if (expected != null && expected != observed.state) conflicts++
            else changes.add(Change(block, observed.state, block.state))
            count++
        }
        if (count == 0) return
        preparedCount = count
        preparedConflicts = conflicts
        applied = 0
        appliedChanges.clear()
        // Include all potential writes before touching the world, including an interrupted batch.
        val durable = current.copy(pending = changes)
        persist(durable) { prepared = changes }
    }
    private fun apply(current: BuildTask, session: BuildSession) {
        val changes = requireNotNull(prepared)
        val started = System.nanoTime()
        var count = 0
        while (applied < changes.size && count < maxBlocks && System.nanoTime() - started < budgetNanos) {
            val change = changes[applied]
            val observed = world.read(session, change.block)
            if (observed.unrestorable || observed.state != change.before) preparedConflicts++
            else {
                val after = world.write(session, change.block, change.after)
                appliedChanges.add(change.copy(after = after))
            }
            applied++; count++
        }
        if (applied != changes.size) return
        val retained = current.journal + appliedChanges
        val advanced = current.copy(cursor = current.cursor + preparedCount,
            conflicts = current.conflicts + preparedConflicts, journal = retained, pending = emptyList())
        prepared = null
        persist(advanced)
    }
    private fun chunk(s: BuildSession, b: Voxel): Pair<Int, Int> =
        ((s.region.minX() + b.x) shr 4) to ((s.region.minZ() + b.z) shr 4)

    private fun persist(value: BuildTask, done: () -> Unit = {}) {
        pending = CompletableFuture.supplyAsync({
            store.db.transaction {
                val stored = store.db.get("task", value.id, BuildTask::class.java)
                // Finish can stop a queued task while its asynchronous approval is in flight.
                if (stored == null || stored.state == "STOPPED") return@transaction false
                if (value.pending.isNotEmpty()) {
                    val baseline = store.db.get("base", value.session, ManagedBaseline::class.java)?.states.orEmpty().toMutableMap()
                    value.pending.forEach { baseline.putIfAbsent(it.block.key(), it.before) }
                    store.db.put("base", value.session, value.session, ManagedBaseline(baseline))
                }
                if (value.state == "COMPLETED" && value.kind == "ROLLBACK") value.source?.let { id ->
                    store.db.get("task", id, BuildTask::class.java)?.let {
                        store.db.put("task", id, it.session, it.copy(pending = emptyList()))
                    }
                }
                store.db.put("task", value.id, value.session, value.copy(stopRequested = value.stopRequested || stored.stopRequested))
                store.find(value.session)?.let {
                    val state = if (it.state == "FINISHING" && !store.busy(it.id)) "CLOSED" else it.state
                    store.save(it.copy(state = state, activity = System.currentTimeMillis()))
                }
                true
            }
        }, io).also { saved ->
            afterIo = {
                if (saved.join()) { task = value; done() }
                else {
                    prepared = null
                    world.release()
                    task = null
                }
            }
        }
    }
    private fun complete(value: BuildTask) {
        world.release()
        prepared = null
        persist(value) {
            task = null
        }
    }
    private fun fail(current: BuildTask, failure: Exception) {
        val confirmed = if (prepared != null) appliedChanges.toList() else emptyList()
        val confirmedKeys = confirmed.mapTo(hashSetOf()) { it.block.key() }
        complete(current.copy(state = "FAILED", journal = current.journal + confirmed,
            pending = current.pending.filterNot { it.block.key() in confirmedKeys },
            error = (failure.cause?.message ?: failure.message ?: "施工失败").take(256)))
    }
    override fun close() { stopped = true; world.release() }
}
