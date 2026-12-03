package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.integration.WorldEditSelections
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

class EasyBuildAiCommand(private val version: String) {
    @CommandHandler(
        path = "/easybuildai version",
        description = "查看插件版本",
        permission = "easybuildai.command.version",
        allowConsole = true,
    )
    fun version(sender: CommandSender) {
        sender.sendMessage("EasyBuildAi $version")
    }

    @CommandHandler(
        path = "/easybuildai selection",
        description = "查看自己的 WorldEdit 选区",
        permission = "easybuildai.command.selection",
        allowConsole = true,
    )
    fun selection(sender: CommandSender) {
        if (sender !is Player) {
            sender.sendMessage("请在游戏内执行此命令。")
            return
        }
        if (!sender.server.pluginManager.isPluginEnabled("WorldEdit")) {
            sender.sendMessage("WorldEdit 未安装或未启用，无法读取选区。")
            return
        }

        val selection = WorldEditSelections.current(sender)
        if (selection == null) {
            sender.sendMessage("你还没有完整的 WorldEdit 选区。可用 //wand 标记选区后重试。")
            return
        }

        val (x1, y1, z1) = selection.minimum
        val (x2, y2, z2) = selection.maximum
        sender.sendMessage("WorldEdit 选区 · 世界：${selection.worldName}")
        sender.sendMessage("包围盒：($x1, $y1, $z1) → ($x2, $y2, $z2)")
        sender.sendMessage("尺寸（X × Y × Z）：${selection.width} × ${selection.height} × ${selection.length}")
        sender.sendMessage("选区体积：${selection.volume} 方块")
    }
}
