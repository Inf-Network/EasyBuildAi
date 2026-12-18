package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion

internal class QuickSelection private constructor(
    private val radius: Int,
    private val down: Int,
    private val up: Int,
    private val fullHeight: Boolean,
) {
    fun region(x: Int, y: Int, z: Int, minHeight: Int, maxHeight: Int): BuildRegion {
        val minX = x.toLong() - radius
        val maxX = x.toLong() + radius
        val minZ = z.toLong() - radius
        val maxZ = z.toLong() + radius
        require(minX >= -29_999_984 && maxX <= 29_999_983 &&
            minZ >= -29_999_984 && maxZ <= 29_999_983) { "选区超出 Minecraft 水平坐标限制，请减小半径。" }
        require(y in minHeight until maxHeight) { "请在世界有效高度内使用快捷选区。" }
        val minY = if (fullHeight) minHeight else (y.toLong() - down).coerceAtLeast(minHeight.toLong()).toInt()
        val maxY = if (fullHeight) maxHeight - 1 else (y.toLong() + up).coerceAtMost(maxHeight.toLong() - 1).toInt()
        val region = BuildRegion(minX.toInt(), minY, minZ.toInt(), maxX.toInt(), maxY, maxZ.toInt())
        require(region.width() * region.length() <= Long.MAX_VALUE / region.height()) {
            "选区体积超出可表示范围，请减小半径。"
        }
        return region
    }

    companion object {
        const val USAGE = "用法：/ebai select <半径> [full | <向下格数> <向上格数>]，格数为非负整数。"

        fun parse(input: String): QuickSelection {
            val parts = input.trim().split(Regex("\\s+"))
            val radius = parts.first().toIntOrNull()
            require(radius != null && radius >= 0) { USAGE }
            return when {
                parts.size == 1 -> QuickSelection(radius, radius, radius, false)
                parts.size == 2 && parts[1].equals("full", true) -> QuickSelection(radius, 0, 0, true)
                parts.size == 3 -> {
                    val down = parts[1].toIntOrNull()
                    val up = parts[2].toIntOrNull()
                    require(down != null && down >= 0 && up != null && up >= 0) { USAGE }
                    QuickSelection(radius, down, up, false)
                }
                else -> throw IllegalArgumentException(USAGE)
            }
        }
    }
}
