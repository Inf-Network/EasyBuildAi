package cn.infnetwork.easybuildai.command

import cc.vastsea.zrll.commandSystem.modals.CommandArgumentResolver
import cc.vastsea.zrll.commandSystem.modals.CommandDispatchSource
import cn.infnetwork.easybuildai.construction.BuildOperations
import cn.infnetwork.easybuildai.session.SessionStore
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.CompletableFuture

internal data class SessionRef(val id: UUID)
internal data class CommitRef(val id: UUID)
internal data class TaskRef(val id: UUID)
internal data class FreeText(val value: String)

internal class BuildArguments(private val store: SessionStore, private val type: Class<*>) : CommandArgumentResolver {
    override val supportedTypes: Set<Class<*>> = setOf(type)
    override fun brigadierType() = if (type == FreeText::class.java) StringArgumentType.greedyString() else StringArgumentType.word()
    override fun parse(context: CommandContext<CommandDispatchSource>, argumentName: String): Any {
        val value = StringArgumentType.getString(context, argumentName)
        return when (type) {
            SessionRef::class.java -> SessionRef(UUID.fromString(value))
            CommitRef::class.java -> CommitRef(UUID.fromString(value))
            TaskRef::class.java -> TaskRef(UUID.fromString(value))
            else -> FreeText(value)
        }
    }
    override fun suggest(context: CommandContext<CommandDispatchSource>, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
        val player = context.source.sender as? Player ?: return builder.buildFuture()
        val args = context.source.args
        val historyBypass = args.firstOrNull() in setOf("restore", "rollback") && player.hasPermission("easybuildai.history.bypass")
        val admin = args.take(3) == listOf("admin", "session", "delete") && player.hasPermission("easybuildai.admin.session.delete")
        val candidates = when {
            admin -> store.allIncludingDeleted()
            args.firstOrNull() == "undelete" -> store.allIncludingDeleted().filter { it.state == "DELETED" }
            else -> store.all()
        }
        val accessible = candidates.filter { it.player == player.uniqueId || historyBypass || admin }
        val values = when (type) {
            SessionRef::class.java -> accessible.filter {
                when (args.firstOrNull()) {
                    "finish" -> it.state == "ACTIVE"
                    "reopen" -> it.state == "CLOSED"
                    "delete" -> it.state != "FINISHING"
                    else -> true
                }
            }.map { it.id.toString() }
            CommitRef::class.java, TaskRef::class.java -> {
                val session = try { UUID.fromString(StringArgumentType.getString(context, "uuid")) } catch (_: IllegalArgumentException) { null }
                if (accessible.none { it.id == session } || session == null) emptyList() else {
                    val operations = BuildOperations(store)
                    if (type == CommitRef::class.java) operations.history(session).map { it.id.toString() }
                    else operations.tasks(session).map { it.id.toString() }
                }
            }
            else -> emptyList()
        }
        values.filter { it.startsWith(builder.remaining, true) }.forEach { builder.suggest(it) }
        return builder.buildFuture()
    }
}
