package cn.infnetwork.easybuildai.chat

import net.md_5.bungee.api.ChatColor
import net.md_5.bungee.api.chat.ClickEvent
import net.md_5.bungee.api.chat.HoverEvent
import net.md_5.bungee.api.chat.TextComponent
import net.md_5.bungee.api.chat.hover.content.Text
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

internal enum class MessageTone(private val symbol: String, private val color: ChatColor) {
    HEADING("◆", ChatColor.GOLD),
    SUCCESS("✔", ChatColor.GREEN),
    WARNING("⚠", ChatColor.YELLOW),
    ERROR("✘", ChatColor.RED),
    INFO("•", ChatColor.DARK_AQUA);

    fun send(sender: CommandSender, message: String, action: MessageAction? = null) {
        val line = "$symbol $message"
        if (sender !is Player) {
            sender.sendMessage(line)
            return
        }
        val component = TextComponent(line).apply { color = this@MessageTone.color }
        if (action != null) {
            component.addExtra(TextComponent(" "))
            component.addExtra(TextComponent("[${action.label}]").apply {
                color = ChatColor.AQUA
                clickEvent = action.click
                hoverEvent = HoverEvent(HoverEvent.Action.SHOW_TEXT, Text(TextComponent(action.hover).apply {
                    color = ChatColor.YELLOW
                }))
            })
        }
        sender.spigot().sendMessage(component)
    }
}

internal data class MessageAction(val label: String, val hover: String, val click: ClickEvent)
