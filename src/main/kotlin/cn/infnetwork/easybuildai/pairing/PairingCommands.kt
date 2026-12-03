package cn.infnetwork.easybuildai.pairing

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

private const val PAIR_PERMISSION = "easybuildai.command.pair"

internal class PairingCommands(
    private val publicUrl: String?,
    private val service: PairingService?,
) {
    @CommandHandler(
        path = "/easybuildai help",
        description = "查看 AI 连接指南",
        permission = PAIR_PERMISSION,
        allowConsole = true,
    )
    fun help(sender: CommandSender) {
        MessageTone.HEADING.send(sender, "EasyBuildAi 连接指南")
        MessageTone.INFO.send(sender, "/ebai version · /ebai selection · /ebai key revoke")
        if (sender !is Player) return
        val pairing = service
        if (pairing == null || publicUrl == null) {
            MessageTone.ERROR.send(sender, "当前无法连接 EasyBuildAi。")
            return
        }
        if (pairing.registered(sender.uniqueId)) {
            MessageTone.SUCCESS.send(sender, "已配对。可让 AI 调用 connect 测试连通性。")
            return
        }
        val code = pairing.invite(sender.uniqueId)
        if (code == null) {
            MessageTone.WARNING.send(sender, "暂时无法生成配对码，请稍后重试。")
            return
        }
        val prompt = "请用本机 EasyBuildAi Builder MCP 连接 $publicUrl，使用配对码 $code 发起配对。发起后告诉我回游戏确认。"
        MessageTone.INFO.send(
            sender,
            "在 AI 客户端配置 EasyBuildAi Builder MCP 后，把指引发给 AI。",
            MessageAction("复制配对指引", "点击复制服务器地址和一次性配对码", ClickEvent(
                ClickEvent.Action.COPY_TO_CLIPBOARD, prompt,
            )),
        )
    }

    @CommandHandler(
        path = "/easybuildai key confirm <request>",
        description = "确认自己的配对请求",
        permission = PAIR_PERMISSION,
        allowConsole = false,
    )
    fun confirm(sender: Player, request: String) {
        if (service?.confirm(sender.uniqueId, request) == true) {
            MessageTone.SUCCESS.send(sender, "EasyBuildAi 配对成功。")
        } else {
            MessageTone.ERROR.send(sender, "配对请求无效或已过期，请重新执行 /ebai help。")
        }
    }

    @CommandHandler(
        path = "/easybuildai key revoke",
        description = "撤销自己的公钥",
        permission = PAIR_PERMISSION,
        allowConsole = false,
    )
    fun revoke(sender: Player) {
        val pairing = service ?: return MessageTone.ERROR.send(sender, "当前无法连接 EasyBuildAi。")
        pairing.revoke(sender.uniqueId)
        MessageTone.SUCCESS.send(sender, "已撤销 EasyBuildAi 配对。")
    }
}
