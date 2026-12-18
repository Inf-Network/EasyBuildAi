package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.chat.MessageAction
import cn.infnetwork.easybuildai.chat.MessageTone
import cn.infnetwork.easybuildai.integration.WorldEditSelections
import cn.infnetwork.easybuildai.session.QuickSelection
import cn.infnetwork.easybuildai.session.RegionLimits
import net.md_5.bungee.api.chat.ClickEvent
import org.bukkit.entity.Player

internal class QuickSelectionCommands(private val limits: RegionLimits) {
    @CommandHandler(path = "/easybuildai select", description = "查看以自身为中心的快捷选区用法",
        permission = "easybuildai.command.select", allowConsole = false)
    fun help(player: Player) {
        MessageTone.INFO.send(player, QuickSelection.USAGE)
    }

    @CommandHandler(path = "/easybuildai select <range>", description = "生成 WE 选区，例：20、20 5 40、20 full",
        permission = "easybuildai.command.select", allowConsole = false)
    fun select(player: Player, range: FreeText) {
        if (!player.server.pluginManager.isPluginEnabled("WorldEdit")) {
            MessageTone.ERROR.send(player, "WorldEdit 未安装或未启用，无法创建选区。")
            return
        }
        val world = player.world
        val location = player.location
        val region = try {
            QuickSelection.parse(range.value).region(location.blockX, location.blockY, location.blockZ,
                world.minHeight, world.maxHeight)
        } catch (exception: IllegalArgumentException) {
            MessageTone.ERROR.send(player, requireNotNull(exception.message))
            return
        }
        try {
            WorldEditSelections.setCuboid(player, region)
        } catch (_: LinkageError) {
            MessageTone.ERROR.send(player, "WorldEdit 版本不兼容，无法创建选区。")
            return
        } catch (_: RuntimeException) {
            MessageTone.ERROR.send(player, "无法创建 WorldEdit 选区，请重试。")
            return
        }
        MessageTone.SUCCESS.send(player, "已在 ${world.name} 创建 WorldEdit 长方体选区。")
        MessageTone.DETAIL.send(player,
            "包围盒：(${region.minX()}, ${region.minY()}, ${region.minZ()}) → (${region.maxX()}, ${region.maxY()}, ${region.maxZ()})")
        val volume = region.width() * region.height() * region.length()
        MessageTone.DETAIL.send(player,
            "尺寸（X × Y × Z）：${region.width()} × ${region.height()} × ${region.length()}，体积：$volume 方块。")
        val border = world.worldBorder
        val reason = limits.validate(region, world.minHeight, world.maxHeight,
            border.center.x, border.center.z, border.size)
        if (reason != null) {
            MessageTone.WARNING.send(player, "当前范围开工受限：$reason 请调整选区或联系管理员调整 session 配置。")
        } else if (player.hasPermission("easybuildai.command.start")) {
            MessageTone.INFO.send(player, "可继续用 WorldEdit 调整范围，或提交开工审批。",
                MessageAction("开工", "使用当前 WorldEdit 选区执行 /ebai start",
                    ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ebai start")))
        }
    }
}
