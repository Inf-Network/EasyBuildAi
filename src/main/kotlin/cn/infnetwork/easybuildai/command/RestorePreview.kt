package cn.infnetwork.easybuildai.command

import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import net.md_5.bungee.api.chat.ClickEvent
import cn.infnetwork.easybuildai.construction.BlockPayload
import cn.infnetwork.easybuildai.construction.Change
import cn.infnetwork.easybuildai.session.BuildSession
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.block.TileState
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitRunnable
import java.util.UUID

internal class RestorePreview(private val plugin: JavaPlugin) : Listener {
    private class Preview(val player: Player, val world: UUID) {
        val sent = mutableListOf<Location>()
    }

    private val current = mutableMapOf<UUID, Preview>()

    fun load(player: Player, request: () -> java.util.concurrent.CompletableFuture<Pair<BuildSession, List<Change>>>) {
        clear(player.uniqueId)
        val preview = Preview(player, player.world.uid)
        current[player.uniqueId] = preview
        request().whenComplete { result, error ->
            if (!plugin.isEnabled) return@whenComplete
            plugin.server.scheduler.runTask(plugin, Runnable {
                if (current[player.uniqueId] !== preview) return@Runnable
                if (error != null) {
                    clear(player.uniqueId)
                    MessageTone.ERROR.send(player, error.cause?.message ?: error.message ?: "无法读取回溯预览。")
                } else if (!player.hasPermission("easybuildai.command.restore") || result.first.world != player.world.uid) {
                    clear(player.uniqueId)
                    MessageTone.WARNING.send(player, "请在建筑所在世界预览。")
                } else display(preview, result.first, result.second)
            })
        }
    }

    private fun display(preview: Preview, session: BuildSession, changes: List<Change>) {
        val player = preview.player
        val id = player.uniqueId
        val world = player.world
        if (changes.size > 4096) {
            clear(id)
            MessageTone.WARNING.send(player, "变更超过 4096 个方块，暂不支持预览。")
            return
        }
        val region = session.region
        val data = mutableMapOf<String, org.bukkit.block.data.BlockData>()
        var cursor = 0
        object : BukkitRunnable() {
            override fun run() {
                if (current[id] !== preview) { cancel(); return }
                repeat(128) {
                    if (cursor == changes.size) {
                        cancel()
                        if (preview.sent.isEmpty()) {
                            clear(id)
                            MessageTone.INFO.send(player, "当前没有可显示的方块变更。")
                        } else {
                            MessageTone.INFO.send(player, "仅你可见：预览 ${preview.sent.size} 个方块。",
                                MessageAction("退出预览", "恢复显示真实方块", ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ebai preview cancel")))
                            val skipped = changes.size - preview.sent.size
                            if (skipped > 0) MessageTone.DETAIL.send(player, "已跳过 $skipped 个不可预览的方块。")
                            plugin.server.scheduler.runTaskLater(plugin, Runnable {
                                if (current[id] === preview) clear(id)
                            }, 20L * 60)
                        }
                        return
                    }
                    val change = changes[cursor++]
                    val x = region.minX() + change.block.x
                    val y = region.minY() + change.block.y
                    val z = region.minZ() + change.block.z
                    if (!world.isChunkLoaded(x shr 4, z shr 4) || y !in world.minHeight until world.maxHeight) return@repeat
                    val block = world.getBlockAt(x, y, z)
                    if (block.blockData.asString != change.before || block.state is TileState) return@repeat
                    val target = BlockPayload.state(change.after)
                    val state = runCatching { data.getOrPut(target) { Bukkit.createBlockData(target) } }.getOrNull()
                        ?: return@repeat
                    val location = block.location
                    player.sendBlockChange(location, state)
                    preview.sent.add(location)
                }
            }
        }.runTaskTimer(plugin, 1L, 1L)
    }

    fun clear(id: UUID): Boolean {
        val preview = current.remove(id) ?: return false
        val player = preview.player
        if (player.isOnline && player.world.uid == preview.world) {
            val world = player.world
            preview.sent.forEach { location ->
                if (world.isChunkLoaded(location.blockX shr 4, location.blockZ shr 4)) {
                    player.sendBlockChange(location, location.block.blockData)
                }
            }
        }
        return true
    }

    @EventHandler fun quit(event: PlayerQuitEvent) { current.remove(event.player.uniqueId) }
    @EventHandler fun changedWorld(event: PlayerChangedWorldEvent) { current.remove(event.player.uniqueId) }

    fun closeAll() { current.keys.toList().forEach(::clear) }
}
