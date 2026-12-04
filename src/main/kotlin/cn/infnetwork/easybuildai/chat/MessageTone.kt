package cn.infnetwork.easybuildai.chat

import net.md_5.bungee.api.ChatColor
import net.md_5.bungee.api.chat.ClickEvent
import net.md_5.bungee.api.chat.HoverEvent
import net.md_5.bungee.api.chat.TextComponent
import net.md_5.bungee.api.chat.hover.content.Text
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

internal enum class MessageTone(private val symbol: String, internal val color: ChatColor) {
    HEADING("◆", ChatColor.LIGHT_PURPLE),
    SUCCESS("✔", ChatColor.GREEN),
    WARNING("!", ChatColor.YELLOW),
    ERROR("✘", ChatColor.RED),
    INFO("•", ChatColor.WHITE),
    DETAIL("›", ChatColor.GRAY);

    fun send(sender: CommandSender, message: String, vararg actions: MessageAction) {
        val lines = chatLines(message)
        if (sender !is Player) {
            lines.forEachIndexed { index, line ->
                sender.sendMessage(if (index == 0) "$symbol $line" else "  $line")
            }
            return
        }
        lines.forEachIndexed { index, line ->
            val component = TextComponent(if (index == 0) "$symbol " else "  ").apply { color = this@MessageTone.color }
            component.addExtra(TextComponent(line).apply { color = this@MessageTone.color })
            sender.spigot().sendMessage(component)
        }
        val row = TextComponent("  ")
        actions.forEachIndexed { index, action ->
            if (index > 0) row.addExtra(TextComponent(" "))
            row.addExtra(TextComponent("[${action.label}]").apply {
                color = ChatColor.AQUA
                clickEvent = action.click
                hoverEvent = HoverEvent(HoverEvent.Action.SHOW_TEXT, Text(action.hover))
            })
        }
        if (actions.isNotEmpty()) sender.spigot().sendMessage(row)
    }
}

internal data class MessageAction(val label: String, val hover: String, val click: ClickEvent) {
    companion object {
        fun copy(label: String, value: String) =
            MessageAction(label, value, ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, value))
    }
}

/** Chat width is client-controlled. Use a conservative budget, preferring word boundaries. */
internal fun chatLines(text: String, budget: Int = 42): List<String> {
    require(budget >= 2)
    return text.lineSequence().flatMap { paragraph ->
        val words = paragraph.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        val result = mutableListOf<String>()
        val line = StringBuilder()
        var used = 0
        fun flush() {
            if (line.isNotEmpty()) result.add(line.toString())
            line.clear()
            used = 0
        }
        for (word in words) {
            val glyphs = word.codePoints().toArray()
            val width = glyphs.size + glyphs.count { it >= 128 }
            if (used > 0 && used + 1 + width > budget) flush()
            if (used > 0) {
                line.append(' ')
                used++
            }
            for (glyph in glyphs) {
                val cells = if (glyph < 128) 1 else 2
                if (used + cells > budget) flush()
                line.appendCodePoint(glyph)
                used += cells
            }
        }
        flush()
        result.ifEmpty { listOf("") }.asSequence()
    }.toList()
}
