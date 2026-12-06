package cn.infnetwork.easybuildai

import cc.vastsea.zrll.commandSystem.CommandRunnerSystem
import cc.vastsea.zrll.commandSystem.CommandSystem
import cn.infnetwork.easybuildai.storage.DatabaseHelper
import cn.infnetwork.easybuildai.construction.BuildDatabase
import cn.infnetwork.easybuildai.construction.BuildRuntime
import cn.infnetwork.easybuildai.construction.WorldPreview
import cn.infnetwork.easybuildai.command.BuildArguments
import cn.infnetwork.easybuildai.command.BuildCommands
import cn.infnetwork.easybuildai.command.NameAnvil
import cn.infnetwork.easybuildai.command.RestorePreview
import cn.infnetwork.easybuildai.command.SessionRef
import cn.infnetwork.easybuildai.command.CommitRef
import cn.infnetwork.easybuildai.command.TaskRef
import cn.infnetwork.easybuildai.command.FreeText
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.command.EasyBuildAiCommand
import cn.infnetwork.easybuildai.pairing.PairingCommands
import cn.infnetwork.easybuildai.pairing.PairingHttp
import cn.infnetwork.easybuildai.pairing.PairingService
import cn.infnetwork.easybuildai.pairing.PairingKeyStore
import cn.infnetwork.easybuildai.api.BuildAuthorizationProvider
import cn.infnetwork.easybuildai.session.BuildApprovals
import cn.infnetwork.easybuildai.session.RegionLimits
import cn.infnetwork.easybuildai.session.SessionCommands
import cn.infnetwork.easybuildai.session.SessionStore
import cn.infnetwork.easybuildai.session.StatusMenu
import cn.infnetwork.easybuildai.session.TestApprovalProvider
import org.bukkit.plugin.ServicePriority
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.plugin.java.JavaPlugin
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.UUID

class EasyBuildAiPlugin : JavaPlugin() {
    private var pairingHttp: PairingHttp? = null
    private var approvals: BuildApprovals? = null
    private var restorePreview: RestorePreview? = null
    private var nameAnvil: NameAnvil? = null
    private var sessionCommands: SessionCommands? = null
    private var buildRuntime: BuildRuntime? = null
    private var worldPreview: WorldPreview? = null
    private var sessionStore: SessionStore? = null
    private var statusMenu: StatusMenu? = null

