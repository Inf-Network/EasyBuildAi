package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest
import cn.infnetwork.easybuildai.api.BuildOperation
import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.pairing.PairingService
import cn.infnetwork.easybuildai.session.ApprovalService
import cn.infnetwork.easybuildai.session.BuildApprovals
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.RegionLimits
import cn.infnetwork.easybuildai.session.SessionStore
import cn.infnetwork.easybuildai.session.ExpansionDirection
import cn.infnetwork.easybuildai.session.coveredBy
import cn.infnetwork.easybuildai.session.envelope
import cn.infnetwork.easybuildai.session.relativeTo
import com.google.gson.JsonObject
import org.bukkit.Bukkit
import org.bukkit.ChunkSnapshot
import org.bukkit.scheduler.BukkitTask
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
    private val readIo = Executors.newSingleThreadExecutor { task -> Thread(task, "EasyBuildAi-world-read") }
    private val world = BukkitWorldAccess(plugin, limits)
    private val compiler = PlanCompiler(plugin.config.getInt("build.max-plan-blocks", 32768), plugin.config.getInt("build.max-plan-chunks", 64))
    private var reading: CompletableFuture<JsonObject>? = null
    fun previewCanCapture() = reading == null && !engine.hasWork()
    private var readTimer: BukkitTask? = null
    private val nextRead = mutableMapOf<UUID, Long>()
    private var authorizedNbtTask: UUID? = null
    private var authorizedTask: Pair<UUID, Pair<String, Long>>? = null
    private val engine = BuildEngine(store, world, io, ::authorize,
        plugin.config.getInt("build.blocks-per-tick", 128), plugin.config.getLong("build.tick-budget-millis", 3) * 1000000,
        { task, session ->
            val binding = requireNotNull(pairing?.binding(task.actor)) { "配对已撤销" }
            require(authorizedTask == (task.id to binding)) { "配对授权已变化" }
            if (task.id == authorizedNbtTask) requireNbtPermission(task.actor)
            permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", session)
        })
    private val timer: BukkitTask
    private val lifecycleTimer: BukkitTask?
    @Volatile private var closed = false
    init {
        val finishKey = "session-history.auto-finish-days"
        val idleDays = HistoryRetention.parse(plugin.config.get(finishKey), finishKey)
        val retention = HistoryRetention.parse(plugin.config.get("session-history.retention-days"))
        engine.recover()
        timer = plugin.server.scheduler.runTaskTimer(plugin, Runnable { engine.tick() }, 1, 1)
        lifecycleTimer = if (idleDays == 0L && retention == 0L) null else {
            plugin.server.scheduler.runTaskTimer(plugin, Runnable {
                onIo {
                    val now = System.currentTimeMillis()
                    operations.finishInactive(idleDays, now).forEach { plugin.logger.info("已自动结束建筑会话 $it") }
                    operations.clean(retention, now).forEach { plugin.logger.info("已自动永久清理建筑会话 $it") }
                }.exceptionally { failure ->
                    plugin.logger.warning("建筑会话到期处理失败（${failure.cause?.javaClass?.simpleName ?: failure.javaClass.simpleName}）")
                    null
                }
            }, 1200, 72000)
        }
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
        "session", "status", "history", "resume_session", "read_heightmap", "read_blocks" -> "easybuildai.command.status"
        "commit" -> "easybuildai.command.commit"
        "reopen" -> "easybuildai.command.reopen"
        "expand" -> "easybuildai.command.expand"
        "restore", "rollback" -> "easybuildai.command.restore"
        else -> "easybuildai.command.build"
    }
    private fun requireNbtPermission(actor: UUID) {
        require(Bukkit.getPlayer(actor)?.hasPermission("easybuildai.command.block-nbt") == true) { "缺少写入方块实体 NBT 的权限" }
    }

    private fun authorize(task: BuildTask, session: BuildSession): CompletableFuture<Unit> = onMain {
        permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", session)
        world.validate(session)
        require(!store.conflicts(session.world, session.areas, session.id)) { "区域与其他活动会话重叠" }
        Triple(requireNotNull(pairing?.binding(task.actor)), registrations(), session)
    }.thenCompose { (binding, services, snapshot) ->
        approveRegions(task.actor, snapshot, snapshot.areas, BuildOperation.EXECUTE_PLAN, services).thenCompose {
            onMain {
                require(pairing?.binding(task.actor) == binding && registrations() == services) { "审批期间授权或服务发生变化" }
                val current = requireNotNull(store.find(snapshot.id))
                require(current.areas == snapshot.areas && current.world == snapshot.world) { "审批期间范围变化" }
                if (task.kind == "BUILD") require(current.state == "ACTIVE") { "会话已收尾" }
                permission(task.actor, if (task.kind == "BUILD") "execute" else "restore", current)
                require(!store.conflicts(current.world, current.areas, current.id)) { "区域被其他会话占用" }
                val needsNbt = task.blocks.any { BlockPayload.nbt(it.state) != null }
                if (needsNbt) requireNbtPermission(task.actor)
                authorizedNbtTask = task.id.takeIf { needsNbt }
                authorizedTask = task.id to binding
                Unit
            }
        }
    }
    private fun approveRegions(actor: UUID, session: BuildSession, areas: List<BuildRegion>,
                               operation: BuildOperation, services: List<ApprovalService>): CompletableFuture<Unit> =
        areas.fold(CompletableFuture.completedFuture(Unit)) { previous, area ->
            previous.thenCompose {
                approvals.authorize(BuildAuthorizationRequest(actor, session.server, session.world, area, operation), services)
            }.thenApply { decision ->
                require(decision.allowed()) { decision.reason().take(256).ifBlank { "审批拒绝本次操作" } }
            }
        }

    private fun compilePlan(actor: UUID, session: BuildSession, input: JsonObject): CompletableFuture<Plan> =
        onIo { compiler.compile(session, input) { it } }.thenCompose { plan ->
            val states = plan.blocks.map { it.state }.distinct()
            val canonical = linkedMapOf<String, String>()
            val done = CompletableFuture<Unit>()
            val needsNbt = states.any { BlockPayload.nbt(it) != null }
            onMain {
                if (needsNbt) requireNbtPermission(actor)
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
        require(action in setOf("session", "status", "plan", "execute", "commit", "history", "restore", "rollback", "list_sessions", "resume_session", "set_requirement", "read_heightmap", "read_blocks", "expand")) { "未知操作" }
        val readFields = setOf("action", "min_x", "min_y", "min_z", "max_x", "max_y", "max_z", "step")
        val fields = when (action) {
            "read_heightmap" -> readFields
            "read_blocks" -> readFields + "format"
            "set_requirement" -> setOf("action", "requirement")
            "plan" -> setOf("action", "plan")
            "execute" -> setOf("action", "plan_id")
            "restore" -> setOf("action", "commit_id")
            "rollback" -> setOf("action", "task_id")
            "commit" -> setOf("action", "message")
            "expand" -> setOf("action", "direction", "blocks")
            else -> setOf("action")
        }
        require(input.keySet().all { it in fields }) { "请求含未知字段" }
        if (action == "expand") return expandFromMcp(actor, sessionId, request, raw, credential, input)
        if (action == "list_sessions") return onMain {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            val player = requireNotNull(Bukkit.getPlayer(actor)) { "玩家需要在线" }
            require(player.hasPermission("easybuildai.command.status")) { "缺少操作权限" }
        }.thenCompose { onIo {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            operations.listSessions(actor, requireNotNull(pairing).serverId)
        } }
        if (action == "read_heightmap" || action == "read_blocks") {
            return onIo { requireNotNull(store.find(sessionId)) { "会话不存在" } }.thenCompose { session ->
                readWorld(actor, session, credential, input, action == "read_heightmap")
            }
        }
        return onMain {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            val session = requireNotNull(store.find(sessionId)) { "会话不存在" }
            permission(actor, action, session)
            session
        }.thenCompose { initial ->
            val planFuture = if (action == "plan") compilePlan(actor, initial, input.getAsJsonObject("plan"))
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
                        "session", "status" -> operations.status(sessionId).apply {
                            if (plugin.config.getBoolean("world-preview.enabled", true)) addProperty("world_preview", true)
                        }
                        "resume_session" -> operations.resume(actor, sessionId).apply {
                            if (plugin.config.getBoolean("world-preview.enabled", true)) addProperty("world_preview", true)
                        }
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
    private fun readWorld(actor: UUID, session: BuildSession, credential: Pair<String, Long>, input: JsonObject, overview: Boolean): CompletableFuture<JsonObject> = onMain {
        fun verifyRead() {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            val current = requireNotNull(store.find(session.id)) { "会话不存在" }
            require(current.state == "ACTIVE") { "会话已结束" }
            require(current.areas == session.areas && current.world == session.world) { "会话范围变化" }
            permission(actor, "read_blocks", current)
            world.validate(current)
        }

        verifyRead()
        val region = ReadRegion.parse(input)
        val format = ReadFormat.parse(overview, input)
        val bounds = session.region
        val config = plugin.config
        val maxSamples = if (format == ReadFormat.COLUMNS) config.getInt("world-read.max-column-samples", 65536)
            else config.getInt("world-read.max-samples", 16384)
        val relativeAreas = session.areas.map { it.relativeTo(bounds) }
        region.validate(relativeAreas.envelope(),
            config.getLong("world-read.max-volume", 262144).coerceIn(1, 1000000),
            maxSamples.coerceIn(1, 262144),
            config.getInt("world-read.min-step", 1).coerceAtLeast(1), overview)
        require(region.asRegion().coveredBy(relativeAreas)) { "读取范围超出施工范围或跨越未获批空隙" }
        val chunks = region.sampledChunks(bounds.minX(), bounds.minZ(), config.getInt("world-read.max-chunks", 128).coerceIn(1, 256))
        require(reading == null) { "已有读取正在执行，请稍后重试" }
        val now = System.nanoTime()
        val remaining = nextRead[actor]?.let { it - now } ?: 0
        require(remaining <= 0) {
            val waitMillis = TimeUnit.NANOSECONDS.toMillis(remaining) + 1
            "读取过于频繁，请等待至少 ${waitMillis}ms 后再重试"
        }
        nextRead.entries.removeIf { now - it.value >= 0 }
        nextRead[actor] = now + TimeUnit.MILLISECONDS.toNanos(config.getLong("world-read.interval-millis", 500).coerceIn(1, 60000))
        val result = CompletableFuture<JsonObject>()
        val perTick = config.getInt("world-read.chunks-per-tick", 1).coerceIn(1, 8)
        val budget = TimeUnit.MILLISECONDS.toNanos(config.getLong("world-read.tick-budget-millis", 2).coerceIn(1, 10))
        val maxBytes = config.getInt("world-read.max-response-bytes", 2097152).coerceIn(1024, 3000000)
        val deadline = now + TimeUnit.SECONDS.toNanos(20)
        val snapshots = HashMap<Pair<Int, Int>, ChunkSnapshot>()
        var cursor = 0
        var scanning: CompletableFuture<JsonObject>? = null

        fun complete(value: JsonObject?, failure: Exception?) {
            readTimer?.cancel()
            readTimer = null
            reading = null
            if (failure != null) result.completeExceptionally(failure) else result.complete(requireNotNull(value))
        }

        readTimer = plugin.server.scheduler.runTaskTimer(plugin, Runnable {
            try {
                check(!closed && System.nanoTime() - deadline < 0) { "读取已关闭或超时，请缩小范围" }
                val pending = scanning
                if (pending != null) {
                    if (pending.isDone) {
                        verifyRead()
                        complete(pending.join(), null)
                    }
                    return@Runnable
                }
                verifyRead()
                val start = System.nanoTime()
                var captured = 0
                while (cursor < chunks.size && captured < perTick &&
                    (captured == 0 || System.nanoTime() - start < budget)) {
                    val chunk = chunks[cursor++]
                    snapshots[chunk] = world.snapshotLoadedChunk(session, chunk.first, chunk.second)
                    captured++
                }
                if (cursor == chunks.size) {
                    // The main thread no longer mutates this map after handing it to the reader.
                    scanning = CompletableFuture.supplyAsync({
                        val scan = WorldReadScan(region, format)
                        val readBlock = { block: Voxel ->
                            val x = bounds.minX() + block.x
                            val z = bounds.minZ() + block.z
                            snapshots.getValue((x shr 4) to (z shr 4))
                                .getBlockData(x and 15, bounds.minY() + block.y, z and 15).asString
                        }
                        var count = 0
                        while (!scan.done) {
                            if (count++ % 1024 == 0) {
                                check(!result.isDone && !Thread.currentThread().isInterrupted && System.nanoTime() - deadline < 0) {
                                    "读取已关闭或超时，请缩小范围"
                                }
                            }
                            scan.next(readBlock, maxBytes)
                        }
                        scan.result(session)
                    }, readIo)
                }
            } catch (failure: Exception) {
                complete(null, failure)
            }
        }, 1, 1)
        reading = result
        result
    }.thenCompose { it }

    fun finish(actor: UUID, id: UUID): CompletableFuture<String> = onMain {
        val player = requireNotNull(Bukkit.getPlayer(actor)) { "玩家需要在线" }
        require(player.hasPermission("easybuildai.command.finish")) { "缺少操作权限" }
    }.thenCompose { onIo { operations.finish(actor, id) } }

    fun reopen(actor: UUID, id: UUID): CompletableFuture<BuildSession> = onIo {
        operations.access(actor, id).also {
            require(it.state == "CLOSED" && !store.busy(id)) { "只能重新开启已结束且无任务的会话" }
            require(!store.conflicts(it.world, it.areas, it.id)) { "原选区与其他活动施工会话重叠" }
        }
    }.thenCompose { session ->
        onMain {
            permission(actor, "reopen", session)
            world.validate(session)
            requireNotNull(pairing?.binding(actor)) to registrations()
        }.thenCompose { (binding, services) ->
            approveRegions(actor, session, session.areas, BuildOperation.CREATE_SESSION, services)
                .thenCompose { onMain {
                    permission(actor, "reopen", session)
                    require(pairing?.binding(actor) == binding && registrations() == services) { "审批期间授权或服务发生变化" }
                    world.validate(session)
                } }.thenCompose { onIo {
                    require(pairing?.binding(actor) == binding) { "配对授权已变化" }
                    operations.reopen(session)
                } }
        }
    }

    private fun expandFromMcp(actor: UUID, id: UUID, request: UUID, raw: String,
                              credential: Pair<String, Long>, input: JsonObject): CompletableFuture<JsonObject> {
        val directionValue = input.get("direction")
        require(directionValue?.isJsonPrimitive == true && directionValue.asJsonPrimitive.isString) { "缺少扩展方向" }
        val direction = requireNotNull(ExpansionDirection.parse(directionValue.asString)) { "方向须为 east、west、up、down、south 或 north" }
        val blocks = input.get("blocks")?.toString()?.toIntOrNull()
        require(blocks != null && blocks in 1..60_000_000) { "扩展格数必须为正整数且不超过 60000000" }
        val digest = cn.infnetwork.easybuildai.pairing.SignedRequest.digest(raw)
        return onMain {
            require(pairing?.binding(actor) == credential) { "配对授权已变化" }
            permission(actor, "expand", operations.access(actor, id))
            operations.aiExpansion.authorize(actor)
        }.thenCompose { consent ->
            fun verify() {
                require(pairing?.binding(actor) == credential) { "配对授权已变化" }
                operations.aiExpansion.verify(actor, consent)
            }
            onIo {
                verify()
                operations.receipt(actor, id, "expand", request, digest)
            }.thenCompose { previous ->
                if (previous != null) CompletableFuture.completedFuture(previous)
                else expandApproved(actor, id, { direction.slabs(it.areas, blocks) }, ::verify) { session, additions ->
                    operations.retry(actor, id, "expand", request, digest) {
                        operations.expand(session, additions)
                        operations.status(id)
                    }
                }
            }
        }
    }

    fun expand(actor: UUID, id: UUID, selection: (BuildSession) -> List<BuildRegion>): CompletableFuture<BuildSession> =
        expandApproved(actor, id, selection, {}) { session, additions -> operations.expand(session, additions) }

    private fun <T> expandApproved(actor: UUID, id: UUID, selection: (BuildSession) -> List<BuildRegion>,
                                    verify: () -> Unit, accept: (BuildSession, List<BuildRegion>) -> T): CompletableFuture<T> = onIo {
        verify()
        val session = operations.access(actor, id)
        session to operations.prepareExpansion(session, selection(session))
    }.thenCompose { (session, additions) ->
        val expanded = session.copy(extraRegions = session.extraRegions.orEmpty() + additions)
        onMain {
            verify()
            permission(actor, "expand", session)
            world.validate(expanded)
            requireNotNull(pairing?.binding(actor)) to registrations()
        }.thenCompose { (binding, services) ->
            approveRegions(actor, session, additions, BuildOperation.CREATE_SESSION, services)
                .thenCompose { onMain {
                    verify()
                    permission(actor, "expand", session)
                    require(pairing?.binding(actor) == binding && registrations() == services) { "审批期间授权或服务发生变化" }
                    world.validate(expanded)
                } }.thenCompose { onIo {
                    store.db.transaction {
                        verify()
                        require(pairing?.binding(actor) == binding) { "配对授权已变化" }
                        accept(session, additions)
                    }
                } }
        }
    }

    fun delete(id: UUID, actor: UUID): CompletableFuture<Unit> = onMain {
        val player = requireNotNull(Bukkit.getPlayer(actor)) { "玩家需要在线" }
        require(player.hasPermission("easybuildai.admin.session.delete")) { "缺少永久删除权限" }
    }.thenCompose { onIo {
        store.db.transaction {
            requireNotNull(store.find(id)) { "会话不存在" }
            operations.delete(id, "admin:$actor")
        }
        plugin.logger.info("管理员 $actor 永久删除建筑会话 $id")
    } }
    override fun close() {
        closed = true
        reading?.completeExceptionally(IllegalStateException("插件正在关闭"))
        reading = null
        readTimer?.cancel()
        readTimer = null
        readIo.shutdownNow()
        timer.cancel()
        lifecycleTimer?.cancel()
        engine.close()
        io.shutdown()
        if (!io.awaitTermination(5, TimeUnit.SECONDS)) io.shutdownNow()
        engine.recover()
        store.close()
    }
}
