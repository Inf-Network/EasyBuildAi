package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.integration.WorldEditBlockEntities
import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.RegionLimits
import org.bukkit.Bukkit
import org.bukkit.ChunkSnapshot
import org.bukkit.World
import org.bukkit.block.TileState
import org.bukkit.plugin.java.JavaPlugin

internal class BukkitWorldAccess(private val plugin: JavaPlugin, private val limits: RegionLimits) : WorldAccess {
    private val states = linkedMapOf<String, String>()
    private var ticket: Triple<World, Int, Int>? = null
    private fun main() = check(Bukkit.isPrimaryThread()) { "World access requires main thread" }
    override fun canonical(state: String): String {
        main()
        val base = BlockPayload.state(state)
        require(base.startsWith("minecraft:") && !BlockPayload.protected(base)) { "不能施工非原版或受保护方块" }
        states[state]?.let { return it }
        val data = Bukkit.createBlockData(base)
        require(!BlockPayload.protected(data.asString)) { "不能施工受保护方块" }
        val tile = data.createBlockState() is TileState
        val nbt = BlockPayload.nbt(state)
        require(nbt == null || tile) { "普通方块不能携带 nbt" }
        if (tile) requireWorldEdit()
        val normalized = if (nbt == null) data.asString else BlockPayload.withNbt(
            data.asString, WorldEditBlockEntities.canonical(nbt),
        )
        if (nbt == null) {
            if (states.size >= 8192) states.clear()
            states[state] = normalized
        }
        return normalized
    }

    private fun requireWorldEdit() {
        require(plugin.server.pluginManager.isPluginEnabled("WorldEdit")) { "方块实体需要兼容的 WorldEdit" }
    }

    override fun validate(session: BuildSession) {
        main()
        val world = requireNotNull(Bukkit.getWorld(session.world)) { "施工世界未加载" }
        val border = world.worldBorder
        val problem = limits.validateAreas(session.areas, world.minHeight, world.maxHeight, border.center.x, border.center.z, border.size)
        require(problem == null) { requireNotNull(problem) }
    }
    private fun block(session: BuildSession, b: Voxel): org.bukkit.block.Block {
        main()
        val r = session.region
        require(session.containsRelative(b.x, b.y, b.z)) { "方块超出施工范围" }
        val world = requireNotNull(Bukkit.getWorld(session.world)) { "施工世界未加载" }
        val x = r.minX() + b.x; val z = r.minZ() + b.z
        val next = Triple(world, x shr 4, z shr 4)
        if (next != ticket) {
            release()
            world.addPluginChunkTicket(next.second, next.third, plugin)
            ticket = next
        }
        return world.getBlockAt(x, r.minY() + b.y, z)
    }
    fun snapshotLoadedChunk(session: BuildSession, chunkX: Int, chunkZ: Int): ChunkSnapshot {
        main()
        val world = requireNotNull(Bukkit.getWorld(session.world)) { "施工世界未加载" }
        require(world.isChunkLoaded(chunkX, chunkZ)) { "读取区块未加载，请靠近施工区域后重试" }
        return world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(false, false, false)
    }

    override fun read(session: BuildSession, block: Voxel): ObservedBlock {
        val target = block(session, block)
        val state = target.blockData.asString
        if (BlockPayload.protected(state)) return ObservedBlock(state, true)
        if (target.state !is TileState) return ObservedBlock(state, false)
        if (!plugin.server.pluginManager.isPluginEnabled("WorldEdit")) return ObservedBlock(state, true)
        val nbt = try {
            WorldEditBlockEntities.read(target)
        } catch (_: LinkageError) {
            null
        }
        return if (nbt == null) ObservedBlock(state, true) else ObservedBlock(BlockPayload.withNbt(state, nbt), false)
    }

    override fun write(session: BuildSession, block: Voxel, state: String): String {
        val target = block(session, block)
        val base = BlockPayload.state(state)
        val data = Bukkit.createBlockData(base)
        val nbt = BlockPayload.nbt(state)
        val tile = data.createBlockState() is TileState
        if (!tile && target.state !is TileState) {
            target.setBlockData(data, false)
            return base
        }
        requireWorldEdit()
        WorldEditBlockEntities.write(target, data, nbt)
        val actual = read(session, block)
        check(!actual.unrestorable && BlockPayload.state(actual.state) == base) { "方块实体写入未完成，可回滚" }
        if (nbt != null) {
            check(BlockPayload.nbt(actual.state)?.let { WorldEditBlockEntities.contains(it, nbt) } == true) {
                "服务器未保留请求的方块实体 NBT，可回滚"
            }
        }
        return actual.state
    }
    override fun release() {
        main()
        ticket?.let { it.first.removePluginChunkTicket(it.second, it.third, plugin) }
        ticket = null
    }
}
