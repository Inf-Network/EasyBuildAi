package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.construction.BuildRuntime
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.SessionStore
import com.google.gson.JsonObject
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID

internal class BuildCommands(private val plugin: JavaPlugin, private val store: SessionStore, private val runtime: BuildRuntime, private val nameAnvil: NameAnvil, private val preview: RestorePreview) {
    private val confirmations = mutableMapOf<UUID, Pair<UUID, Long>>()
    @CommandHandler(path = "/easybuildai sessions", description = "查看自己创建的所有建筑会话", permission = "easybuildai.command.sessions", allowConsole = false)
    fun sessions(player: Player) = sessionsPage(player, 1)
    @CommandHandler(path = "/easybuildai sessions <page>", description = "分页查看建筑会话", permission = "easybuildai.command.sessions", allowConsole = false)
    fun sessionsPage(player: Player, page: Int) {
        val own = store.all().filter { it.player == player.uniqueId }.sortedByDescending { it.created }
        val pages = maxOf(1, (own.size + 7) / 8)
        if (page !in 1..pages) return MessageTone.ERROR.send(player, "页码应在 1..$pages 内。")
        MessageTone.HEADING.send(player, "我的建筑会话 · ${own.size} 个 · $page/$pages 页")
        own.drop((page - 1) * 8).take(8).forEach { session ->
            val (state, tone) = when (session.state) {
                "ACTIVE" -> "活跃" to MessageTone.SUCCESS
                "FINISHING" -> "收尾中" to MessageTone.WARNING
                else -> "已结束" to MessageTone.DETAIL
            }
            MessageTone.INFO.send(player, session.name)
            if (session.state == "ACTIVE") MessageTone.INFO.send(player, "续接施工", action("复制恢复提示词", "/ebai resume ${session.id}"))
            tone.send(player, state + if (store.busy(session.id)) " · 任务进行中" else "",
                action("查看", "/ebai status ${session.id}"),
                action("传送", "/ebai tp ${session.id}"),
                action("命名", "/ebai name ${session.id}"),
                *lifecycleActions(player, session))
        }
        if (page < pages) MessageTone.INFO.send(player, "还有更多会话", action("下一页", "/ebai sessions ${page + 1}"))
        if (player.hasPermission("easybuildai.command.undelete")) {
            MessageTone.INFO.send(player, "已删除的工程", action("打开回收站", "/ebai trash"))
        }
    }
    @CommandHandler(path = "/easybuildai status", description = "列出自己的建筑会话", permission = "easybuildai.command.sessions", allowConsole = false)
    fun statusList(player: Player) = sessions(player)
    @CommandHandler(path = "/easybuildai name <uuid>", description = "打开建筑命名铁砧", permission = "easybuildai.command.name", allowConsole = false)
    fun nameAnvil(player: Player, uuid: SessionRef) {
        val session = store.find(uuid.id)
        if (session == null || session.player != player.uniqueId) return MessageTone.ERROR.send(player, "找不到自己的建筑会话。")
        nameAnvil.open(player, session.name) { saveName(player, uuid, it) }
    }

    @CommandHandler(path = "/easybuildai name <uuid> <name>", description = "设置或修改自己的建筑名称", permission = "easybuildai.command.name", allowConsole = false)
    fun name(player: Player, uuid: SessionRef, name: FreeText) = saveName(player, uuid, name.value)

