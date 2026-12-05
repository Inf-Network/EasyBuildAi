package cn.infnetwork.easybuildai.command

import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.inventory.InventoryView
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MenuType
import org.bukkit.inventory.view.AnvilView
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID

internal fun validatedBuildName(text: String): String? =
    text.trim().takeIf { it.length in 1..48 && it.none { char -> char.isISOControl() || char == '§' } }

internal class NameAnvil(private val plugin: JavaPlugin) : Listener {
    private data class Prompt(
        val view: AnvilView,
        val initialName: String,
        val save: (String) -> Unit,
        var submitting: Boolean = false,
    )

    private val prompts = mutableMapOf<UUID, Prompt>()

    fun open(player: Player, name: String, save: (String) -> Unit) {
        val view = MenuType.ANVIL.create(player, "建筑命名")
        player.openInventory(view)
        if (player.openInventory.topInventory !== view.topInventory) return
        prompts[player.uniqueId] = Prompt(view, name, save)
        view.topInventory.setItem(0, paper(name))
    }

    private fun prompt(view: InventoryView): Prompt? =
        prompts[view.player.uniqueId]?.takeIf { it.view.topInventory === view.topInventory }

    @EventHandler
    fun prepare(event: PrepareAnvilEvent) {
        val prompt = prompt(event.view) ?: return
        val value = validatedBuildName(event.view.renameText ?: prompt.initialName)
        event.view.repairCost = 0
        event.result = value?.let(::paper)
    }

    @EventHandler
    fun click(event: InventoryClickEvent) {
        val prompt = prompt(event.view) ?: return
        val alreadyCancelled = event.isCancelled
        event.isCancelled = true // The paper is a UI control, never a real inventory item.
        if (alreadyCancelled || event.rawSlot != 2 || event.click !in setOf(ClickType.LEFT, ClickType.RIGHT) ||
            prompt.submitting || event.currentItem?.type != Material.PAPER) return
        val value = validatedBuildName(prompt.view.renameText ?: prompt.initialName) ?: return
        prompt.submitting = true
        plugin.server.scheduler.runTask(plugin, Runnable {
            if ((prompt.view.player as? Player)?.isOnline != true || prompt(prompt.view) !== prompt) return@Runnable
            prompt.view.close()
            prompt.save(value)
        })
    }

    @EventHandler
    fun drag(event: InventoryDragEvent) {
        if (prompt(event.view) != null) event.isCancelled = true
    }

    @EventHandler
    fun close(event: InventoryCloseEvent) {
        val prompt = prompt(event.view) ?: return
        prompts.remove(event.player.uniqueId)
        prompt.view.topInventory.clear()
    }

    fun closeAll() {
        val open = prompts.values.toList()
        prompts.clear()
        open.forEach {
            it.view.topInventory.clear()
            it.view.close()
        }
    }

    private fun paper(name: String) = ItemStack(Material.PAPER).apply {
        itemMeta = itemMeta!!.apply { setDisplayName(name) }
    }
}
