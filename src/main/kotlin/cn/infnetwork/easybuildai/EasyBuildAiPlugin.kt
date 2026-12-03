package cn.infnetwork.easybuildai

import cc.vastsea.zrll.commandSystem.CommandRunnerSystem
import cc.vastsea.zrll.commandSystem.CommandSystem
import cn.infnetwork.easybuildai.command.EasyBuildAiCommand
import cn.infnetwork.easybuildai.pairing.PairingCommands
import cn.infnetwork.easybuildai.pairing.PairingHttp
import cn.infnetwork.easybuildai.pairing.PairingService
import net.md_5.bungee.api.chat.ClickEvent
import net.md_5.bungee.api.chat.TextComponent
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
        val notifyConnection = config.getBoolean("connection-notification")
        pairingHttp = PairingHttp(config.getInt("pairing-port"), service, { confirmation ->
            server.scheduler.runTask(this, Runnable {
                val player = server.getPlayer(confirmation.player) ?: return@Runnable
                player.spigot().sendMessage(TextComponent("[点击确认 EasyBuildAi 配对]").apply {
                    clickEvent = ClickEvent(
                        ClickEvent.Action.RUN_COMMAND, "/ebai key confirm ${confirmation.request}",
                    )
                })
            })
        }, { playerId ->
            if (notifyConnection) server.scheduler.runTask(this, Runnable {
                val player = server.getPlayer(playerId) ?: return@Runnable
                if (notified.add(playerId)) player.sendMessage("EasyBuildAi 连接完成。")
            })
        })
        return service
    }
}