    private fun saveName(player: Player, uuid: SessionRef, text: String) {
        if (!player.hasPermission("easybuildai.command.name")) return MessageTone.ERROR.send(player, "没有命名权限。")
        val session = store.find(uuid.id)
        if (session == null || session.player != player.uniqueId) return MessageTone.ERROR.send(player, "找不到自己的建筑会话。")
        val value = validatedBuildName(text)
            ?: return MessageTone.ERROR.send(player, "名称为 1–48 字符，不能包含控制字符或颜色代码。")
        runtime.onIo {
            try {
                store.db.transaction {
                    val current = requireNotNull(store.find(uuid.id)) { "会话已删除" }
                    require(current.player == player.uniqueId)
                    store.save(current.copy(name = value))
                }
                runtime.onMain { MessageTone.SUCCESS.send(player, "建筑已命名为：$value") }
            } catch (_: Exception) { runtime.onMain { MessageTone.ERROR.send(player, "名称保存失败。") } }
        }
    }
    @CommandHandler(path = "/easybuildai tp <uuid>", description = "安全传送到自己的建筑会话", permission = "easybuildai.command.teleport", allowConsole = false)
    fun teleport(player: Player, uuid: SessionRef) {
        val session = store.find(uuid.id)
        if (session == null || session.player != player.uniqueId) return MessageTone.ERROR.send(player, "找不到自己的建筑会话。")
        val world = plugin.server.getWorld(session.world) ?: return MessageTone.ERROR.send(player, "建筑世界未加载，无法传送。")
        val r = session.region
        val centerX = (r.minX().toLong() + r.maxX()) / 2.0
        val centerZ = (r.minZ().toLong() + r.maxZ()) / 2.0
        val hazards = setOf("LAVA", "FIRE", "SOUL_FIRE", "MAGMA_BLOCK", "CACTUS", "CAMPFIRE", "SOUL_CAMPFIRE", "SWEET_BERRY_BUSH", "POWDER_SNOW", "WITHER_ROSE", "END_PORTAL", "NETHER_PORTAL")
        for (dx in -2..2) for (dz in -2..2) {
            val x = kotlin.math.floor(centerX).toInt() + dx; val z = kotlin.math.floor(centerZ).toInt() + dz
            if (x < r.minX() || x > r.maxX() || z < r.minZ() || z > r.maxZ()) continue
            // Search one column around the region's top; never alter blocks to force a landing.
            val top = minOf(world.maxHeight - 2, r.maxY() + 3)
            val bottom = maxOf(world.minHeight + 1, r.minY() - 3)
            for (y in top downTo bottom) {
                val feet = world.getBlockAt(x, y, z); val head = world.getBlockAt(x, y + 1, z); val floor = world.getBlockAt(x, y - 1, z)
                val landing = Location(world, x + 0.5, y.toDouble(), z + 0.5, player.location.yaw, player.location.pitch)
                if (world.worldBorder.isInside(landing) && feet.isPassable && head.isPassable && !feet.isLiquid && !head.isLiquid &&
                    floor.type.isOccluding && floor.boundingBox.maxY <= y.toDouble() && listOf(feet, head, floor).none { it.type.name in hazards }) {
                    if (player.teleport(landing)) { player.fallDistance = 0f; MessageTone.SUCCESS.send(player, "已传送到 ${session.name}。") }
                    else MessageTone.ERROR.send(player, "传送被取消。")
                    return
                }
            }
        }
        MessageTone.ERROR.send(player, "建筑附近没有安全落点，未传送。")
    }
    @CommandHandler(path = "/easybuildai finish <uuid>", description = "结束施工并保留历史", permission = "easybuildai.command.finish", allowConsole = false)
    fun finish(player: Player, uuid: SessionRef) {
        runtime.finish(player.uniqueId, uuid.id).whenComplete { state, failure -> runtime.onMain {
            when {
                failure != null -> lifecycleError(player, failure)
                state == "FINISHING" -> MessageTone.WARNING.send(player, "正在收尾，停止后续批次后将释放选区。")
                else -> MessageTone.SUCCESS.send(player, "施工已结束，选区已释放，历史已保留。",
                    *lifecycleActions(player, store.find(uuid.id)))
            }
        } }
    }

    @CommandHandler(path = "/easybuildai reopen <uuid>", description = "重新开启已结束的施工会话", permission = "easybuildai.command.reopen", allowConsole = false)
    fun reopen(player: Player, uuid: SessionRef) {
        MessageTone.INFO.send(player, "正在检查原施工范围，请稍候。")
        runtime.reopen(player.uniqueId, uuid.id).whenComplete { _, failure -> runtime.onMain {
            if (failure != null) lifecycleError(player, failure)
            else MessageTone.SUCCESS.send(player, "已重新开启原施工会话。",
                action("复制恢复提示词", "/ebai resume ${uuid.id}"))
        } }
    }

    private fun lifecycleError(player: Player, failure: Throwable) =
        MessageTone.ERROR.send(player, (failure.cause?.message ?: failure.message ?: "操作失败").take(256))

