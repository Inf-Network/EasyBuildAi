package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.MAX_SESSION_AREAS
import cn.infnetwork.easybuildai.session.envelope
import cn.infnetwork.easybuildai.session.outside
import cn.infnetwork.easybuildai.session.relativeTo
import cn.infnetwork.easybuildai.session.SessionStore
import cn.infnetwork.easybuildai.session.AiExpansionConsent
import com.google.gson.JsonObject
import java.util.UUID

internal class BuildOperations(val store: SessionStore) {
    private val db get() = store.db
    val aiExpansion = AiExpansionConsent(store.db)
    fun tasks(session: UUID): List<BuildTask> = db.list("task", BuildTask::class.java, session)
    fun history(session: UUID): List<Checkpoint> = db.list("commit", Checkpoint::class.java, session)
    fun access(actor: UUID, id: UUID, bypass: Boolean = false): BuildSession = requireNotNull(store.find(id)) { "找不到施工会话" }.also {
        require(it.player == actor || bypass) { "没有访问该会话的权限" }
    }
    fun listSessions(actor: UUID, server: UUID): JsonObject = JsonObject().apply {
        add("sessions", BuildDatabase.json.toJsonTree(store.all().filter {
            it.player == actor && it.server == server && it.state == "ACTIVE"
        }))
    }
    fun resume(actor: UUID, id: UUID): JsonObject {
        val session = access(actor, id)
        require(session.state == "ACTIVE") { "会话已结束，仍可查询历史或回溯" }
        return status(id)
    }
    fun setRequirement(actor: UUID, id: UUID, text: String): JsonObject {
        val session = access(actor, id)
        require(session.state == "ACTIVE") { "会话已结束" }
        require(text.length <= 16000) { "需求最多 16000 字符" }
        store.save(session.copy(requirement = text))
        return status(id)
    }
    fun status(id: UUID): JsonObject = JsonObject().apply {
        val session = requireNotNull(store.find(id))
        addProperty("ai_expansion_enabled", aiExpansion.state(session.player).enabled)
        add("session", BuildDatabase.json.toJsonTree(session))
        fun coordinates(r: BuildRegion) = mapOf(
            "min" to listOf(r.minX(), r.minY(), r.minZ()),
            "max" to listOf(r.maxX(), r.maxY(), r.maxZ()),
        )
        add("relative_bounds", BuildDatabase.json.toJsonTree(coordinates(session.areas.envelope().relativeTo(session.region))))
        add("relative_regions", BuildDatabase.json.toJsonTree(session.areas.map { coordinates(it.relativeTo(session.region)) }))
        add("world_origin", BuildDatabase.json.toJsonTree(listOf(session.region.minX(), session.region.minY(), session.region.minZ())))
        add("plans", BuildDatabase.json.toJsonTree(db.list("plan", Plan::class.java, id).map { plan ->
            JsonObject().apply { addProperty("id", plan.id.toString()); addProperty("blocks", plan.blocks.size) }
        }))
        add("tasks", BuildDatabase.json.toJsonTree(tasks(id).map { task ->
            JsonObject().apply {
                addProperty("id", task.id.toString()); addProperty("kind", task.kind)
                addProperty("state", task.state); addProperty("cursor", task.cursor)
                addProperty("total", task.blocks.size); addProperty("conflicts", task.conflicts)
                addProperty("error", task.error); addProperty("unconfirmed", task.pending.size)
            }
        }))
    }
    fun receipt(actor: UUID, session: UUID, action: String, request: UUID, digest: String): JsonObject? {
        val key = "$actor:$session:$action:$request"
        val previous = db.getText("receipt", key)?.let { BuildDatabase.json.fromJson(it, Receipt::class.java) }
        return previous?.let {
            require(previous.digest == digest) { "请求 ID 已用于不同负载" }
            BuildDatabase.json.fromJson(previous.result, JsonObject::class.java)
        }
    }
    fun retry(actor: UUID, session: UUID, action: String, request: UUID, digest: String, operation: () -> JsonObject): JsonObject = db.transaction {
        receipt(actor, session, action, request, digest) ?: operation().also {
            val key = "$actor:$session:$action:$request"
            db.putText("receipt", key, session, BuildDatabase.json.toJson(Receipt(session, digest, it.toString())))
        }
    }
    fun plan(plan: Plan): JsonObject {
        require(store.find(plan.session)?.state == "ACTIVE") { "会话已收尾，不能提交计划" }
        db.put("plan", plan.id, plan.session, plan)
        touch(plan.session)
        return result("plan_id", plan.id.toString()).apply { addProperty("blocks", plan.blocks.size); addProperty("chunks", plan.chunks) }
    }
    fun execute(session: BuildSession, actor: UUID, planId: UUID): JsonObject {
        require(session.state == "ACTIVE") { "会话已收尾" }
        val plan = requireNotNull(db.get("plan", planId, Plan::class.java)) { "计划不存在" }
        require(plan.session == session.id) { "计划不属于该会话" }
        tasks(session.id).firstOrNull { it.plan == planId }?.let { return result("task_id", it.id.toString()) }
        return enqueue(BuildTask(UUID.randomUUID(), session.id, actor, plan.id, "BUILD", plan.blocks))
    }
    fun finish(actor: UUID, id: UUID): String = db.transaction {
        val session = access(actor, id)
        if (session.state != "ACTIVE") return@transaction session.state
        tasks(id).filter { it.busy() }.forEach {
            db.put("task", it.id, id, it.copy(state = if (it.state == "QUEUED") "STOPPED" else it.state, stopRequested = true))
        }
        val state = if (store.busy(id)) "FINISHING" else "CLOSED"
        store.save(session.copy(state = state, activity = System.currentTimeMillis()))
        state
    }

