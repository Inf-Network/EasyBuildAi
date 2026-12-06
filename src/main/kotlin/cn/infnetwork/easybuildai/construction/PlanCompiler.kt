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
            require(b.keySet() - "nbt" == setOf("x", "y", "z", "state")) { "不支持实体或未知字段" }
            fun coordinate(key: String): Int {
                val value = b.get(key)
                require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && value.asString.matches(Regex("0|-?[1-9][0-9]{0,9}"))) { "坐标必须是整数" }
                return value.asString.toInt()
            }
            val x = coordinate("x"); val y = coordinate("y"); val z = coordinate("z")
            require(session.containsRelative(x, y, z)) { "计划超出会话范围" }
            val state = b.get("state").asString
            require(state.length <= 512 && state.startsWith("minecraft:") && state.none(Char::isISOControl)) { "仅支持原版方块状态" }
            require(!BlockPayload.protected(state)) { "不能施工命令方块或结构控制方块" }
            val nbt = b.get("nbt")?.let {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "nbt 必须是 SNBT 字符串" }
                it.asString.also { text ->
                    require(text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= BlockPayload.MAX_PLAN_NBT_BYTES) {
                        "单个方块实体 NBT 必须为 1–16384 字节"
                    }
                }
            }
            val payload = if (nbt == null) state else BlockPayload.withNbt(state, "snbt:$nbt")
            val voxel = Voxel(x, y, z, cache.getOrPut(payload) { canonical(payload) })
            require(seen.add(voxel.key())) { "计划坐标重复" }
            voxel
        }.sortedWith(compareBy<Voxel> { (session.region.minX() + it.x) shr 4 }
            .thenBy { (session.region.minZ() + it.z) shr 4 }.thenBy { it.y }.thenBy { it.z }.thenBy { it.x })
        val chunks = result.map { ((session.region.minX() + it.x) shr 4) to ((session.region.minZ() + it.z) shr 4) }.toSet().size
        require(chunks <= maxChunks) { "受影响区块超过上限 $maxChunks" }
        return Plan(UUID.randomUUID(), session.id, result, chunks)
    }
}
