package cn.infnetwork.easybuildai.session

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.api.BuildAuthorizationRequest
import cn.infnetwork.easybuildai.api.BuildOperation
import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.integration.WorldEditSelections
import cn.infnetwork.easybuildai.pairing.PairingService
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import cn.infnetwork.easybuildai.command.FreeText
import cn.infnetwork.easybuildai.command.SessionRef
import cn.infnetwork.easybuildai.command.lifecycleActions
import cn.infnetwork.easybuildai.construction.BuildOperations

internal class SessionCommands(
    private val plugin: JavaPlugin,
    private val publicUrl: String?,
    private val pairing: PairingService?,
    private val store: SessionStore,
    private val approvals: BuildApprovals,
    private val limits: RegionLimits,
    private val runtime: cn.infnetwork.easybuildai.construction.BuildRuntime,
) : AutoCloseable {
    private val pending = mutableSetOf<UUID>()
    @Volatile private var closed = false

    @CommandHandler(path = "/easybuildai start", description = "从当前长方体选区创建施工会话",
        permission = "easybuildai.command.start", allowConsole = false)
    fun start(player: Player) {
        val service = pairing
        val binding = service?.binding(player.uniqueId)
        if (publicUrl == null || service == null || binding == null) {
            return error(player, "请先执行 /ebai help 完成配对；管理员需配置连接地址。")
        }
        if (player.uniqueId in pending) return error(player, "你的开工审批正在进行，请稍候。")
        val region = region(player) ?: return
        val world = player.world.uid
        if (store.conflicts(world, region)) return error(player, "选区与本世界的活动施工会话重叠。")
        val registrations = registrations()
        val request = BuildAuthorizationRequest(player.uniqueId, service.serverId, world, region, BuildOperation.CREATE_SESSION)
        pending.add(player.uniqueId)
        MessageTone.INFO.send(player, "正在审批施工范围，请稍候。")
        approvals.authorize(request, registrations).thenAccept { decision ->
            if (!closed) plugin.server.scheduler.runTask(plugin, Runnable {
                pending.remove(player.uniqueId)
                if (closed || !player.isOnline) return@Runnable
                if (!decision.allowed()) {
                    error(player, decision.reason().take(256).ifBlank { "审批服务拒绝了本次开工。" })
                    return@Runnable
                }
                if (!player.hasPermission("easybuildai.command.start") || service.binding(player.uniqueId) != binding) {
                    error(player, "审批期间权限或配对发生变化，请重新开工。")
                    return@Runnable
                }
                if (registrations() != registrations) {
                    error(player, "审批服务发生变化，请重新开工。")
                    return@Runnable
                }
                val current = region(player) ?: return@Runnable
                if (player.world.uid != world || current != region) {
                    error(player, "审批期间世界或选区发生变化，请重新开工。")
                    return@Runnable
                }
                pending.add(player.uniqueId)
                runtime.onIo { store.create(player.uniqueId, service.serverId, world, region) }.whenComplete { session, failure ->
                    runtime.onMain {
                        pending.remove(player.uniqueId)
                        if (failure != null) {
                            plugin.logger.warning("无法保存施工会话（${failure.javaClass.simpleName}）。")
                            error(player, "无法保存施工会话，本次未开工，请联系管理员。")
                        } else if (session == null) error(player, "选区与本世界的活动施工会话重叠。")
                        else MessageTone.SUCCESS.send(player, "施工会话已创建。",
                            MessageAction("复制开工提示词", "复制后在末尾填写建造需求", ClickEvent(
                                ClickEvent.Action.COPY_TO_CLIPBOARD, session.prompt(publicUrl))),
                            MessageAction.copy("复制 UUID", session.id.toString()))
                    }
                }
            })
        }
    }

    @CommandHandler(path = "/easybuildai expand <uuid>", description = "将当前 WorldEdit 选区并入工程", permission = "easybuildai.command.expand", allowConsole = false)
    fun expandSelection(player: Player, uuid: SessionRef) {
        val selection = region(player) ?: return
        val world = player.world.uid
        expand(player, uuid) { session ->
            require(session.world == world) { "新选区必须与工程在同一世界" }
            listOf(selection)
        }
    }

    @CommandHandler(path = "/easybuildai expand <uuid> <directionAndBlocks>", description = "按指定方向或当前视角扩展，例：west 5 或 5", permission = "easybuildai.command.expand", allowConsole = false)
    fun expandDirection(player: Player, uuid: SessionRef, directionAndBlocks: FreeText) {
        val parts = directionAndBlocks.value.trim().split(Regex("\\s+"))
        val blocks = parts.last().toIntOrNull()
        val direction = when (parts.size) {
            1 -> player.location.direction.let { ExpansionDirection.fromView(it.x, it.y, it.z) }
            2 -> ExpansionDirection.parse(parts.first())
            else -> null
        }
        if (direction == null || blocks == null || blocks <= 0) {
            return error(player, "用法：/ebai expand <UUID> [north|south|east|west|up|down] <格数>")
        }
        expand(player, uuid) { session -> direction.slabs(session.areas, blocks) }
    }

    private fun expand(player: Player, uuid: SessionRef, selection: (BuildSession) -> List<BuildRegion>) {
        MessageTone.INFO.send(player, "正在审批新增施工范围，请稍候。")
        runtime.expand(player.uniqueId, uuid.id, selection).whenComplete { _, failure -> runtime.onMain {
            if (failure != null) error(player, (failure.cause?.message ?: failure.message ?: "扩展失败").take(256))
            else MessageTone.SUCCESS.send(player, "施工范围已扩展，原点不变。",
                MessageAction("查看新范围", "查看最新的相对范围", ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ebai status ${uuid.id}")))
        } }
    }

    @CommandHandler(path = "/easybuildai status <uuid> chat", description = "在聊天栏查看施工会话详情",
        permission = "easybuildai.command.status", allowConsole = false)
    fun status(player: Player, uuid: SessionRef) {
        val id = uuid.id
        if (pairing?.registered(player.uniqueId) != true) return error(player, "请先完成配对。")
        val session = store.find(id)
        if (session == null || session.player != player.uniqueId || session.server != pairing.serverId) {
            return error(player, "找不到可访问的施工会话。")
        }
        val r = session.region
        MessageTone.HEADING.send(player, session.name, MessageAction.copy("复制 UUID", session.id.toString()))
        val (state, tone) = when (session.state) {
            "ACTIVE" -> "活跃" to MessageTone.SUCCESS
            "FINISHING" -> "收尾中" to MessageTone.WARNING
            else -> "已结束" to MessageTone.DETAIL
        }
        tone.send(player, "状态：$state", *lifecycleActions(player, session))
        MessageTone.DETAIL.send(player, "世界：${session.world}")
        MessageTone.DETAIL.send(player, "固定原点：${r.minX()}, ${r.minY()}, ${r.minZ()}")
        session.areas.forEachIndexed { index, area ->
            val relative = area.relativeTo(r)
            MessageTone.DETAIL.send(player, "区域 ${index + 1}：(${relative.minX()}, ${relative.minY()}, ${relative.minZ()}) → (${relative.maxX()}, ${relative.maxY()}, ${relative.maxZ()})")
        }
        if (session.state == "ACTIVE" && publicUrl != null) {
            val progress = BuildOperations(store).tasks(id).joinToString("；") { "${it.id} ${it.state} ${it.cursor}/${it.blocks.size}" }.ifBlank { "尚无任务" }
            MessageTone.INFO.send(player, "可续接原施工。", MessageAction.copy("复制恢复提示词", session.resumePrompt(publicUrl, progress)))
        }
        val tasks = BuildOperations(store).tasks(id).takeLast(5)
        if (tasks.isNotEmpty()) MessageTone.HEADING.send(player, "近期任务")
        tasks.forEach { task ->
            val (taskState, taskTone) = when (task.state) {
                "COMPLETED" -> "完成" to MessageTone.SUCCESS
                "FAILED" -> "失败" to MessageTone.ERROR
                "CANCELLED" -> "已取消" to MessageTone.WARNING
                "RUNNING" -> "执行中" to MessageTone.INFO
                "QUEUED" -> "排队中" to MessageTone.INFO
                else -> task.state to MessageTone.DETAIL
            }
            taskTone.send(player, "$taskState · ${task.cursor}/${task.blocks.size} 方块",
                MessageAction.copy("复制任务 ID", task.id.toString()))
            if (task.conflicts > 0) MessageTone.WARNING.send(player, "${task.conflicts} 处冲突")
            task.error.takeIf { it.isNotBlank() }?.let { MessageTone.ERROR.send(player, it) }
        }
    }

    @CommandHandler(path = "/easybuildai resume", description = "恢复唯一的活动施工会话",
        permission = "easybuildai.command.status", allowConsole = false)
    fun resume(player: Player) {
        if (pairing?.registered(player.uniqueId) != true) return error(player, "请先完成配对。")
        val candidates = store.all().filter { it.player == player.uniqueId && it.server == pairing.serverId && it.state == "ACTIVE" }
        if (candidates.size == 1) return resume(player, SessionRef(candidates.single().id))
        if (candidates.isEmpty()) return error(player, "没有可恢复的活动会话。")
        MessageTone.INFO.send(player, "请选择要恢复的会话：")
        candidates.forEach { session -> MessageTone.DETAIL.send(player, session.name,
            MessageAction("恢复 ${session.id}", "复制此会话的恢复提示词", ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ebai resume ${session.id}"))) }
    }

    @CommandHandler(path = "/easybuildai resume <uuid>", description = "复制原施工会话的恢复提示词",
        permission = "easybuildai.command.status", allowConsole = false)
    fun resume(player: Player, uuid: SessionRef) {
        if (pairing?.registered(player.uniqueId) != true) return error(player, "请先完成配对。")
        val session = store.find(uuid.id)
        if (session == null || session.player != player.uniqueId || session.server != pairing.serverId) {
            return error(player, "找不到可访问的施工会话。")
        }
        if (session.state != "ACTIVE") return error(player, "会话已结束，仍可查询历史或回溯。")
        val address = publicUrl ?: return error(player, "管理员需配置连接地址。")
        val progress = BuildOperations(store).tasks(session.id).joinToString("；") { "${it.id} ${it.state} ${it.cursor}/${it.blocks.size}" }.ifBlank { "尚无任务" }
        MessageTone.SUCCESS.send(player, "已找到原施工会话。", MessageAction.copy("复制恢复提示词", session.resumePrompt(address, progress)))
    }

    private fun registrations(): List<ApprovalService> = plugin.server.servicesManager
        .getRegistrations(BuildAuthorizationProvider::class.java)
        .map { ApprovalService(it.plugin.name, it.priority.ordinal, it.provider) }

    private fun region(player: Player): BuildRegion? {
        if (!plugin.server.pluginManager.isPluginEnabled("WorldEdit")) {
            error(player, "WorldEdit 未安装或未启用，无法读取选区。")
            return null
        }
        val selection = try {
            WorldEditSelections.current(player)
        } catch (_: LinkageError) {
            error(player, "WorldEdit 版本不兼容，无法读取选区。")
            return null
        } catch (_: RuntimeException) {
            error(player, "无法读取 WorldEdit 选区，请重新圈选。")
            return null
        }
        if (selection == null || !selection.cuboid || selection.worldName != player.world.name) {
            error(player, "请在当前世界建立完整的 WorldEdit 长方体选区。")
            return null
        }
        val min = selection.minimum
        val max = selection.maximum
        val region = BuildRegion(min.x, min.y, min.z, max.x, max.y, max.z)
        val world = player.world
        val border = world.worldBorder
        val reason = limits.validate(region, world.minHeight, world.maxHeight,
            border.center.x, border.center.z, border.size)
        if (reason != null) {
            error(player, reason)
            return null
        }
        return region
    }

    private fun error(player: Player, reason: String) = MessageTone.ERROR.send(player, reason)

    override fun close() { closed = true }
}
