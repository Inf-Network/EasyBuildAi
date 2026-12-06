package cn.infnetwork.easybuildai.integration

import cn.infnetwork.easybuildai.construction.BlockPayload
import com.sk89q.worldedit.bukkit.BukkitAdapter
import com.sk89q.worldedit.math.BlockVector3
import com.sk89q.worldedit.util.SideEffectSet
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import net.kyori.adventure.nbt.BinaryTagIO
import net.kyori.adventure.nbt.TagStringIO
import org.enginehub.linbus.stream.LinBinaryIO
import org.enginehub.linbus.tree.LinCompoundTag
import org.enginehub.linbus.tree.LinListTag
import org.enginehub.linbus.tree.LinRootEntry
import org.enginehub.linbus.tree.LinTag
import org.enginehub.linbus.tree.LinTagType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutput
import java.io.DataOutputStream
import java.util.Base64

internal object WorldEditBlockEntities {
    private fun checkDepth(snbt: String) {
        // Bound nesting before invoking the parser. Braces in quoted strings do not count.
        var depth = 0
        var quote: Char? = null
        var escaped = false
        for (c in snbt) {
            if (quote != null) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == quote) quote = null
            } else when (c) {
                '\'', '"' -> quote = c
                '{', '[' -> require(++depth <= 32) { "方块实体 NBT 嵌套过深" }
                '}', ']' -> depth--
            }
        }
    }

    private fun parseInput(snbt: String): LinCompoundTag {
        checkDepth(snbt)
        return try {
            val parsed = TagStringIO.tagStringIO().asCompound(snbt)
            val bytes = ByteArrayOutputStream()
            BinaryTagIO.writer().write(parsed, DataOutputStream(bytes) as DataOutput)
            decode(bytes.toByteArray())
        } catch (_: Exception) {
            throw IllegalArgumentException("方块实体 nbt 必须是合法的 SNBT 复合标签")
        }
    }

    private fun decode(bytes: ByteArray): LinCompoundTag =
        LinRootEntry.readFrom(LinBinaryIO.read(DataInputStream(ByteArrayInputStream(bytes)))).value()

    private fun stored(tag: LinCompoundTag): String {
        // Use binary NBT for exact type and empty-collection round trips.
        val bytes = LinRootEntry("", sortedCompound(payloadOnly(tag), 1)).writeToArray()
        require(bytes.size <= BlockPayload.MAX_SNAPSHOT_NBT_BYTES) { "方块实体 NBT 过大，不能可靠回滚" }
        return "nbt64:" + Base64.getEncoder().encodeToString(bytes)
    }

    private fun decodeStored(value: String): LinCompoundTag {
        require(value.startsWith("nbt64:")) { "无效的方块实体快照" }
        return decode(Base64.getDecoder().decode(value.removePrefix("nbt64:")))
    }

    fun canonical(value: String): String =
        if (value.startsWith("snbt:")) stored(parseInput(value.removePrefix("snbt:")))
        else stored(decodeStored(value))

    fun read(block: Block): String? =
        BukkitAdapter.adapt(block.world).getFullBlock(position(block)).nbt?.let(::stored)

    fun write(block: Block, data: BlockData, nbt: String?) {
        val world = BukkitAdapter.adapt(block.world)
        val position = position(block)
        val state = BukkitAdapter.adapt(data)
        val base = if (nbt == null) state.toBaseBlock() else {
            val payload = payloadOnly(decodeStored(nbt))
            // Initialize the target type so the server supplies its block entity ID.
            // Several block types share an ID, and FAWE requires it when applying NBT.
            if (block.type != data.material) block.setBlockData(data, false)
            val id = requireNotNull(world.getFullBlock(position).nbt?.findTag("id", LinTagType.stringTag())?.value()) {
                "无法读取目标方块实体类型，可回滚"
            }
            state.toBaseBlock(payload.toBuilder().putString("id", id)
                .putInt("x", block.x).putInt("y", block.y).putInt("z", block.z).build())
        }
        world.setBlock(position, base, SideEffectSet.none())
    }

    fun contains(actual: String, requested: String): Boolean =
        actual == requested || containsTag(decodeStored(actual), decodeStored(requested))

    private fun containsTag(actual: LinTag<*>, requested: LinTag<*>): Boolean = when {
        actual is LinCompoundTag && requested is LinCompoundTag -> requested.value().all { (key, value) ->
            actual.value()[key]?.let { containsTag(it, value) } == true
        }
        actual is LinListTag<*> && requested is LinListTag<*> -> actual.value().size == requested.value().size &&
            actual.value().zip(requested.value()).all { (a, b) -> containsTag(a, b) }
        else -> actual == requested
    }

    private fun payloadOnly(nbt: LinCompoundTag) =
        nbt.toBuilder().remove("id").remove("x").remove("y").remove("z").build()

    private fun sortedCompound(nbt: LinCompoundTag, depth: Int): LinCompoundTag {
        require(depth <= 32) { "方块实体 NBT 嵌套过深" }
        return LinCompoundTag.of(nbt.value().toSortedMap().mapValues { (_, value) -> sortedTag(value, depth + 1) })
    }

    private fun sortedTag(tag: LinTag<*>, depth: Int): LinTag<*> = when (tag) {
        is LinCompoundTag -> sortedCompound(tag, depth)
        is LinListTag<*> -> sortedList(tag, depth)
        else -> tag
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : LinTag<*>> sortedList(tag: LinListTag<T>, depth: Int): LinListTag<T> {
        require(depth <= 32) { "方块实体 NBT 嵌套过深" }
        return LinListTag.of(tag.elementType(), tag.value().map { sortedTag(it, depth + 1) as T })
    }

    private fun position(block: Block): BlockVector3 = BlockVector3.at(block.x, block.y, block.z)
}
