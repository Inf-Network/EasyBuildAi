package cn.infnetwork.easybuildai

import cc.vastsea.zrll.commandSystem.CommandRunnerSystem
import cc.vastsea.zrll.commandSystem.CommandSystem
import cn.infnetwork.easybuildai.command.EasyBuildAiCommand
import org.bukkit.plugin.java.JavaPlugin

class EasyBuildAiPlugin : JavaPlugin() {
    override fun onEnable() {
        val runner = CommandRunnerSystem()
        val commands = CommandSystem()
        commands.register(EasyBuildAiCommand(description.version))
        commands.finalize(runner)

        val command = requireNotNull(getCommand("easybuildai")) {
            "plugin.yml 未声明 easybuildai 命令"
        }
        command.setExecutor(runner)
        command.tabCompleter = runner
        logger.info("EasyBuildAi 已启用")
    }
}
