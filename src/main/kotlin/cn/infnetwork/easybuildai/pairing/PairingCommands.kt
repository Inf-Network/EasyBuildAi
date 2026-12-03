package cn.infnetwork.easybuildai.pairing

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import net.md_5.bungee.api.chat.ClickEvent
import net.md_5.bungee.api.chat.TextComponent
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

internal class PairingCommands(
    private val publicUrl: String?,
    private val service: PairingService?,
) {
    @CommandHandler(path = "/easybuildai help", description = "查看 AI 连接指南", allowConsole = true)
    fun help(sender: CommandSender) {
        sender.sendMessage("/ebai version · /ebai selection · /ebai key revoke")
        if (sender !is Player) return
        val pairing = service
        if (pairing == null || publicUrl == null) {
            sender.sendMessage("管理员尚未启用 EasyBuildAi 连接。")
            return
        }
        if (pairing.registered(sender.uniqueId)) {
            sender.sendMessage("已配对。连接测试可通过 MCP 的 connect 工具发起。")
            return
        }
        val code = pairing.invite(sender.uniqueId)
        if (code == null) {
            sender.sendMessage("暂时无法生成配对码，请稍后重试。")
            return
        }
        sender.sendMessage("请在 AI 客户端配置 EasyBuildAi Builder MCP，再复制下方指引。")
        val prompt = "请用本机 EasyBuildAi Builder MCP 连接 $publicUrl，使用配对码 $code 发起配对。发起后告诉我回游戏确认。"
        sender.spigot().sendMessage(TextComponent("[点击复制 AI 配对指引]").apply {
            clickEvent = ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, prompt)
        })
    }

    @CommandHandler(path = "/easybuildai key confirm <request>", description = "确认自己的配对请求", allowConsole = true)
    fun confirm(sender: CommandSender, request: String) {
        if (sender !is Player) return
        sender.sendMessage(
            if (service?.confirm(sender.uniqueId, request) == true) "EasyBuildAi 配对成功。"
            else "配对请求不存在或已过期。",
        )
    }

    @CommandHandler(path = "/easybuildai key revoke", description = "撤销自己的公钥", allowConsole = true)
    fun revoke(sender: CommandSender) {
        if (sender !is Player || service == null) return
        service.revoke(sender.uniqueId)
        sender.sendMessage("已撤销 EasyBuildAi 配对。")
    }
}