    fun prepareExpansion(session: BuildSession, candidates: List<BuildRegion>): List<BuildRegion> {
        require(session.state == "ACTIVE" && !store.busy(session.id)) { "只能扩展没有施工或回溯任务的活动工程" }
        val occupied = session.areas.toMutableList()
        for (candidate in candidates) {
            occupied += candidate.outside(occupied)
            require(occupied.size <= MAX_SESSION_AREAS) { "工程最多可包含 $MAX_SESSION_AREAS 个独立区域" }
        }
        val additions = occupied.drop(session.areas.size)
        require(additions.isNotEmpty()) { "所选区域已在工程范围内" }
        require(!store.conflicts(session.world, additions, session.id)) { "扩展选区与其他活动施工会话重叠" }
        return additions
    }

    fun expand(approved: BuildSession, additions: List<BuildRegion>): BuildSession = db.transaction {
        val current = access(approved.player, approved.id)
        require(current == approved) { "工程在扩展审批期间发生变化，请重试" }
        val accepted = prepareExpansion(current, additions)
        current.copy(extraRegions = current.extraRegions.orEmpty() + accepted, activity = System.currentTimeMillis()).also(store::save)
    }

    fun reopen(approved: BuildSession): BuildSession = db.transaction {
        val current = access(approved.player, approved.id)
        require(current.state == "CLOSED" && !store.busy(current.id)) { "只能重新开启已结束且无任务的会话" }
        require(current == approved) { "会话在审批期间发生变化，请重试" }
        require(!store.conflicts(current.world, current.areas, current.id)) { "原选区与其他活动施工会话重叠" }
        current.copy(state = "ACTIVE", activity = System.currentTimeMillis()).also(store::save)
    }

    fun commit(session: BuildSession, actor: UUID, message: String): JsonObject {
        require(!store.busy(session.id)) { "会话仍有施工或回溯任务" }
        require(message.length <= 256) { "提交说明最多 256 字符" }
        require(tasks(session.id).none { it.pending.isNotEmpty() }) { "存在未确认批次，请先回滚对应的中断或失败任务" }
        val states = db.get("base", session.id, ManagedBaseline::class.java)?.states.orEmpty().toMutableMap()
        tasks(session.id).forEach { task -> task.journal.forEach { states[it.block.key()] = it.after } }
        val commit = Checkpoint(UUID.randomUUID(), session.id, history(session.id).lastOrNull()?.id, actor,
            System.currentTimeMillis(), message, states)
        db.put("commit", commit.id, session.id, commit)
        touch(session.id)
        return result("commit_id", commit.id.toString())
    }
    fun restore(session: BuildSession, actor: UUID, commitId: UUID): JsonObject {
        require(session.state != "FINISHING") { "会话正在收尾" }
        require(!store.busy(session.id)) { "请先等待或结束当前任务" }
        require(!store.conflicts(session.world, session.areas, session.id)) { "回溯区域与其他活动会话重叠" }
        val projection = restoreProjection(session, commitId)
        require(projection.blocks.isNotEmpty()) { "没有可回溯的方块" }
        return enqueue(BuildTask(UUID.randomUUID(), session.id, actor, null, "RESTORE", projection.blocks, projection.expected))
    }

