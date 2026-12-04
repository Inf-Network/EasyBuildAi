package cn.infnetwork.easybuildai.integration

import com.sk89q.worldedit.IncompleteRegionException
import com.sk89q.worldedit.WorldEdit
import com.sk89q.worldedit.bukkit.BukkitAdapter
import com.sk89q.worldedit.math.BlockVector3
import com.sk89q.worldedit.regions.CuboidRegion
import org.bukkit.entity.Player

internal object WorldEditSelections {
    /** Reads the player's existing selection on the server thread. */
    fun current(player: Player): Selection? {
        val actor = BukkitAdapter.adapt(player)
        val session = WorldEdit.getInstance().sessionManager.getIfPresent(actor) ?: return null
        val world = session.selectionWorld ?: return null
        val region = try {
            session.getSelection(world)
        } catch (_: IncompleteRegionException) {
            return null
        }
        return Selection(
            world.name,
            region.minimumPoint.toBlockPosition(),
            region.maximumPoint.toBlockPosition(),
            region.width,
            region.height,
            region.length,
            region.volume,
            region is CuboidRegion,
        )
    }

    private fun BlockVector3.toBlockPosition() = BlockPosition(x(), y(), z())

    data class Selection(
        val worldName: String,
        val minimum: BlockPosition,
        val maximum: BlockPosition,
        val width: Int,
        val height: Int,
        val length: Int,
        val volume: Long,
        val cuboid: Boolean,
    )

    data class BlockPosition(val x: Int, val y: Int, val z: Int)
}
