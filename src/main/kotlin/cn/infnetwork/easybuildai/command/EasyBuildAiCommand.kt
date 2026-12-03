package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import org.bukkit.command.CommandSender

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
}
