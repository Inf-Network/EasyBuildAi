package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest
import cn.infnetwork.easybuildai.api.BuildOperation
import cn.infnetwork.easybuildai.pairing.PairingService
import cn.infnetwork.easybuildai.session.ApprovalService
import cn.infnetwork.easybuildai.session.BuildApprovals
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.RegionLimits
import cn.infnetwork.easybuildai.session.SessionStore
import com.google.gson.JsonObject
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class BuildRuntime(
    private val plugin: JavaPlugin, val store: SessionStore, private val pairing: PairingService?,
    private val approvals: BuildApprovals, limits: RegionLimits,
) : AutoCloseable {
    val operations = BuildOperations(store)
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "EasyBuildAi-construction-io") }
    private val world = BukkitWorldAccess(plugin, limits)
    private val compiler = PlanCompiler(plugin.config.getInt("build.max-plan-blocks", 32768), plugin.config.getInt("build.max-plan-chunks", 64))
    private var authorizedTask: Pair<UUID, Pair<String, Long>>? = null
    private val engine = BuildEngine(store, world, io, ::authorize,
        plugin.config.getInt("build.blocks-per-tick", 128), plugin.config.getLong("build.tick-budget-millis", 3) * 1000000,
        { task, session ->
            val binding = requireNotNull(pairing?.binding(task.actor)) { "配对已撤销" }
            require(authorizedTask == (task.id to binding)) { "配对授权已变化" }
            permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", session)
        })
    private val timer: org.bukkit.scheduler.BukkitTask
    @Volatile private var closed = false
    init {
        engine.recover()
        timer = plugin.server.scheduler.runTaskTimer(plugin, Runnable { engine.tick() }, 1, 1)
        val retention = HistoryRetention.parse(plugin.config.get("session-history.retention-days"))
        plugin.server.scheduler.runTaskTimerAsynchronously(plugin, Runnable {
            if (!closed) try {
                operations.clean(retention).forEach { plugin.logger.info("已自动清理建筑会话 $it") }
            } catch (failure: Exception) { plugin.logger.warning("建筑历史清理失败（${failure.javaClass.simpleName}）") }
        }, 1200, 72000)
    }
    fun <T> onIo(action: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync(action, io)

    fun <T> onMain(action: () -> T): CompletableFuture<T> {
        if (closed) return CompletableFuture.failedFuture(IllegalStateException("插件正在关闭"))
        val future = CompletableFuture<T>()
        if (Bukkit.isPrimaryThread()) {
            try { future.complete(action()) } catch (failure: Throwable) { future.completeExceptionally(failure) }
        } else plugin.server.scheduler.runTask(plugin, Runnable {
            try { future.complete(action()) } catch (failure: Throwable) { future.completeExceptionally(failure) }
        })
        return future
    }
    private fun registrations() = plugin.server.servicesManager.getRegistrations(BuildAuthorizationProvider::class.java)
        .map { ApprovalService(it.plugin.name, it.priority.ordinal, it.provider) }
    private fun permission(actor: UUID, action: String, session: BuildSession): Boolean {
        val player = requireNotNull(Bukkit.getPlayer(actor)) { "玩家需要在线" }
        val bypass = action in setOf("restore", "rollback") && player.hasPermission("easybuildai.history.bypass")
        require(session.player == actor || bypass) { "不是会话所有者" }
        require(player.hasPermission(permissionFor(action))) { "缺少操作权限" }
        require(pairing?.registered(actor) == true) { "请先完成配对" }
        require(session.server == pairing.serverId) { "服务器身份不匹配" }
        return bypass
    }
    private fun permissionFor(action: String) = when (action) {
        "session", "status", "history", "resume_session" -> "easybuildai.command.status"
        "commit" -> "easybuildai.command.commit"
        "restore", "rollback" -> "easybuildai.command.restore"
        else -> "easybuildai.command.build"
    }
    private fun authorize(task: BuildTask, session: BuildSession): CompletableFuture<Unit> = onMain {
        permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", session)
        world.validate(session)
        require(!store.conflicts(session.world, session.region, session.id)) { "区域与其他活动会话重叠" }
        Triple(requireNotNull(pairing?.binding(task.actor)), registrations(), session)
    }.thenCompose { (binding, services, snapshot) ->
        approvals.authorize(BuildAuthorizationRequest(task.actor, snapshot.server, snapshot.world,
            snapshot.region, BuildOperation.EXECUTE_PLAN), services).thenCompose { decision ->
            onMain {
                require(decision.allowed()) { decision.reason().ifBlank { "审批拒绝本次施工" } }
                require(pairing?.binding(task.actor) == binding && registrations() == services) { "审批期间授权或服务发生变化" }
                val current = requireNotNull(store.find(snapshot.id))
                require(current.region == snapshot.region && current.world == snapshot.world) { "审批期间范围变化" }
                if (task.kind == "BUILD") require(current.state == "ACTIVE") { "会话已收尾" }
                permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", current)
                require(!store.conflicts(current.world, current.region, current.id)) { "区域被其他会话占用" }
                authorizedTask = task.id to binding
                Unit
            }
        }
    }
    private fun compilePlan(session: BuildSession, input: JsonObject): CompletableFuture<Plan> =
        onIo { compiler.compile(session, input) { it } }.thenCompose { plan ->
            val states = plan.blocks.map { it.state }.distinct()
            val canonical = linkedMapOf<String, String>()
            val done = CompletableFuture<Unit>()
            onMain {
                var cursor = 0
                object : org.bukkit.scheduler.BukkitRunnable() {
                    override fun run() {
                        try {
                            check(!closed) { "插件正在关闭" }
                            val start = System.nanoTime()
                            var count = 0
                            while (cursor < states.size && count < 128 && System.nanoTime() - start < 3000000) {
                                val state = states[cursor++]
                                canonical[state] = world.canonical(state)
                                count++
                            }
                            if (cursor == states.size) { cancel(); done.complete(Unit) }
                        } catch (failure: Exception) { cancel(); done.completeExceptionally(failure) }
                    }
                }.runTaskTimer(plugin, 1, 1)
            }.exceptionally { failure -> done.completeExceptionally(failure); null }
            done.thenApplyAsync({ plan.copy(blocks = plan.blocks.map { it.copy(state = requireNotNull(canonical[it.state])) }) }, io)
        }

    fun handle(actor: UUID, sessionId: UUID, request: UUID, raw: String, expectedBinding: Pair<String, Long>? = null): CompletableFuture<JsonObject> {
        val credential = expectedBinding ?: requireNotNull(pairing?.binding(actor)) { "配对已撤销" }
        val input = BuildDatabase.json.fromJson(raw, JsonObject::class.java)
        val action = input.get("action")?.asString ?: error("缺少 action")
        require(action in setOf("session", "status", "plan", "execute", "commit", "history", "restore", "rollback", "list_sessions", "resume_session", "set_requirement")) { "未知操作" }
        val fields = when (action) {
            "set_requirement" -> setOf("action", "requirement")
            "plan" -> setOf("action", "plan")
            "execute" -> setOf("action", "plan_id")
            "restore" -> setOf("action", "commit_id")
            "rollback" -> setOf("action", "task_id")
            "commit" -> setOf("action", "message")
            else -> setOf("action")
        }
        require(input.keySet().all { it in fields }) { "请求含未知字段" }
        if (action == "list_sessions") return onMain {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            val player = requireNotNull(Bukkit.getPlayer(actor)) { "玩家需要在线" }
            require(player.hasPermission("easybuildai.command.status")) { "缺少操作权限" }
        }.thenCompose { onIo {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            operations.listSessions(actor, requireNotNull(pairing).serverId)
        } }
        return onMain {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            val session = requireNotNull(store.find(sessionId)) { "会话不存在" }
            permission(actor, action, session)
            session
        }.thenCompose { initial ->
            val planFuture = if (action == "plan") compilePlan(initial, input.getAsJsonObject("plan"))
                else CompletableFuture.completedFuture(null)
            planFuture.thenCompose { plan -> CompletableFuture.supplyAsync({
                val service = requireNotNull(pairing)
                require(service.binding(actor) == credential) { "配对已变化" }
                val readOnly = action in setOf("session", "status", "history", "resume_session")
                fun operation(): JsonObject {
                    // Ownership and lifecycle are re-read inside the acceptance transaction.
                    require(service.binding(actor) == credential) { "配对已变化" }
                    val session = requireNotNull(store.find(sessionId))
                    return when (action) {
                        "session", "status" -> operations.status(sessionId)
                        "resume_session" -> operations.resume(actor, sessionId)
                        "history" -> JsonObject().apply { add("commits", BuildDatabase.json.toJsonTree(operations.history(sessionId).map {
                            JsonObject().apply { addProperty("id", it.id.toString()); addProperty("parent", it.parent?.toString()); addProperty("author", it.author.toString()); addProperty("time", it.time); addProperty("message", it.message) }
                        })) }
                        "set_requirement" -> operations.setRequirement(actor, sessionId, input.get("requirement").asString)
                        "plan" -> operations.plan(requireNotNull(plan))
                        "execute" -> operations.execute(session, actor, UUID.fromString(input.get("plan_id").asString))
                        "commit" -> operations.commit(session, actor, input.get("message")?.asString.orEmpty())
                        "restore" -> operations.restore(session, actor, UUID.fromString(input.get("commit_id").asString))
                        "rollback" -> operations.rollback(session, actor, UUID.fromString(input.get("task_id").asString))
                        else -> error("未知操作")
                    }
                }
                if (readOnly) operation() else operations.retry(actor, sessionId, action, request,
                    cn.infnetwork.easybuildai.pairing.SignedRequest.digest(raw), ::operation)
            }, io) }
        }
    }
    fun delete(id: UUID, actor: UUID): CompletableFuture<Unit> = CompletableFuture.supplyAsync({
        store.db.transaction { operations.delete(id, "admin:$actor") }
        plugin.logger.info("管理员 $actor 删除建筑会话 $id")
    }, io)
    override fun close() {
        closed = true
        timer.cancel()
        engine.close()
        io.shutdown()
        if (!io.awaitTermination(5, TimeUnit.SECONDS)) io.shutdownNow()
        engine.recover()
        store.close()
    }
}
