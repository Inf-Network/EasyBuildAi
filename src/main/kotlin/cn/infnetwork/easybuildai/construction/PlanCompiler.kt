package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.session.BuildSession
import com.google.gson.JsonObject
import java.util.UUID

internal class PlanCompiler(private val maxBlocks: Int, private val maxChunks: Int) {
    init { require(maxBlocks in 1..32768 && maxChunks in 1..1024) { "Invalid plan limits" } }

    fun compile(session: BuildSession, input: JsonObject, canonical: (String) -> String): Plan {
        require(input.keySet().all { it in setOf("version", "blocks") }) { "Unsupported plan field" }
        require(input.get("version")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asString == "1" } == true) { "Plan version must be 1" }
        val blocks = input.getAsJsonArray("blocks") ?: error("Missing blocks")
        require(blocks.size() in 1..maxBlocks) { "计划方块数须在 1..$maxBlocks 内" }
        val seen = hashSetOf<String>()
        val cache = hashMapOf<String, String>()
        val result = blocks.map {
            val b = it.asJsonObject
            require(b.keySet() == setOf("x", "y", "z", "state")) { "不支持实体、方块实体或未知字段" }
            fun coordinate(key: String): Int {
                val value = b.get(key)
                require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && value.asString.matches(Regex("0|[1-9][0-9]*"))) { "坐标必须是非负整数" }
                return value.asString.toInt()
            }
            val x = coordinate("x"); val y = coordinate("y"); val z = coordinate("z")
            require(x.toLong() < session.region.width() && y.toLong() < session.region.height() && z.toLong() < session.region.length()) { "计划超出会话范围" }
            val state = b.get("state").asString
            require(state.length <= 512 && state.startsWith("minecraft:")) { "仅支持原版方块状态" }
            val voxel = Voxel(x, y, z, cache.getOrPut(state) { canonical(state) })
            require(seen.add(voxel.key())) { "计划坐标重复" }
            voxel
        }.sortedWith(compareBy<Voxel> { (session.region.minX() + it.x) shr 4 }
            .thenBy { (session.region.minZ() + it.z) shr 4 }.thenBy { it.y }.thenBy { it.z }.thenBy { it.x })
        val chunks = result.map { ((session.region.minX() + it.x) shr 4) to ((session.region.minZ() + it.z) shr 4) }.toSet().size
        require(chunks <= maxChunks) { "受影响区块超过上限 $maxChunks" }
        return Plan(UUID.randomUUID(), session.id, result, chunks)
    }
}
