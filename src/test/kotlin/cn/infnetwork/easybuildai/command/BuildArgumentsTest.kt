package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.CommandRunnerSystem
import cc.vastsea.zrll.commandSystem.CommandSystem
import cc.vastsea.zrll.commandSystem.annontation.CommandHandler
import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.construction.BuildOperations
import cn.infnetwork.easybuildai.session.SessionStore
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class BuildArgumentsTest {
    @TempDir lateinit var root: Path
    internal class Endpoints {
        var captured = ""
        @CommandHandler(path = "/easybuildai status <uuid>", allowConsole = false)
        fun status(sender: Player, uuid: SessionRef) { captured = "${sender.uniqueId}:${uuid.id}" }
        @CommandHandler(path = "/easybuildai restore <uuid> <commit>", allowConsole = false)
        fun restore(sender: Player, uuid: SessionRef, commit: CommitRef) { captured = "${sender.uniqueId}:${uuid.id}:${commit.id}" }
        @CommandHandler(path = "/easybuildai name <uuid> <name>", allowConsole = false)
        fun name(sender: Player, uuid: SessionRef, name: FreeText) { captured = "${sender.uniqueId}:${uuid.id}:${name.value}" }
    }
    private fun player(id: UUID): Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        when (method.name) {
            "getUniqueId" -> id
            "hasPermission", "isPermissionSet" -> false
            "getName" -> "test"
            "hashCode" -> id.hashCode()
            "toString" -> "TestPlayer"
            else -> null
        }
    } as Player
    @Test fun `framework UUID suggestions only include owned sessions and target commits`() {
        SessionStore(root.resolve("sessions.properties")).use { store ->
            val actor = UUID.randomUUID(); val other = UUID.randomUUID(); val world = UUID.randomUUID(); val server = UUID.randomUUID()
            val own = assertNotNull(store.create(actor, server, world, BuildRegion(0, 0, 0, 1, 1, 1)))
            val foreign = assertNotNull(store.create(other, server, world, BuildRegion(2, 0, 0, 3, 1, 1)))
            val commit = BuildOperations(store).commit(own, actor, "checkpoint").get("commit_id").asString
            val endpoints = Endpoints(); val framework = CommandSystem(); val runner = CommandRunnerSystem()
            for (type in listOf(SessionRef::class.java, CommitRef::class.java, FreeText::class.java)) framework.registerArgumentResolver(BuildArguments(store, type))
            framework.register(endpoints); framework.finalize(runner)
            val command = object : Command("easybuildai") { override fun execute(sender: CommandSender, label: String, args: Array<out String>) = true }
            val sender = player(actor)
            val values = runner.onTabComplete(sender, command, "ebai", arrayOf("status", ""))
            assertTrue(own.id.toString() in values)
            assertFalse(foreign.id.toString() in values)
            val commits = runner.onTabComplete(sender, command, "ebai", arrayOf("restore", own.id.toString(), ""))
            assertTrue(commit in commits)
            assertTrue(runner.onTabComplete(sender, command, "ebai", arrayOf("restore", foreign.id.toString(), "")).isEmpty())
            runner.onCommand(sender, command, "ebai", arrayOf("name", own.id.toString(), "My", "Building"))
            assertTrue(endpoints.captured.endsWith(":My Building"))
        }
    }
}
