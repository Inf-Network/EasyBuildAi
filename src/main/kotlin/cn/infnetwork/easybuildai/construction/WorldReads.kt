package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.session.BuildSession
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** All coordinates are inclusive and relative to the original selection. */
internal data class ReadRegion(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int, val step: Int) {
    fun validate(width: Long, height: Long, length: Long, maxVolume: Long, maxSamples: Int, minStep: Int, overview: Boolean = false): Long {
        require(minX >= 0 && minY >= 0 && minZ >= 0 && maxX >= minX && maxY >= minY && maxZ >= minZ &&
            maxX.toLong() < width && maxY.toLong() < height && maxZ.toLong() < length) { "读取范围超出施工范围" }
        require(step >= minStep && step > 0) { "读取密度过大" }
        val dx = maxX.toLong() - minX + 1
        val dy = maxY.toLong() - minY + 1
        val dz = maxZ.toLong() - minZ + 1
        require(dx <= maxVolume / dy && dx * dy <= maxVolume / dz) { "读取范围过大" }
        val samples = ((dx - 1) / step + 1) * ((dz - 1) / step + 1) * (if (overview) 1 else (dy - 1) / step + 1)
        require(samples <= maxSamples) { "读取采样数量过大，请缩小范围或增大 step" }
        return samples
    }
    companion object {
        fun parse(input: JsonObject): ReadRegion {
            fun integer(name: String): Int {
                val value = requireNotNull(input.get(name)) { "缺少 $name" }.toString()
                require(value.matches(Regex("-?[0-9]{1,10}"))) { "坐标和 step 必须为整数" }
                return value.toInt()
            }
            return ReadRegion(integer("min_x"), integer("min_y"), integer("min_z"), integer("max_x"), integer("max_y"), integer("max_z"), integer("step"))
        }
    }
}

/** Incremental scan; overview searches downward only inside the requested selection. */
internal class WorldReadScan(private val region: ReadRegion, private val overview: Boolean) {
    private val air = setOf("minecraft:air", "minecraft:cave_air", "minecraft:void_air")
    private var x = region.minX
    private var z = region.minZ
    private var y = if (overview) region.maxY else region.minY
    private val rows = JsonArray()
    private var bytes = 256
    var done = false
        private set
    fun next(read: (Voxel) -> String, maxBytes: Int) {
        check(!done)
        val state = read(Voxel(x, y, z, ""))
        val empty = overview && state in air
        if (!empty || y == region.minY) {
            val row = JsonObject().apply {
                addProperty("x", x); addProperty("z", z)
                if (empty) add("y", com.google.gson.JsonNull.INSTANCE) else addProperty("y", y)
                if (empty) add("state", com.google.gson.JsonNull.INSTANCE) else addProperty("state", state)
            }
            bytes += row.toString().toByteArray(Charsets.UTF_8).size + 1
            require(bytes <= maxBytes) { "读取响应过大，请缩小范围" }
            rows.add(row)
            if (!overview && y.toLong() + region.step <= region.maxY) { y += region.step; return }
            y = if (overview) region.maxY else region.minY
            if (z.toLong() + region.step <= region.maxZ) z += region.step
            else {
                z = region.minZ
                if (x.toLong() + region.step <= region.maxX) x += region.step else done = true
            }
        } else y--
    }
    fun result(session: BuildSession): JsonObject = JsonObject().apply {
        check(done)
        addProperty("session_id", session.id.toString())
        addProperty("mode", if (overview) "heightmap" else "snapshot")
        addProperty("step", region.step)
        addProperty("consistent_snapshot", false)
        add("samples", rows)
    }
}
