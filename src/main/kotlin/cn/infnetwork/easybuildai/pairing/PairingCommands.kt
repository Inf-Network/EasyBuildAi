package cn.infnetwork.easybuildai.pairing

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.util.concurrent.CompletableFuture

private const val MCP_INSTALL_COMMAND = "npx --yes @infnetwork/easybuildai-mcp@1.1.0"
private const val MCP_INSTALL_PROMPT = "请帮我在当前 AI 客户端配置 npm 包 @infnetwork/easybuildai-mcp。" +
    "使用本地 stdio MCP，启动命令为 $MCP_INSTALL_COMMAND，需要 Node.js 24 或更高版本。"
private const val PAIR_PERMISSION = "easybuildai.command.pair"

internal class PairingCommands(
    private val publicUrl: String?,
    private val service: PairingService?,
    private val onIo: (() -> Boolean) -> CompletableFuture<Boolean>,
    private val onMain: (() -> Unit) -> Unit,
) {
    @CommandHandler(
        path = "/easybuildai help",
        description = "查看 AI 连接指南",
        permission = PAIR_PERMISSION,
        allowConsole = true,
    )
    fun help(sender: CommandSender) {
        MessageTone.HEADING.send(sender, "EasyBuildAi 连接指南")
        if (sender !is Player) return
        val pairing = service
        if (pairing == null || publicUrl == null) {
            MessageTone.ERROR.send(sender, "当前无法连接 EasyBuildAi。")
            return
        }
        MessageTone.DETAIL.send(sender, "本服连接地址：$publicUrl")
        if (pairing.registered(sender.uniqueId)) {
            MessageTone.SUCCESS.send(sender, "已配对。使用 /ebai start 开工，/ebai sessions 查看会话、改名或传送。")
            return
        }
        val code = pairing.invite(sender.uniqueId)
        if (code == null) {
            MessageTone.WARNING.send(sender, "暂时无法生成配对码，请稍后重试。")
            return
        }
        val prompt = "如果尚未配置 EasyBuildAi MCP，请先安装。$MCP_INSTALL_PROMPT" +
            "配置后（如果已经配置则直接继续），请调用 @infnetwork/easybuildai-mcp 的 pair 工具，" +
            "server 参数为 $publicUrl，使用配对码 $code 发起配对。发起后告诉我回游戏确认。" +
            "我确认后，请用 pair_status 验证配对结果。"
        MessageTone.INFO.send(
            sender,
            "复制下面的提示词发给 AI，自动安装并发起配对。随后回游戏点击确认。",
            MessageAction("复制安装并配对提示词", "复制后发给 AI 客户端", ClickEvent(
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
        val pairing = service ?: return MessageTone.ERROR.send(sender, "当前无法连接 EasyBuildAi。")
        val player = sender.uniqueId
        update(sender, "EasyBuildAi 配对成功。") { pairing.confirm(player, request) }
    }

    @CommandHandler(
        path = "/easybuildai key revoke",
        description = "撤销自己的公钥",
        permission = PAIR_PERMISSION,
        allowConsole = false,
    )
    fun revoke(sender: Player) {
        val pairing = service ?: return MessageTone.ERROR.send(sender, "当前无法连接 EasyBuildAi。")
        val player = sender.uniqueId
        update(sender, "已撤销 EasyBuildAi 配对。") { pairing.revoke(player); true }
    }

    private fun update(sender: Player, success: String, action: () -> Boolean) {
        onIo(action).whenComplete { accepted, failure ->
            onMain {
                when {
                    failure != null -> MessageTone.ERROR.send(sender, "无法保存 EasyBuildAi 配对变更，请稍后重试。")
                    accepted -> MessageTone.SUCCESS.send(sender, success)
                    else -> MessageTone.ERROR.send(sender, "配对请求无效或已过期，请重新执行 /ebai help。")
                }
            }
        }
    }
}