    @CommandHandler(path = "/easybuildai commit <uuid>", description = "保存建筑提交", permission = "easybuildai.command.commit", allowConsole = false)
    fun commit(player: Player, uuid: SessionRef) = call(player, uuid, "commit")
    @CommandHandler(path = "/easybuildai commit <uuid> <message>", description = "保存带说明的建筑提交", permission = "easybuildai.command.commit", allowConsole = false)
    fun commitMessage(player: Player, uuid: SessionRef, message: FreeText) = call(player, uuid, "commit", "message", message.value)
    @CommandHandler(path = "/easybuildai history <uuid>", description = "查看建筑提交历史", permission = "easybuildai.command.status", allowConsole = false)
    fun history(player: Player, uuid: SessionRef) = call(player, uuid, "history")
    @CommandHandler(path = "/easybuildai preview <uuid> <commit>", description = "仅向自己显示回溯预览", permission = "easybuildai.command.restore", allowConsole = false)
    fun preview(player: Player, uuid: SessionRef, commit: CommitRef) {
        val actor = player.uniqueId
        preview.load(player) { runtime.onIo { runtime.operations.previewRestore(actor, uuid.id, commit.id) } }
    }

    @CommandHandler(path = "/easybuildai preview cancel", description = "关闭个人回溯预览", permission = "easybuildai.command.restore", allowConsole = false)
    fun cancelPreview(player: Player) {
        if (preview.clear(player.uniqueId)) MessageTone.INFO.send(player, "已关闭回溯预览。")
    }

    @CommandHandler(path = "/easybuildai restore <uuid> <commit>", description = "回溯到指定建筑提交", permission = "easybuildai.command.restore", allowConsole = false)
    fun restore(player: Player, uuid: SessionRef, commit: CommitRef) {
        preview.clear(player.uniqueId)
        call(player, uuid, "restore", "commit_id", commit.id.toString())
    }
    @CommandHandler(path = "/easybuildai rollback <uuid> <task>", description = "按任务记录回滚", permission = "easybuildai.command.restore", allowConsole = false)
    fun rollback(player: Player, uuid: SessionRef, task: TaskRef) = call(player, uuid, "rollback", "task_id", task.id.toString())
    @CommandHandler(path = "/easybuildai delete <uuid>", description = "将自己的工程移到回收站", permission = "easybuildai.command.delete", allowConsole = false)
    fun softDelete(player: Player, uuid: SessionRef) {
        runtime.moveToTrash(player.uniqueId, uuid.id).whenComplete { _, failure -> runtime.onMain {
            if (failure != null) lifecycleError(player, failure)
            else MessageTone.SUCCESS.send(player, "工程已移到回收站，选区已释放，历史已保留。",
                *lifecycleActions(player, store.findIncludingDeleted(uuid.id)))
        } }
    }

    @CommandHandler(path = "/easybuildai undelete <uuid>", description = "从回收站恢复自己的工程", permission = "easybuildai.command.undelete", allowConsole = false)
    fun undelete(player: Player, uuid: SessionRef) {
        runtime.undelete(player.uniqueId, uuid.id).whenComplete { _, failure -> runtime.onMain {
            if (failure != null) lifecycleError(player, failure)
            else MessageTone.SUCCESS.send(player, "已从回收站恢复为已结束工程。",
                action("查看工程", "/ebai status ${uuid.id}"), *lifecycleActions(player, store.find(uuid.id)))
        } }
    }

    @CommandHandler(path = "/easybuildai trash", description = "查看自己的工程回收站", permission = "easybuildai.command.undelete", allowConsole = false)
    fun trash(player: Player) = trashPage(player, 1)

    @CommandHandler(path = "/easybuildai trash <page>", description = "分页查看工程回收站", permission = "easybuildai.command.undelete", allowConsole = false)
    fun trashPage(player: Player, page: Int) {
        val deleted = store.allIncludingDeleted().filter { it.player == player.uniqueId && it.state == "DELETED" }
            .sortedByDescending { it.activity }
        val pages = maxOf(1, (deleted.size + 7) / 8)
        if (page !in 1..pages) return MessageTone.ERROR.send(player, "页码应在 1..$pages 内。")
        MessageTone.HEADING.send(player, "工程回收站 · ${deleted.size} 个 · $page/$pages 页")
        deleted.drop((page - 1) * 8).take(8).forEach { session ->
            MessageTone.INFO.send(player, session.name, MessageAction.copy("复制 UUID", session.id.toString()),
                *lifecycleActions(player, session))
        }
        if (page < pages) MessageTone.INFO.send(player, "还有更多工程", action("下一页", "/ebai trash ${page + 1}"))
    }