    fun previewRestore(actor: UUID, sessionId: UUID, commitId: UUID): Pair<BuildSession, List<Change>> = db.transaction {
        val session = access(actor, sessionId)
        require(!store.busy(session.id)) { "请先等待当前任务结束" }
        val projection = restoreProjection(session, commitId)
        session to projection.blocks.mapNotNull { block ->
            val before = requireNotNull(projection.expected[block.key()])
            if (before == block.state) null else Change(block, before, block.state)
        }
    }

    private data class RestoreProjection(val blocks: List<Voxel>, val expected: Map<String, String>)

    private fun restoreProjection(session: BuildSession, commitId: UUID): RestoreProjection {
        val commit = requireNotNull(db.get("commit", commitId, Checkpoint::class.java)) { "提交不存在" }
        require(commit.session == session.id) { "提交不属于该会话" }
        require(tasks(session.id).none { it.pending.isNotEmpty() }) { "存在未确认批次，请先回滚对应任务" }
        val originals = db.get("base", session.id, ManagedBaseline::class.java)?.states.orEmpty().toMutableMap()
        val expected = originals.toMutableMap()
        tasks(session.id).forEach { t -> t.journal.forEach { c -> originals.putIfAbsent(c.block.key(), c.before); expected[c.block.key()] = c.after } }
        val blocks = originals.map { (key, original) -> voxel(key, commit.states[key] ?: original) }
        return RestoreProjection(blocks, expected)
    }
    fun rollback(session: BuildSession, actor: UUID, taskId: UUID): JsonObject {
        require(session.state != "FINISHING") { "会话正在收尾" }
        require(!store.busy(session.id)) { "请先等待或结束当前任务" }
        require(!store.conflicts(session.world, session.areas, session.id)) { "回滚区域与其他活动会话重叠" }
        val source = requireNotNull(db.get("task", taskId, BuildTask::class.java)) { "任务不存在" }
        require(source.session == session.id) { "任务不属于该会话" }
        val changes = (source.journal + source.pending).associateBy { it.block.key() }
        require(changes.isNotEmpty()) { "任务没有可回滚记录" }
        return enqueue(BuildTask(UUID.randomUUID(), session.id, actor, null, "ROLLBACK",
            changes.values.map { it.block.copy(state = it.before) }, changes.mapValues { it.value.after }, source = source.id))
    }
    fun delete(id: UUID, source: String) {
        require(!store.busy(id)) { "会话仍有任务，请等待任务结束后再删除" }
        db.deleteSession(id, source)
    }
    fun finishInactive(idleDays: Long, now: Long = System.currentTimeMillis()): List<UUID> = db.transaction {
        if (idleDays <= 0) return@transaction emptyList()
        require(idleDays <= 365000) { "自动结束天数过大" }
        val expired = idleSessions("ACTIVE", idleDays, now)
        expired.forEach { store.save(it.copy(state = "CLOSED", activity = now)) }
        expired.map { it.id }
    }

    fun clean(retentionDays: Long, now: Long = System.currentTimeMillis()): List<UUID> = db.transaction {
        if (retentionDays <= 0) return@transaction emptyList()
        require(retentionDays <= 365000) { "保留天数过大" }
        val expired = idleSessions("CLOSED", retentionDays, now)
        expired.forEach { delete(it.id, "retention") }
        expired.map { it.id }
    }
    private fun idleSessions(state: String, days: Long, now: Long) = store.all().filter {
        it.state == state && now - it.activity >= days * 86400000L && !store.busy(it.id)
    }

    private fun enqueue(task: BuildTask): JsonObject {
        db.put("task", task.id, task.session, task)
        touch(task.session)
        return result("task_id", task.id.toString())
    }
    private fun touch(id: UUID) { store.find(id)?.let { store.save(it.copy(activity = System.currentTimeMillis())) } }
    private fun voxel(key: String, state: String): Voxel {
        val p = key.split(',').map(String::toInt)
        return Voxel(p[0], p[1], p[2], state)
    }
    private fun result(key: String, value: String) = JsonObject().apply { addProperty(key, value) }
}
