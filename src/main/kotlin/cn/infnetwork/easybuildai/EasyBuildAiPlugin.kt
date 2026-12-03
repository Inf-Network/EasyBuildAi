package cn.infnetwork.easybuildai

import cc.vastsea.zrll.commandSystem.CommandRunnerSystem
import cc.vastsea.zrll.commandSystem.CommandSystem
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.command.EasyBuildAiCommand
import cn.infnetwork.easybuildai.pairing.PairingCommands
import cn.infnetwork.easybuildai.pairing.PairingHttp
import cn.infnetwork.easybuildai.pairing.PairingService
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.plugin.java.JavaPlugin
import java.net.URI
import java.util.UUID

class EasyBuildAiPlugin : JavaPlugin() {
    private var pairingHttp: PairingHttp? = null

    override fun onEnable() {
        saveDefaultConfig()
        val configuredUrl = config.getString("public-base-url").orEmpty().trim().trimEnd('/')
        val publicUrl = configuredUrl.takeIf { it.isNotEmpty() }?.let {
            val url = URI(it)
            require(url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
                url.rawQuery == null && url.rawFragment == null) {
                "public-base-url 必须是 HTTPS 地址"
            }
            require(url.rawPath.matches(Regex("(?:/[A-Za-z0-9_-]+)*"))) { "public-base-url 路径无效" }
            val port = if (url.port == -1 || url.port == 443) "" else ":${url.port}"
            "https://${url.host.lowercase(java.util.Locale.ROOT)}$port${url.rawPath}"
        }
        val pairing = publicUrl?.let { enablePairing(it) }
        val runner = CommandRunnerSystem()
        val commands = CommandSystem()
        commands.register(EasyBuildAiCommand(description.version))
        commands.register(PairingCommands(publicUrl, pairing))
        commands.finalize(runner)

        val command = requireNotNull(getCommand("easybuildai")) {
            "plugin.yml 未声明 easybuildai 命令"
        }
        command.setExecutor(runner)
        command.tabCompleter = runner
        logger.info("EasyBuildAi 已启用")
    }

    override fun onDisable() {
        pairingHttp?.close()
        pairingHttp = null
    }

    private fun enablePairing(publicUrl: String): PairingService {
        val id = config.getString("server-id").orEmpty().ifBlank {
            UUID.randomUUID().toString().also {
                config.set("server-id", it)
                saveConfig()
            }
        }
        val service = PairingService(UUID.fromString(id), publicUrl, dataFolder.toPath().resolve("player-keys.properties"))
        val notified = mutableSetOf<UUID>()
        pairingHttp = PairingHttp(config.getInt("pairing-port"), service, { confirmation ->
            server.scheduler.runTask(this, Runnable {
                val player = server.getPlayer(confirmation.player) ?: return@Runnable
                MessageTone.INFO.send(
                    player, "收到 EasyBuildAi 配对请求。",
                    MessageAction("确认配对", "点击接受本次配对请求", ClickEvent(
                        ClickEvent.Action.RUN_COMMAND, "/ebai key confirm ${confirmation.request}",
                    )),
                )
            })
        }, { playerId ->
            server.scheduler.runTask(this, Runnable {
                val player = server.getPlayer(playerId) ?: return@Runnable
                if (notified.add(playerId)) MessageTone.SUCCESS.send(player, "EasyBuildAi 连接完成。")
            })
        })
        return service
    }
}
