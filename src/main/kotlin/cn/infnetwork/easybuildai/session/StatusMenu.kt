package cn.infnetwork.easybuildai.session

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.chat.chatLines
import cn.infnetwork.easybuildai.command.SessionRef
import cn.infnetwork.easybuildai.construction.BuildOperations
import cn.infnetwork.easybuildai.construction.BuildRuntime
import cn.infnetwork.easybuildai.construction.BuildTask
import cn.infnetwork.easybuildai.pairing.PairingService
import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.logging.Level

internal class StatusMenu(
    private val plugin: JavaPlugin,
    private val store: SessionStore,
    private val runtime: BuildRuntime,
    private val pairing: PairingService?,
) : Listener, AutoCloseable {
    @CommandHandler(path = "/easybuildai status", description = "打开建筑会话列表",
        permission = LIST_PERMISSION, allowConsole = false)
    fun statusList(player: Player) = openList(player, 0)

    @CommandHandler(path = "/easybuildai status <uuid>", description = "打开施工会话详情",
        permission = DETAIL_PERMISSION, allowConsole = false)
    fun statusDetail(player: Player, uuid: SessionRef) = openDetail(player, uuid.id)

    private fun openList(player: Player, requestedPage: Int) {
        val viewer = player.uniqueId
        load(player, "EasyBuildAi · 建筑会话", LIST_PERMISSION, {
            store.all().filter { it.player == viewer }.sortedByDescending { it.created }
        }) { menu, sessions ->
            val pages = maxOf(1, (sessions.size + PAGE_SIZE - 1) / PAGE_SIZE)
            val page = requestedPage.coerceIn(0, pages - 1)
            if (sessions.isEmpty()) menu.item(22, Material.MAP, "暂无建筑会话", listOf("选择施工范围后执行 /ebai start"))
            sessions.drop(page * PAGE_SIZE).take(PAGE_SIZE).forEachIndexed { slot, session ->
                val (icon, state) = sessionState(session.state)
                val lore = listOf(state, "区域 ${session.areas.size} 个", session.id.toString())
                if (player.hasPermission(DETAIL_PERMISSION)) {
                    menu.item(slot, icon, session.name, lore + "点击查看工程详情") { openDetail(player, session.id, page) }
                } else menu.item(slot, icon, session.name, lore)
            }
            if (page > 0) menu.item(45, Material.ARROW, "上一页") { openList(player, page - 1) }
            menu.item(48, Material.PAPER, "第 ${page + 1} / $pages 页", listOf("共 ${sessions.size} 个会话"))
            menu.item(49, Material.SUNFLOWER, "刷新") { openList(player, page) }
            if (page + 1 < pages) menu.item(53, Material.ARROW, "下一页") { openList(player, page + 1) }
        }
    }

    private fun openDetail(player: Player, id: UUID, returnPage: Int = 0) {
        val viewer = player.uniqueId
        load(player, "EasyBuildAi · 工程状态", DETAIL_PERMISSION, {
            accessibleSession(viewer, id) to BuildOperations(store).tasks(id).sortedByDescending { it.created }
        }) { menu, (session, tasks) ->
            val (icon, state) = sessionState(session.state)
            val origin = session.region
            val world = Bukkit.getWorld(session.world)?.name ?: session.world.toString()
            menu.item(4, icon, session.name, listOf(state, "世界 $world",
                "固定原点 ${min(origin)}", session.id.toString()))
            menu.item(10, Material.COMPASS, "施工范围", listOf("点击查看 ${session.areas.size} 个区域")) {
                openRegions(player, id, returnPage)
            }
            if (player.hasPermission("easybuildai.command.teleport")) {
                menu.item(12, Material.ENDER_PEARL, "传送到工程") { runCommand(player, "tp $id") }
            }
            if (player.hasPermission("easybuildai.command.name")) {
                menu.item(14, Material.NAME_TAG, "修改建筑名称") { runCommand(player, "name $id") }
            }
            if (session.state == "ACTIVE") {
                menu.item(16, Material.WRITABLE_BOOK, "恢复施工", listOf("在聊天栏复制恢复提示词")) {
                    runCommand(player, "resume $id")
                }
            }
            menu.item(11, Material.BOOKSHELF, "版本历史", listOf("查看保存的版本，预览或回溯")) {
                openHistory(player, id, returnPage)
            }
            val idle = tasks.none { it.busy() }
            if (idle && tasks.none { it.pending.isNotEmpty() } && player.hasPermission("easybuildai.command.commit")) {
                menu.item(13, Material.WRITTEN_BOOK, "手动提交当前进度", listOf("提交后可在版本历史中回溯")) {
                    runCommand(player, "commit $id")
                }
            }
            if (session.state == "ACTIVE" && player.hasPermission("easybuildai.command.expand")) {
                menu.item(15, Material.WOODEN_AXE, "并入当前选区", listOf("使用当前 WorldEdit 选区提交扩区审批")) {
                    runCommand(player, "expand $id")
                }
            }
            val back = { openDetail(player, id, returnPage) }
            if (session.state == "ACTIVE" && player.hasPermission("easybuildai.command.finish")) {
                menu.item(17, Material.REDSTONE, "结束施工") {
                    confirm(player, "结束施工", "停止后续施工并释放选区，保留历史", "finish $id", back)
                }
            }
            if (session.state == "CLOSED" && player.hasPermission("easybuildai.command.reopen")) {
                menu.item(17, Material.LIME_DYE, "重新开启施工", listOf("提交原施工范围重新审批")) {
                    runCommand(player, "reopen $id")
                }
            }
            if (tasks.isEmpty()) menu.item(22, Material.PAPER, "暂无施工任务", listOf("提交施工计划后在这里查看进度"))
            tasks.take(27).forEachIndexed { index, task ->
                val (material, label) = taskStatus(task)
                menu.item(index + 18, material, label, taskLore(task) + "点击查看任务详情") {
                    openTask(player, id, task.id, returnPage)
                }
            }
            if (player.hasPermission(LIST_PERMISSION)) {
                menu.item(45, Material.ARROW, "返回会话列表") { openList(player, returnPage) }
            }
            menu.item(49, Material.SUNFLOWER, "刷新", listOf("显示最近 ${minOf(tasks.size, 27)} / ${tasks.size} 项任务"), back)
            menu.item(53, Material.BOOK, "聊天详情", listOf("在聊天栏复制工程 UUID")) {
                runCommand(player, "status $id chat")
            }
        }
    }

    private fun taskStatus(task: BuildTask): Pair<Material, String> {
        val (material, label) = when (task.state) {
            "COMPLETED" -> Material.LIME_DYE to "已完成"
            "FAILED" -> Material.RED_DYE to "失败"
            "CANCELLED" -> Material.GRAY_DYE to "已取消"
            "INTERRUPTED" -> Material.RED_DYE to "已中断"
            "RUNNING" -> Material.CLOCK to "进行中"
            "VALIDATING" -> Material.SPYGLASS to "校验中"
            "QUEUED" -> Material.YELLOW_DYE to "排队中"
            else -> Material.PAPER to task.state
        }
        val kind = when (task.kind) {
            "BUILD" -> "施工"
            "ROLLBACK" -> "回滚"
            "RESTORE" -> "回溯"
            else -> task.kind
        }
        return material to "$kind · $label"
    }

    private fun taskLore(task: BuildTask) = buildList {
        add("进度 ${task.cursor} / ${task.blocks.size} 方块")
        if (task.conflicts > 0) add("冲突 ${task.conflicts} 处")
        add(task.id.toString())
        if (task.error.isNotBlank()) addAll(chatLines(task.error.take(256)))
    }

    private fun openTask(player: Player, id: UUID, taskId: UUID, returnPage: Int) {
        val viewer = player.uniqueId
        load(player, "EasyBuildAi · 任务详情", DETAIL_PERMISSION, {
            val session = accessibleSession(viewer, id)
            val tasks = runtime.operations.tasks(id)
            val task = requireNotNull(tasks.find { it.id == taskId }) { "找不到施工任务。" }
            val canRollback = session.state != "FINISHING" && tasks.none { it.busy() } &&
                (task.journal.isNotEmpty() || task.pending.isNotEmpty())
            task to canRollback
        }) { menu, (task, canRollback) ->
            val (material, label) = taskStatus(task)
            menu.item(4, material, label, taskLore(task))
            if (canRollback && player.hasPermission("easybuildai.command.restore")) {
                menu.item(22, Material.RECOVERY_COMPASS, "回滚此任务") {
                    confirm(player, "回滚此任务", "按任务记录撤销该任务的方块改动", "rollback $id $taskId") {
                        openTask(player, id, taskId, returnPage)
                    }
                }
            }
            menu.item(45, Material.ARROW, "返回工程状态") { openDetail(player, id, returnPage) }
            menu.item(49, Material.SUNFLOWER, "刷新") { openTask(player, id, taskId, returnPage) }
        }
    }

    private fun openHistory(player: Player, id: UUID, returnPage: Int, requestedPage: Int = 0) {
        val viewer = player.uniqueId
        load(player, "EasyBuildAi · 版本历史", DETAIL_PERMISSION, {
            val session = accessibleSession(viewer, id)
            val commits = runtime.operations.history(id).sortedByDescending { it.time }
            commits.map { it.id to it.message } to (session.state != "FINISHING" && !store.busy(id))
        }) { menu, (commits, canRestore) ->
            val pages = maxOf(1, (commits.size + PAGE_SIZE - 1) / PAGE_SIZE)
            val page = requestedPage.coerceIn(0, pages - 1)
            if (commits.isEmpty()) menu.item(22, Material.BOOK, "暂无提交", listOf("可在工程状态页手动提交当前进度"))
            commits.drop(page * PAGE_SIZE).take(PAGE_SIZE).forEachIndexed { slot, (version, message) ->
                val text = chatLines(message.ifBlank { "未填写说明" })
                val lore = text.drop(1) + version.toString()
                if (canRestore && player.hasPermission("easybuildai.command.restore")) {
                    menu.item(slot, Material.WRITTEN_BOOK, text.first(), lore + "点击查看版本操作") {
                        val actions = Menu(player.uniqueId, "EasyBuildAi · 版本操作")
                        val back = { openHistory(player, id, returnPage, page) }
                        actions.item(4, Material.WRITTEN_BOOK, text.first(), lore)
                        actions.item(20, Material.SPYGLASS, "预览回溯") { runCommand(player, "preview $id $version") }
                        actions.item(24, Material.RECOVERY_COMPASS, "回溯到此版本") {
                            confirm(player, "回溯到此版本", "提交施工任务，将方块恢复到所选版本", "restore $id $version", back)
                        }
                        actions.item(45, Material.ARROW, "返回版本历史", action = back)
                        player.openInventory(actions.inventory)
                    }
                } else menu.item(slot, Material.WRITTEN_BOOK, text.first(), lore)
            }
            menu.item(45, Material.ARROW, "返回工程状态") { openDetail(player, id, returnPage) }
            if (page > 0) menu.item(47, Material.ARROW, "上一页") { openHistory(player, id, returnPage, page - 1) }
            menu.item(49, Material.SUNFLOWER, "刷新", listOf("第 ${page + 1} / $pages 页")) { openHistory(player, id, returnPage, page) }
            if (page + 1 < pages) menu.item(51, Material.ARROW, "下一页") { openHistory(player, id, returnPage, page + 1) }
        }
    }

    private fun confirm(player: Player, title: String, hint: String, command: String, back: () -> Unit) {
        val menu = Menu(player.uniqueId, "确认 · $title")
        menu.item(13, Material.PAPER, title, listOf(hint))
        menu.item(21, Material.ARROW, "返回", action = back)
        menu.item(23, Material.RED_CONCRETE, "确认$title") { runCommand(player, command) }
        player.openInventory(menu.inventory)
    }

    private fun accessibleSession(viewer: UUID, id: UUID): BuildSession {
        require(pairing?.registered(viewer) == true) { "请先执行 /ebai help 完成配对。" }
        val session = store.find(id)
        require(session != null && session.player == viewer && session.server == pairing.serverId) {
            "找不到可访问的施工会话。"
        }
        return session
    }

    private fun openRegions(player: Player, id: UUID, returnPage: Int) {
        val viewer = player.uniqueId
        load(player, "EasyBuildAi · 施工范围", DETAIL_PERMISSION, {
            accessibleSession(viewer, id)
        }) { menu, session ->
            session.areas.forEachIndexed { index, region ->
                val relative = region.relativeTo(session.region)
                menu.item(index, if (index == 0) Material.LODESTONE else Material.MAP, "区域 ${index + 1}",
                    listOf("相对最小角 ${min(relative)}", "相对最大角 ${relative.maxX()}, ${relative.maxY()}, ${relative.maxZ()}",
                        "尺寸 ${region.width()} × ${region.height()} × ${region.length()}"))
            }
            menu.item(45, Material.ARROW, "返回工程状态") { openDetail(player, id, returnPage) }
            menu.item(49, Material.SUNFLOWER, "刷新") { openRegions(player, id, returnPage) }
        }
    }

    private fun <T> load(player: Player, title: String, permission: String, read: () -> T, render: (Menu, T) -> Unit) {
        if (!player.hasPermission(permission)) return MessageTone.ERROR.send(player, "没有查看权限。")
        val menu = Menu(player.uniqueId, title)
        menu.item(22, Material.CLOCK, "正在读取…")
        player.openInventory(menu.inventory)
        runtime.onIo(read).whenComplete { data, failure ->
            runtime.onMain {
                if (!player.isOnline || player.openInventory.topInventory.holder !== menu) return@onMain
                menu.inventory.clear()
                if (!player.hasPermission(permission)) {
                    player.closeInventory()
                } else if (failure != null) {
                    val cause = failure.cause ?: failure
                    val message = if (cause is IllegalArgumentException) cause.message ?: "无法读取施工会话。" else {
                        plugin.logger.log(Level.WARNING, "无法读取施工会话", cause)
                        "无法读取施工会话，请稍后重试。"
                    }
                    menu.item(22, Material.BARRIER, message)
                } else render(menu, data)
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun click(event: InventoryClickEvent) {
        val menu = event.view.topInventory.holder as? Menu ?: return
        event.isCancelled = true
        val player = event.whoClicked as? Player ?: return
        if (player.uniqueId != menu.viewer || event.click != ClickType.LEFT) return
        val action = menu.actions[event.rawSlot] ?: return
        plugin.server.scheduler.runTask(plugin, Runnable {
            if (player.isOnline && player.openInventory.topInventory.holder === menu) action()
        })
    }

    @EventHandler(ignoreCancelled = true)
    fun drag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is Menu) event.isCancelled = true
    }

    private fun runCommand(player: Player, arguments: String) {
        if (!player.hasPermission(DETAIL_PERMISSION)) return
        player.closeInventory()
        player.performCommand("easybuildai:easybuildai $arguments")
    }

    override fun close() {
        plugin.server.onlinePlayers.filter { it.openInventory.topInventory.holder is Menu }
            .forEach { it.closeInventory() }
    }

    private class Menu(val viewer: UUID, title: String) : InventoryHolder {
        private val backing = Bukkit.createInventory(this, 54, title)
        val actions = mutableMapOf<Int, () -> Unit>()
        override fun getInventory(): Inventory = backing

        fun item(slot: Int, material: Material, title: String, lore: List<String> = emptyList(), action: (() -> Unit)? = null) {
            val stack = ItemStack(material)
            val meta = requireNotNull(stack.itemMeta)
            meta.setDisplayName("${ChatColor.RESET}${if (action != null) ChatColor.AQUA else ChatColor.GOLD}$title")
            meta.lore = lore.map { "${ChatColor.RESET}${ChatColor.GRAY}$it" }
            stack.itemMeta = meta
            backing.setItem(slot, stack)
            if (action != null) actions[slot] = action
        }
    }

    private companion object {
        const val LIST_PERMISSION = "easybuildai.command.sessions"
        const val DETAIL_PERMISSION = "easybuildai.command.status"
        const val PAGE_SIZE = 45

        fun min(region: BuildRegion) = "${region.minX()}, ${region.minY()}, ${region.minZ()}"

        fun sessionState(state: String) = when (state) {
            "ACTIVE" -> Material.GRASS_BLOCK to "进行中"
            "FINISHING" -> Material.CLOCK to "收尾中"
            else -> Material.BOOK to "已结束"
        }
    }
}
