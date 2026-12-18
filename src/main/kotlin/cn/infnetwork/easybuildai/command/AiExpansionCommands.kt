package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.construction.BuildRuntime
import org.bukkit.entity.Player

internal class AiExpansionCommands(private val runtime: BuildRuntime) {
    @CommandHandler(path = "/easybuildai ai-expand", description = "切换是否永久允许 AI 扩展自己的工程范围",
        permission = "easybuildai.command.ai-expand", allowConsole = false)
    fun toggle(player: Player) {
        val id = player.uniqueId
        runtime.onIo { runtime.operations.aiExpansion.toggle(id) }.whenComplete { state, failure ->
            runtime.onMain {
                if (!player.isOnline) return@onMain
                if (failure != null) MessageTone.ERROR.send(player, "无法保存 AI 扩区授权，请稍后重试。")
                else if (state.enabled) {
                    MessageTone.SUCCESS.send(player, "已允许 AI 扩区，设置永久保存。")
                    MessageTone.DETAIL.send(player, "适用于你在本服的所有工程，再次执行 /ebai ai-expand 关闭。扩区仍需通过范围检查与审批。")
                } else MessageTone.SUCCESS.send(player, "已关闭 AI 扩区授权，设置永久保存。")
            }
        }
    }

    @CommandHandler(path = "/easybuildai ai-expand status", description = "查看自己的 AI 扩区授权状态",
        permission = "easybuildai.command.ai-expand", allowConsole = false)
    fun status(player: Player) {
        val state = if (runtime.operations.aiExpansion.state(player.uniqueId).enabled) "已开启" else "已关闭"
        MessageTone.INFO.send(player, "本服 AI 扩区授权$state，执行 /ebai ai-expand 切换，设置永久保存。")
    }
}