    override fun onEnable() {
        saveDefaultConfig()
        val serverId = initializeServerId()
        DatabaseHelper.initialize(config, dataFolder)
        val store = SessionStore(dataFolder.toPath().resolve("sessions.properties"), BuildDatabase(DatabaseHelper.database))
        sessionStore = store
        val keys = PairingKeyStore(store.db, dataFolder.toPath().resolve("player-keys.properties"))
        val publicUrl = pairingUrl()
        val pairing = publicUrl?.let {
            try {
                enablePairing(it, UUID.fromString(serverId), keys)
            } catch (exception: IOException) {
                logger.warning("无法启动 EasyBuildAi 配对接口，请检查 pairing-port 和插件数据目录（${exception.javaClass.simpleName}）。")
                null
            } catch (_: IllegalArgumentException) {
                logger.warning("EasyBuildAi 配对配置无效，请检查 server-id 和 pairing-port。")
                null
            }
        }
        val runner = CommandRunnerSystem()
        val commands = CommandSystem()
        commands.register(EasyBuildAiCommand(description.version))
        commands.register(PairingCommands(publicUrl, pairing,
            { action -> requireNotNull(buildRuntime).onIo(action) },
            { action -> requireNotNull(buildRuntime).onMain(action) }))
        val timeout = config.getLong("approval.timeout-millis", 5000)
        val approvalService = BuildApprovals(timeout).also { approvals = it }
        val testMode = config.getString("approval.test-provider", "disabled")!!
        require(testMode in setOf("disabled", "allow", "deny", "error", "timeout")) { "Invalid test-provider" }
        if (testMode != "disabled") {
            logger.warning("测试审批器已启用：$testMode；正式服请设置 approval.test-provider: disabled。")
            server.servicesManager.register(BuildAuthorizationProvider::class.java,
                TestApprovalProvider(testMode, timeout + 1000), this, ServicePriority.Normal)
        }
        val limits = RegionLimits(config.getLong("session.max-axis", 256), config.getLong("session.max-volume", 1000000))
        val runtime = BuildRuntime(this, store, pairing, approvalService, limits)
        buildRuntime = runtime
        if (pairing != null && config.getBoolean("world-preview.enabled")) {
            worldPreview = WorldPreview(this, runtime, pairing)
        }
        listOf(SessionRef::class.java, CommitRef::class.java, TaskRef::class.java, FreeText::class.java).forEach {
            commands.registerArgumentResolver(BuildArguments(store, it))
        }
        val anvil = NameAnvil(this)
        nameAnvil = anvil
        server.pluginManager.registerEvents(anvil, this)
        val preview = RestorePreview(this)
        restorePreview = preview
        server.pluginManager.registerEvents(preview, this)
        commands.register(BuildCommands(this, store, runtime, anvil, preview))
        val sessions = SessionCommands(this, publicUrl, pairing, store, approvalService, limits, runtime)
        sessionCommands = sessions
        commands.register(sessions)
        val status = StatusMenu(this, store, runtime, pairing)
        statusMenu = status
        server.pluginManager.registerEvents(status, this)
        commands.register(status)
        commands.finalize(runner)

        val command = requireNotNull(getCommand("easybuildai")) {
            "plugin.yml 未声明 easybuildai 命令"
        }
        command.setExecutor(runner)
        command.tabCompleter = runner
        logger.info("EasyBuildAi 已启用")
    }

    override fun onDisable() {
        statusMenu?.close()
        nameAnvil?.closeAll()
        restorePreview?.closeAll()
        sessionCommands?.close()
        worldPreview?.close()
        pairingHttp?.close()
        buildRuntime?.close() ?: sessionStore?.close()
        approvals?.close()
        server.servicesManager.unregisterAll(this)
        pairingHttp = null
    }

    private fun pairingUrl(): String? {
        val value = config.getString("public-base-url").orEmpty().trim().trimEnd('/')
        if (value.isEmpty()) return null
        val address = if (value.matches(Regex("127\\.0\\.0\\.1:[0-9]+"))) "http://$value" else value
        val url = try {
            URI(address)
        } catch (_: URISyntaxException) {
            null
        }
        val host = url?.host?.lowercase(Locale.ROOT)
        val localHttp = url?.scheme == "http" && host == "127.0.0.1"
        val validPort = url != null && (url.port == -1 || url.port in 1..65535)
        if (url == null || host == null || !validPort || (!localHttp && url.scheme != "https") ||
            url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null ||
            !url.rawPath.matches(Regex("(?:/[A-Za-z0-9_-]+)*"))
        ) {
            logger.warning("public-base-url 无效。远程连接使用 HTTPS，本机可用 http://127.0.0.1:20382。配对功能未启动。")
            return null
        }
        val defaultPort = if (localHttp) 80 else 443
        val port = if (url.port == -1 || url.port == defaultPort) "" else ":${url.port}"
        return "${url.scheme}://$host$port${url.rawPath}"
    }

    private fun initializeServerId(): String =
        config.getString("server-id").orEmpty().trim().ifBlank {
            UUID.randomUUID().toString().also {
                config.set("server-id", it)
                saveConfig()
            }
        }

    private fun enablePairing(publicUrl: String, serverId: UUID, keys: PairingKeyStore): PairingService {
        val service = PairingService(serverId, publicUrl, keys)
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
        }, { actor, session, request, raw, credential ->
            requireNotNull(buildRuntime) { "施工服务尚未启动" }.handle(actor, session, request, raw, credential).get(30, java.util.concurrent.TimeUnit.SECONDS).toString()
        })
        return service
    }
}