    @CommandHandler(path = "/easybuildai admin session delete <uuid>", description = "确认后永久删除会话及历史", permission = "easybuildai.admin.session.delete", allowConsole = false)
    fun confirmPurgePrompt(player: Player, uuid: SessionRef) {
        val session = store.findIncludingDeleted(uuid.id) ?: return MessageTone.ERROR.send(player, "会话不存在。")
        confirmations[player.uniqueId] = uuid.id to (System.currentTimeMillis() + 30000)
        MessageTone.WARNING.send(player, "将永久删除会话及 ${runtime.operations.history(uuid.id).size} 个提交。\n会话：${session.name}\n世界方块不受影响。",
            action("确认永久删除", "/ebai admin session delete ${uuid.id} confirm"))
    }
    @CommandHandler(path = "/easybuildai admin session delete <uuid> confirm", description = "确认永久删除会话及历史", permission = "easybuildai.admin.session.delete", allowConsole = false)
    fun confirmDelete(player: Player, uuid: SessionRef) {
        val pending = confirmations.remove(player.uniqueId)
        if (pending == null || pending.first != uuid.id || pending.second < System.currentTimeMillis()) return MessageTone.ERROR.send(player, "确认已过期，请重新发起删除。")
        runtime.purge(player.uniqueId, uuid.id).whenComplete { _, failure -> runtime.onMain {
            if (failure == null) MessageTone.SUCCESS.send(player, "已永久删除会话及历史。")
            else MessageTone.ERROR.send(player, failure.cause?.message ?: failure.message ?: "删除失败")
        } }
    }
    private fun call(player: Player, uuid: SessionRef, action: String, key: String? = null, value: String? = null) {
        val input = JsonObject().apply { addProperty("action", action); if (key != null) addProperty(key, value) }
        runtime.handle(player.uniqueId, uuid.id, UUID.randomUUID(), input.toString()).whenComplete { result, failure -> runtime.onMain {
            if (failure != null) MessageTone.ERROR.send(player, (failure.cause?.message ?: failure.message ?: "操作失败").take(256))
            else if (action == "history") {
                val commits = result.getAsJsonArray("commits")
                MessageTone.HEADING.send(player, "建筑提交 · ${commits.size()} 个")
                commits.toList().takeLast(20).forEach { item ->
                    val c = item.asJsonObject
                    val id = c.get("id").asString
                    MessageTone.INFO.send(player, c.get("message").asString.ifBlank { "未填写说明" },
                        action("预览", "/ebai preview ${uuid.id} $id"), action("回溯", "/ebai restore ${uuid.id} $id"),
                        MessageAction.copy("复制 ID", id))
                }
            } else {
                when {
                    result.has("task_id") -> MessageTone.INFO.send(player, "任务已排队。",
                        MessageAction.copy("复制任务 ID", result.get("task_id").asString))
                    result.has("commit_id") -> MessageTone.SUCCESS.send(player, "已保存建筑提交。",
                        MessageAction.copy("复制提交 ID", result.get("commit_id").asString))
                    else -> MessageTone.SUCCESS.send(player, "操作已完成。")
                }
            }
        } }
    }
    private fun action(label: String, command: String) = MessageAction(label, label, ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
}

internal fun lifecycleActions(player: Player, session: BuildSession?): Array<MessageAction> {
    if (session == null) return emptyArray()
    return buildList {
        fun addAction(command: String, label: String, hint: String) {
            if (player.hasPermission("easybuildai.command.$command")) {
                add(MessageAction(label, hint, ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ebai $command ${session.id}")))
            }
        }
        when (session.state) {
            "ACTIVE" -> addAction("finish", "结束施工", "停止后续施工并释放选区，保留历史")
            "CLOSED" -> addAction("reopen", "重新开启", "重新审批并占用原选区")
            "DELETED" -> addAction("undelete", "恢复工程", "恢复为已结束工程")
        }
        if (session.state == "ACTIVE" || session.state == "CLOSED") {
            addAction("delete", "移到回收站", "释放选区，之后可从回收站恢复")
        }
    }.toTypedArray()
}
