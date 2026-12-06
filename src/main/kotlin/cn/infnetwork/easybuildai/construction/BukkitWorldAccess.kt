package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.session.BuildSession
import cn.infnetwork.easybuildai.session.RegionLimits
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.block.TileState
import org.bukkit.plugin.java.JavaPlugin

internal class BukkitWorldAccess(private val plugin: JavaPlugin, private val limits: RegionLimits) : WorldAccess {
    private val states = linkedMapOf<String, String>()
    private var ticket: Triple<World, Int, Int>? = null
    private fun main() = check(Bukkit.isPrimaryThread()) { "World access requires main thread" }
    override fun canonical(state: String): String {
        main()
        require(state.startsWith("minecraft:")) { "仅支持原版方块" }
        states[state]?.let { return it }
        val data = Bukkit.createBlockData(state)
        require(data.createBlockState() !is TileState) { "首版不支持方块实体" }
        if (states.size >= 8192) states.clear()
        return data.asString.also { states[state] = it }
    }
    override fun validate(session: BuildSession) {
        main()
        val world = requireNotNull(Bukkit.getWorld(session.world)) { "施工世界未加载" }
        val border = world.worldBorder
        require(limits.validate(session.region, world.minHeight, world.maxHeight, border.center.x, border.center.z, border.size) == null) { "施工范围超出当前世界限制" }
    }
    private fun block(session: BuildSession, b: Voxel): org.bukkit.block.Block {
        main()
        val r = session.region
        require(b.x >= 0 && b.y >= 0 && b.z >= 0 && b.x.toLong() < r.width() && b.y.toLong() < r.height() && b.z.toLong() < r.length()) { "方块超出施工范围" }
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
    fun readLoadedState(session: BuildSession, block: Voxel): String {
        main()
        val world = requireNotNull(Bukkit.getWorld(session.world)) { "施工世界未加载" }
        val region = session.region
        val x = region.minX() + block.x
        val z = region.minZ() + block.z
        require(world.isChunkLoaded(x shr 4, z shr 4)) { "读取区块未加载，请靠近施工区域后重试" }
        return world.getBlockAt(x, region.minY() + block.y, z).blockData.asString
    }
    override fun read(session: BuildSession, block: Voxel): ObservedBlock {
        val b = block(session, block)
        return ObservedBlock(b.blockData.asString, b.state is TileState)
    }
    override fun write(session: BuildSession, block: Voxel, state: String) {
        val b = block(session, block)
        require(b.state !is TileState) { "不能覆盖方块实体" }
        b.setBlockData(Bukkit.createBlockData(state), false)
    }
    override fun release() {
        main()
        ticket?.let { it.first.removePluginChunkTicket(it.second, it.third, plugin) }
        ticket = null
    }
}
